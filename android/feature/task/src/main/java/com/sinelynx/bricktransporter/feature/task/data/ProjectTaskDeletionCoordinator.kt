package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleImporter
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexMutationLock
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexPublisher
import com.sinelynx.bricktransporter.core.data.filedata.ProjectTaskIndexEditor
import com.sinelynx.bricktransporter.core.data.filedata.PreparedProjectWorkspace
import com.sinelynx.bricktransporter.core.data.filedata.TaskIndexFiles
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * 协调云端两个任务索引与 APP 本地任务记录的删除，屏蔽 ViewModel 对文件和 Room 的操作。
 *
 * 删除范围仅为任务记录：不限制任务状态，不发送停止设备或删除设备日志的指令。
 * 两个云端文件不能一起原子提交，因此以固定发布顺序、失败阶段提示和重新读取后的幂等重试
 * 处理部分成功；只有两个索引都发布并验证成功，才开始更新正式本地项目包和 Room。
 */
@Singleton
class ProjectTaskDeletionCoordinator @Inject constructor(
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val editor: ProjectTaskIndexEditor,
    private val publisher: ProjectIndexPublisher,
    private val importer: ProjectBundleImporter,
    private val mutationLock: ProjectIndexMutationLock,
) {
    /**
     * 对一次确认的任务批次执行删除。userId、projectId 和 taskIds 应来自调用方固定的提交快照，
     * 不应在执行中跟随页面选择变化；token 为本次请求使用的登录凭证。
     *
     * taskIds 使用完整任务 ID，已不存在的 ID 也视为删除成功。
     * 普通异常作为 Result.failure 返回，协程取消继续向上传播，不包装成可重试的业务失败。
     * 返回成功表示本地导入也已完成；cleanupWarnings 只表示之后的旧缓存清理未全部成功。
     */
    suspend fun deleteTasks(
        userId: String,
        token: String,
        projectId: String,
        taskIds: Set<String>,
    ): Result<TaskDeletionResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(userId.isNotBlank() && token.isNotBlank() && projectId.isNotBlank()) { "请先登录并选择项目" }
            require(taskIds.isNotEmpty() && taskIds.all(String::isNotBlank)) { "请选择要删除的任务" }
            // 复制批次集合，后续步骤及返回结果始终使用这一批 ID。重试也应传入这批 ID，
            // 但不能复用本次工作区，否则可能覆盖失败期间其他操作新增的任务。
            val ids = taskIds.toSet()
            // 锁从读取最新基线之前一直持有到本地提交和工作区清理结束，
            // 避免同进程的其他索引操作在这次读改写中途插入。
            mutationLock.withProjectLock(projectId) {
                lateinit var preparedWorkspace: PreparedProjectWorkspace
                executeTaskDeletion(
                    prepare = {
                        workspaceRepository.prepareTaskWorkspace(userId, token, projectId, "task-delete")
                            .getOrThrow().also { preparedWorkspace = it }.directory
                    },
                    edit = { editor.deleteTasksAndWrite(it, projectId, ids).getOrThrow() },
                    publishAndroid = {
                        publisher.publishAndroidTaskIndex(
                            token, projectId, preparedWorkspace.projectFolderId,
                            preparedWorkspace.androidFolderId, it,
                        ).getOrThrow()
                    },
                    publishProject = {
                        publisher.publish(
                            token, projectId, preparedWorkspace.projectFolderId, it,
                            verifyLegacyReceipt = true,
                        ).getOrThrow()
                    },
                    // executeTaskDeletion 只会在两个发布步骤都成功后调用 commit。
                    // promote 复制出新的正式目录；importer 根据剩余任务同步 Room，
                    // 从而移除当前用户、当前项目中不再有效的任务，而不是先直接删除数据库记录。
                    commit = { workspace ->
                        val formal = workspaceRepository.promote(userId, projectId, workspace).getOrThrow()
                        importer.importProjectBundle(userId, projectId, formal).getOrThrow()
                        // 到这里导入已完成，清理旧版本只影响磁盘占用。
                        // 清理失败作为警告返回，不把已经完成的任务删除报告为整体失败。
                        val warnings = runCatching {
                            workspaceRepository.cleanupObsoleteFormalVersions(userId, projectId, formal)
                        }.getOrElse { error ->
                            if (error is CancellationException) throw error
                            listOf(error.message ?: "旧缓存清理失败")
                        }
                        TaskDeletionResult(ids, warnings)
                    },
                    discard = workspaceRepository::discard,
                )
            }
        }.onFailure { if (it is CancellationException) throw it }
    }
}

/**
 * taskIds 是本批请求确保移除的 ID 集合，不是实际删除行数（其中可能有已不存在的任务）。
 * cleanupWarnings 不影响删除成功，只记录不再使用的本地项目版本未能清理的情况。
 */
data class TaskDeletionResult(val taskIds: Set<String>, val cleanupWarnings: List<String> = emptyList())

/**
 * 固定删除步骤及错误归属；通过传入操作函数分离流程编排与网络、文件、数据库实现。
 *
 * 每次调用都重新 prepare，由调用方保证它读取最新云端索引，并在独立工作区编辑。
 * 本函数不自行加锁，生产调用方必须在整个流程外持有项目锁。
 *
 * 失败不会回滚已经发布的云端文件，也不会在这里自动重试：
 * - 准备或编辑失败：尚未开始本次云端发布；
 * - 发布失败：云端可能已部分变化，但不会继续执行本地 commit；
 * - 本地提交失败：两个云端索引已经通过验证，本地目录或导入可能已发生部分变化。
 * 再次调用时仅在最新索引上移除原批次 ID，不上传失败前保存的整份旧索引。
 */
internal suspend fun executeTaskDeletion(
    prepare: suspend () -> File,
    edit: suspend (File) -> TaskIndexFiles,
    publishAndroid: suspend (File) -> Unit,
    publishProject: suspend (File) -> Unit,
    commit: suspend (File) -> TaskDeletionResult,
    discard: suspend (File?) -> Unit,
): TaskDeletionResult {
    var workspace: File? = null
    // 在每个步骤开始前更新阶段名，失败提示因此指向真正未完成的步骤；
    // 阶段名只用于错误说明，不是持久化进度，也不代表重试时可以跳过前面的步骤。
    var stage = "读取最新任务索引"
    try {
        val prepared = prepare().also { workspace = it }
        stage = "修改任务索引"
        val files = edit(prepared)
        // 先发布 Android 索引。若随后 project_index 发布失败，两个索引暂时不一致；
        // 日志回写只接受两个最新索引的 ID 交集，因此不会把这类删除中的任务重新插入。
        stage = "发布 Android/task_index.json"
        publishAndroid(files.androidTaskIndex)
        stage = "发布 project_index.json"
        publishProject(files.projectIndex)
        // publish 回调包含服务器回读校验，返回后才能进入本地提交；
        // 这里的顺序并不使云端文件、正式目录和 Room 变成一个跨系统事务。
        stage = "提交本地任务记录"
        return commit(prepared)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        throw IllegalStateException("$stage 失败：${error.message ?: "请重试"}", error)
    } finally {
        // 即使协程被取消，也尝试清理独立编辑工作区。prepare 失败时 workspace 可以为 null。
        // discard 不负责回滚云端或删除已提升的正式目录；后者可能已被 Room 引用。
        withContext(NonCancellable) { discard(workspace) }
    }
}
