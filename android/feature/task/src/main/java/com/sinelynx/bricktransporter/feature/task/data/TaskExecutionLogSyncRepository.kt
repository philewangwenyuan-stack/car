package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexMutationLock
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexPublisher
import com.sinelynx.bricktransporter.core.data.filedata.ProjectTaskIndexEditor
import com.sinelynx.bricktransporter.core.data.repository.LocalTaskRepository
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.model.local.AndroidTaskItemDefinition
import com.sinelynx.bricktransporter.core.mqtt.client.PlatformMqttClient
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * 设备本地任务记录查询与同步仓库接口。
 */
interface TaskExecutionLogSyncRepository {
    /**
     * 查询当前用户和项目下所有未完成（startTime > 0 && endTime == 0）的任务记录，
     * 向关联设备按 task/log/list 接口发送 MQTT 日志查询，并对多设备/多执行记录做按 taskId 聚合，
     * 最后同步更新本地 Room 数据库 `TaskEntity` 与文件存储服务器 `Android/task_index.json`。
     */
    suspend fun syncUnfinishedTaskLogs(userId: String, projectId: String): Result<Unit>
}

/**
 * 分两个阶段同步：先在项目锁外查询设备，再在锁内重新确认任务并提交结果。
 *
 * 设备查询可能超时，不能在等待 MQTT 时长期占住项目锁；代价是查询期间任务可能被删除或完成。
 * 因此查询前的 Room 列表仅用于确定请求对象，不能直接作为之后写回数据库的依据。
 * 写回顺序为云端 Android 索引 → 正式包的 Android 索引 → 当前批次 Room 记录，
 * 不重新发布 project_index，也不对设备执行任务做任何控制。
 */
