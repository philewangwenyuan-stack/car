package com.sinelynx.bricktransporter.feature.map.data

import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleImporter
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexPublisher
import com.sinelynx.bricktransporter.core.data.filedata.ProjectRemoteMapCleaner
import com.sinelynx.bricktransporter.core.data.filedata.ProjectRemoteMapCleanupFailure
import com.sinelynx.bricktransporter.core.data.filedata.ProjectRemoteMapCleanupResult
import com.sinelynx.bricktransporter.feature.map.create.data.ProjectIndexEditor
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 编排地图列表的项目包权威删除流程。
 *
 * 删除先发布新的 `project_index.json`，再尽力软删除服务器地图文件，最后将同一份本地工作区
 * 提升并导入 Room。协调器不会调用任何 MQTT 删除或项目同步命令。
 */
@Singleton
class ProjectMapDeletionCoordinator @Inject constructor(
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val projectIndexEditor: ProjectIndexEditor,
    private val projectBundleImporter: ProjectBundleImporter,
    private val projectIndexPublisher: ProjectIndexPublisher,
    private val remoteMapCleaner: ProjectRemoteMapCleaner,
    private val mutationLock: ProjectIndexMutationLock,
) {
    private val deletionMutex = Mutex()
    private var pendingDeletion: PendingProjectMapDeletion? = null

    /**
     * 删除指定地图，并使文件服务器、本地项目包和 Room 最终引用同一份项目索引。
     *
     * 此挂起方法串行执行网络、文件和 Room 操作。JSON 发布前失败会清理工作区；发布成功后
     * 服务器资源清理失败只记录警告。若本地提升或 Room 导入失败，会保留工作区和阶段，
     * 当前进程内使用相同参数重试时不会重复发布 JSON。
     *
     * @param userId 当前登录用户 ID，用于 Room 和本地目录隔离。
     * @param token APP 当前登录 Token，用于文件服务器查询。
     * @param projectId 当前项目 ID。
     * @param mapId 待删除地图 ID。
     * @return 成功时返回删除和残留统计；校验、JSON 发布或本地提交失败时返回失败。
     */
    suspend fun deleteMap(
        userId: String,
        token: String,
        projectId: String,
        mapId: String,
    ): Result<ProjectMapDeletionResult> = deletionMutex.withLock {
        mutationLock.withProjectLock(projectId) {
            runCatching {
            require(userId.isNotBlank()) { "用户 ID 不能为空" }
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            require(mapId.isNotBlank()) { "地图 ID 不能为空" }
            val key = ProjectMapDeletionKey(userId, projectId, mapId)
            pendingDeletion?.let { pending ->
                check(pending.key == key) { "另一张地图正在等待本地删除提交" }
                return@runCatching commitPendingDeletion(pending)
            }

            var workspace: File? = null
            try {
                var projectFolderId: String? = null
                workspace = workspaceRepository.prepareEditWorkspace(userId, projectId, mapId)
                    .fold(
                        onSuccess = { localWorkspace ->
                            projectFolderId = workspaceRepository.getPublishFolderIds(token, projectId)
                                .getOrThrow().projectFolderId
                            localWorkspace
                        },
                        onFailure = {
                            workspaceRepository.prepareCreateWorkspace(userId, token, projectId, mapId)
                                .getOrThrow().also { projectFolderId = it.projectFolderId }.directory
                        },
                    )
                val deletion = projectIndexEditor.deleteMapAndWrite(workspace, mapId).getOrThrow()
                // 未上传的设备地图只有 project_index 引用，不一定存在 map_states 目录。
                // ProjectIndexEditor 已校验引用归属；发布后本地导入会自动忽略其余缺文件地图。
                projectIndexPublisher.publish(
                    token, projectId, requireNotNull(projectFolderId), deletion.projectIndexFile,
                ).getOrThrow()

                val cleanup = remoteMapCleaner.softDeleteMapFiles(token, projectId, mapId)
                    .getOrElse { error ->
                        if (error is CancellationException) throw error
                        ProjectRemoteMapCleanupResult(
                            mapId = mapId,
                            deletedFileCount = 0,
                            failures = listOf(
                                ProjectRemoteMapCleanupFailure(
                                    fileId = "",
                                    fileName = "map_states/$mapId",
                                    message = error.message ?: "服务器地图文件清理失败",
                                )
                            ),
                        )
                    }
                val pending = PendingProjectMapDeletion(
                    key = key,
                    workspace = workspace,
                    remoteCleanup = cleanup,
                )
                pendingDeletion = pending
                commitPendingDeletion(pending)
            } catch (throwable: Throwable) {
                if (throwable is CancellationException) throw throwable
                if (pendingDeletion == null) workspaceRepository.discard(workspace)
                throw throwable
            }
            }.onFailure { if (it is CancellationException) throw it }
        }
    }

    /**
     * 继续执行已经发布服务器 JSON 的本地提交阶段。
     *
     * @param pending 已发布且允许重复提交的删除上下文。
     * @return Room 提交成功后的删除统计。
     */
    private suspend fun commitPendingDeletion(
        pending: PendingProjectMapDeletion,
    ): ProjectMapDeletionResult {
        val activeRoot = pending.promotedRoot
            ?: workspaceRepository.promote(
                userId = pending.key.userId,
                projectId = pending.key.projectId,
                workspace = pending.workspace,
            ).getOrThrow().also { promoted ->
                pendingDeletion = pending.copy(promotedRoot = promoted)
            }
        projectBundleImporter.importProjectBundle(
            userId = pending.key.userId,
            projectId = pending.key.projectId,
            rootDirectory = activeRoot,
        ).getOrThrow()
        val localWarnings = workspaceRepository.cleanupObsoleteFormalVersions(
            userId = pending.key.userId,
            projectId = pending.key.projectId,
            activeRoot = activeRoot,
        )
        workspaceRepository.discard(pending.workspace)
        pendingDeletion = null
        return ProjectMapDeletionResult(
            mapId = pending.key.mapId,
            deletedRemoteFileCount = pending.remoteCleanup.deletedFileCount,
            remoteFailures = pending.remoteCleanup.failures,
            localWarnings = localWarnings,
        )
    }
}

