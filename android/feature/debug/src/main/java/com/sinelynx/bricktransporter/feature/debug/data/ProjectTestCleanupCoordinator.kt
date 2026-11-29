package com.sinelynx.bricktransporter.feature.debug.data

import com.sinelynx.bricktransporter.core.data.filedata.ProjectLocalCleanupResult
import com.sinelynx.bricktransporter.core.data.filedata.ProjectRemoteMapCleaner
import com.sinelynx.bricktransporter.core.data.filedata.ProjectRemoteMapCleanupResult
import com.sinelynx.bricktransporter.core.data.filedata.UserDataSyncCoordinator
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * 编排调试页测试按钮的远端残留清理与当前项目本地缓存清理。
 *
 * 远端清理失败不会阻止本地测试数据重置。普通地图删除不经过本协调器。
 */
@Singleton
class ProjectTestCleanupCoordinator @Inject constructor(
    private val remoteMapCleaner: ProjectRemoteMapCleaner,
    private val userDataSyncCoordinator: UserDataSyncCoordinator,
) {
    suspend fun clean(
        userId: String,
        token: String,
        projectId: String,
        activeMapIds: Set<String>,
        cleanProjectIndex: Boolean,
        cleanTaskIndex: Boolean,
    ): Result<ProjectTestCleanupResult> = runCatching {
        require(userId.isNotBlank()) { "用户 ID 不能为空" }
        require(token.isNotBlank()) { "登录凭证不能为空" }
        require(projectId.isNotBlank()) { "项目 ID 不能为空" }
        val shouldClearLocal = cleanProjectIndex || cleanTaskIndex
        coordinateProjectTestCleanup(
            shouldClearLocal = shouldClearLocal,
            remoteCleanup = {
                remoteMapCleaner.cleanOrphanMapFiles(
                    token = token,
                    projectId = projectId,
                    activeMapIds = activeMapIds,
                    cleanProjectIndex = cleanProjectIndex,
                    cleanTaskIndex = cleanTaskIndex,
                )
            },
            localCleanup = {
                userDataSyncCoordinator.clearLocalProject(userId, projectId)
            },
        )
    }.onFailure { if (it is CancellationException) throw it }
}

/** 测试清理的聚合结果。 */
data class ProjectTestCleanupResult(
    val remoteResults: List<ProjectRemoteMapCleanupResult>,
    val remoteOperationFailure: String?,
    val localCleanupRequested: Boolean,
    val localResult: ProjectLocalCleanupResult?,
    val localOperationFailure: String?,
) {
    private val orphanResults: List<ProjectRemoteMapCleanupResult>
        get() = remoteResults.filterNot { it.mapId == INDEX_FILES_RESULT_ID }

    private val failureMessages: List<String>
        get() = buildList {
            remoteOperationFailure?.let(::add)
            remoteResults.flatMapTo(this) { result ->
                result.failures.map { failure ->
                    "${failure.fileName}: ${failure.message}"
                }
            }
            localOperationFailure?.let(::add)
            localResult?.failures?.mapTo(this) { failure ->
                "${failure.target}: ${failure.message}"
            }
        }

    fun toUserMessage(): String {
        val failures = failureMessages
        val orphanCount = orphanResults.size
        val deletedFileCount = orphanResults.sumOf(ProjectRemoteMapCleanupResult::deletedFileCount)
        val localCleared = localCleanupRequested &&
            localOperationFailure == null &&
            localResult?.failures.isNullOrEmpty()

        if (failures.isNotEmpty()) {
            val localStatus = if (localCleared) "；本地缓存已清空" else ""
            return "清理完成但有 ${failures.size} 项失败$localStatus：" +
                failures.take(MAX_DISPLAYED_FAILURES).joinToString("；")
        }
        if (localCleared) {
            return "清理完成：远端清理 $orphanCount 个残留地图目录、删除 $deletedFileCount 个缓存文件，" +
                "本地 Room 和项目文件已清空"
        }
        return if (orphanCount == 0) {
            "服务器没有残留的孤立地图数据"
        } else {
            "成功清理 $orphanCount 个残留地图目录，共删除 $deletedFileCount 个缓存文件"
        }
    }
}

internal suspend fun coordinateProjectTestCleanup(
    shouldClearLocal: Boolean,
    remoteCleanup: suspend () -> Result<List<ProjectRemoteMapCleanupResult>>,
    localCleanup: suspend () -> Result<ProjectLocalCleanupResult>,
): ProjectTestCleanupResult {
    val remoteAttempt = remoteCleanup()
    remoteAttempt.exceptionOrNull()?.let { if (it is CancellationException) throw it }

    val localAttempt = if (shouldClearLocal) localCleanup() else null
    localAttempt?.exceptionOrNull()?.let { if (it is CancellationException) throw it }

    return ProjectTestCleanupResult(
        remoteResults = remoteAttempt.getOrDefault(emptyList()),
        remoteOperationFailure = remoteAttempt.exceptionOrNull()?.message
            ?.takeIf(String::isNotBlank)
            ?: remoteAttempt.exceptionOrNull()?.let { "远端清理失败" },
        localCleanupRequested = shouldClearLocal,
        localResult = localAttempt?.getOrNull(),
        localOperationFailure = localAttempt?.exceptionOrNull()?.message
            ?.takeIf(String::isNotBlank)
            ?: localAttempt?.exceptionOrNull()?.let { "本地清理失败" },
    )
}

private const val INDEX_FILES_RESULT_ID = "[IndexFiles]"
private const val MAX_DISPLAYED_FAILURES = 2