@Singleton
class DefaultTaskExecutionLogSyncRepository @Inject constructor(
    private val localTaskRepository: LocalTaskRepository,
    private val localMapRepository: LocalMapRepository,
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val mutationLock: ProjectIndexMutationLock,
    private val platformMqttClient: PlatformMqttClient,
    private val projectTaskIndexEditor: ProjectTaskIndexEditor,
    private val projectIndexPublisher: ProjectIndexPublisher,
    private val appState: AppState,
) : TaskExecutionLogSyncRepository {

    override suspend fun syncUnfinishedTaskLogs(
        userId: String,
        projectId: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(userId.isNotBlank()) { "userId 不能为空" }
            require(projectId.isNotBlank()) { "projectId 不能为空" }

            // 这是发起查询时的候选快照，不是最终可写入名单。后面拿到日志后会再次校验。
            val unfinishedTasks = localTaskRepository.getUnfinishedTasks(userId, projectId)
            if (unfinishedTasks.isEmpty()) {
                LogUtils.d(TAG, "当前项目下没有未完成的任务，无需查询设备日志")
                return@runCatching
            }

            // 提取涉及的所有有效设备编码
            val deviceCodes = unfinishedTasks.flatMap { task ->
                runCatching {
                    kotlinx.serialization.json.Json.decodeFromString<List<String>>(task.devicesJson)
                }.getOrDefault(emptyList())
            }.map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

            if (deviceCodes.isEmpty()) {
                LogUtils.d(TAG, "未完成任务中无有效设备编码")
                return@runCatching
            }

            // 先启动全部请求，再汇总返回记录；每个请求最多等待 3 秒，避免按设备串行等待。
            // 返回 Result.failure 的设备按无记录处理，不阻断其他设备的结果；因此收到的记录
            // 可能只是部分设备的响应，后面的 completed 判断并不证明所有关联设备都已响应。
            val recordsFromAllDevices = coroutineScope {
                deviceCodes.map { devCode ->
                    async {
                        platformMqttClient.requestTaskLogList(deviceId = devCode, timeoutMs = 3000L)
                            .getOrNull()?.records.orEmpty()
                    }
                }.flatMap { it.await() }
            }

            if (recordsFromAllDevices.isEmpty()) {
                LogUtils.d(TAG, "未能从相关设备查到任何任务日志记录")
                return@runCatching
            }

            // 按 taskId 分组聚合
            val recordsByTaskId = recordsFromAllDevices.groupBy { it.taskId }

            var hasAnyTaskUpdated = false

            mutationLock.withProjectLock(projectId) {
                // 从刷新工作区到云端、本地写回都持有同一项目锁。
                // 若删除操作先完成，这里会读到删除后的索引；若本次先进入，删除会等写回结束后
                // 再读取更新后的索引。不能只锁 saveTasks，否则前面编辑的索引可能早已过期。
                val token = appState.auth.value?.token.orEmpty().trim()
                // MQTT 等待期间可能切换账号，不允许用新账号的凭证提交旧用户的查询结果。
                // 项目仍使用本次传入的 projectId，不根据当前页面选中的项目改写目标。
                check(appState.userId.value == userId && token.isNotEmpty()) { "登录状态已变化，请重试" }
                val prepared = workspaceRepository.prepareTaskWorkspace(
                    userId, token, projectId, "task-logs",
                ).getOrThrow()
                val workspace = prepared.directory
                try {
                    // 两个最新索引均含有该 ID 才允许继续：Android 已删除、project 尚未删除的
                    // 部分发布状态也要排除，即使 Room 里还有记录也不能用设备日志重新创建它。
                    val validTaskIds = projectTaskIndexEditor.existingTaskIds(workspace, projectId)
                    val updatedTasks = mutableListOf<com.sinelynx.bricktransporter.core.database.entity.TaskEntity>()
                    for (originalTask in unfinishedTasks) {
                        if (originalTask.taskId !in validTaskIds) continue
                        // 再查 Room，既跳过已被移除的任务，也以最新记录为基础 copy；
                        // 若其他同步已写入结束时间，则不允许本次较早发出的查询把它降回未完成。
                        val taskEntity = localTaskRepository.getTaskById(userId, projectId, originalTask.taskId) ?: continue
                        if (taskEntity.endTime > 0L) continue
                        val records = recordsByTaskId[taskEntity.taskId].orEmpty()
                        if (records.isEmpty()) continue

                        // 开始时间取本地已有有效时间与本次所有正数 startTime 的最小值，
                        // 使多次执行或多设备记录不会把任务最初开始时间向后推；无有效日志时间则保留本地值。
                        val validStartTimes = records.map { it.startTime }.filter { it > 0L }
                        val aggregatedStartTime = if (validStartTimes.isNotEmpty()) {
                            val minTime = validStartTimes.minOrNull()!!
                            if (taskEntity.startTime > 0L) minOf(taskEntity.startTime, minTime) else minTime
                        } else taskEntity.startTime

                        // 每条记录优先取 finalStatus，缺省时回退 taskState。
                        // 仅当本次收到的该任务全部记录均为 completed，才写为“已完成”；
                        // 结束时间取有效 endTime 的最大值，全缺失时使用当前时间作为兜底。
                        // 只要有一条非 completed，就写“未完成”并保持 endTime = 0。
                        val recordStatuses = records.map { it.finalStatus.ifBlank { it.taskState } }
                        val isCompleted = recordStatuses.all { it == "completed" }

                        val (aggregatedStatus, aggregatedEndTime) = if (isCompleted) {
                            val maxEndTime = records.map { it.endTime }.filter { it > 0L }.maxOrNull() ?: System.currentTimeMillis()
                            Pair("已完成", maxEndTime)
                        } else {
                            Pair("未完成", 0L)
                        }

                        // 先在内存中累积待写入实体，此处不调用 Room。
                        // 后续云端发布或校验失败时，不能让页面提前观察到本次日志状态。
                        val updatedTask = taskEntity.copy(
                            startTime = aggregatedStartTime,
                            endTime = aggregatedEndTime,
                            status = aggregatedStatus,
                        )
                        updatedTasks += updatedTask
                        hasAnyTaskUpdated = true

                        // 同步修改独立工作区中的 Android 元数据；循环结束后统一发布一次。
                        // mergeAndroidTaskAndWrite 本身允许新增条目，所以前面的双索引和 Room
                        // 存在性检查不能省略，否则该方法会把已经删除的任务重新插入索引。
                        val workspaceRoot = workspace
                        run {
                            val parsedDevices = runCatching {
                                kotlinx.serialization.json.Json.decodeFromString<List<String>>(updatedTask.devicesJson)
                            }.getOrDefault(emptyList())
                            val androidItem = AndroidTaskItemDefinition(
                                taskId = updatedTask.taskId,
                                devices = parsedDevices,
                                startTime = updatedTask.startTime,
                                endTime = updatedTask.endTime,
                                status = updatedTask.status,
                            )
                            projectTaskIndexEditor.mergeAndroidTaskAndWrite(
                                workspaceRoot = workspaceRoot,
                                projectId = projectId,
                                androidTaskItem = androidItem,
                            ).getOrThrow()
                        }
                    }
                    if (updatedTasks.isNotEmpty()) {
                        val indexFile = File(workspace, "Android/task_index.json")
                        // 只有云端发布、旧版本清理及下载回读全部通过，才进入下面的本地更新。
                        projectIndexPublisher.publishAndroidTaskIndex(
                            token, projectId, prepared.projectFolderId, prepared.androidFolderId, indexFile,
                        ).getOrThrow()
                        // 从 Room 的文件引用定位正在使用的正式包，不按目录修改时间猜测“最新版本”。
                        // 仅替换其中的 Android 索引，不提升整个工作区，也不整包导入，
                        // 避免把本次日志无关的项目结构和其他任务一起覆盖。
                        val formalRoot = localMapRepository.getProjectFiles(userId, projectId)
                            .firstOrNull { it.relativePath.replace('\\', '/') == "project_index.json" }
                            ?.let { File(it.localPath).parentFile }
                        if (formalRoot != null) {
                            val target = File(formalRoot, "Android/task_index.json")
                            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                            // 先复制完整文件到同目录临时路径再替换，避免复制中断直接截断正式索引。
                            // 这只是单文件替换，不与后面的 Room 写入构成共同事务。
                            val temp = File(target.parentFile, ".task_index.logs.tmp")
                            try {
                                indexFile.copyTo(temp, overwrite = true)
                                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                            } finally { temp.delete() }
                        }
                        // 只保存通过本次校验的任务，仍在项目锁内，防止校验后被本进程删除再插回。
                        // 找不到正式包引用时跳过文件替换，仍保存 Room。若本地步骤失败，
                        // 云端可能已经更新；这里返回失败，不回滚云端，也不宣称三处写入具有原子性。
                        localTaskRepository.saveTasks(updatedTasks).getOrThrow()
                    }
                } finally {
                    // 取消也要尝试清理本次编辑工作区；正式包及已经完成的云端发布不在清理范围内。
                    withContext(NonCancellable) { workspaceRepository.discard(workspace) }
                }
            }

            if (hasAnyTaskUpdated) {
                LogUtils.d(TAG, "设备任务日志数据聚合同步完成")
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            LogUtils.w(TAG, "同步未完成任务设备日志失败: ${throwable.message}")
        }
    }

    private companion object {
        const val TAG = "TaskExecutionLogSyncRepository"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TaskExecutionLogSyncModule {
    @Binds
    @Singleton
    abstract fun bindTaskExecutionLogSyncRepository(
        impl: DefaultTaskExecutionLogSyncRepository,
    ): TaskExecutionLogSyncRepository
}