/**
 * 地图持久化删除结果。
 *
 * @property mapId 已删除地图 ID。
 * @property deletedRemoteFileCount 服务器成功软删除的去重文件数。
 * @property remoteFailures 服务器查询、删除或回查残留。
 * @property localWarnings 未能清理的旧本地版本目录。
 */
data class ProjectMapDeletionResult(
    val mapId: String,
    val deletedRemoteFileCount: Int,
    val remoteFailures: List<ProjectRemoteMapCleanupFailure>,
    val localWarnings: List<String>,
) {
    /** 是否需要提示用户存在不影响逻辑删除的残留。 */
    val hasWarnings: Boolean get() = remoteFailures.isNotEmpty() || localWarnings.isNotEmpty()

    /** 面向用户展示最多两项具体警告，完整内容由调用方写入日志。 */
    fun toUserMessage(): String {
        if (!hasWarnings) return "删除成功"
        val warnings = remoteFailures.map { failure ->
            "${failure.fileName.ifBlank { "云端资源" }}：${failure.message}"
        } + localWarnings.map { path ->
            "本机旧缓存 ${File(path).name.ifBlank { path }}：删除失败"
        }
        val remainingCount = warnings.size - MAX_DISPLAYED_WARNINGS
        return buildString {
            append("地图已删除，但有 ${warnings.size} 项清理警告：")
            append(warnings.take(MAX_DISPLAYED_WARNINGS).joinToString("；"))
            if (remainingCount > 0) append("；其余 $remainingCount 项请查看日志")
        }
    }

    /** 记录全部清理详情，不包含登录凭证等敏感信息。 */
    fun toLogMessage(): String = buildString {
        append("mapId=$mapId, deletedRemoteFileCount=$deletedRemoteFileCount")
        if (remoteFailures.isNotEmpty()) {
            append(", remoteFailures=")
            append(remoteFailures.joinToString(prefix = "[", postfix = "]") { failure ->
                "{fileId=${failure.fileId}, fileName=${failure.fileName}, message=${failure.message}}"
            })
        }
        if (localWarnings.isNotEmpty()) {
            append(", localWarnings=")
            append(localWarnings.joinToString(prefix = "[", postfix = "]"))
        }
    }

    private companion object {
        const val MAX_DISPLAYED_WARNINGS = 2
    }
}

/** 删除流程的用户、项目和地图隔离键。 */
private data class ProjectMapDeletionKey(
    val userId: String,
    val projectId: String,
    val mapId: String,
)

/** JSON 已发布后可重复执行的本地提交上下文。 */
private data class PendingProjectMapDeletion(
    val key: ProjectMapDeletionKey,
    val workspace: File,
    val remoteCleanup: ProjectRemoteMapCleanupResult,
    val promotedRoot: File? = null,
)
