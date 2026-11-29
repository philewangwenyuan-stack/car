package com.sinelynx.bricktransporter.feature.map.data

import android.os.SystemClock
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleImporter
import com.sinelynx.bricktransporter.core.data.filedata.ProjectBundleWorkspaceRepository
import com.sinelynx.bricktransporter.core.data.filedata.ProjectIndexPublisher
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.state.AppState
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import com.sinelynx.bricktransporter.feature.map.BuildConfig
import com.sinelynx.bricktransporter.feature.map.create.data.ProjectIndexEditor
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/** 将设备单地图上传与 APP 侧基础索引发布合并成项目级串行事务。 */
@Singleton
class DeviceMapUploadCoordinator @Inject constructor(
    private val appState: AppState,
    private val messageGateway: MapHomeMessageGateway,
    private val localMapRepository: LocalMapRepository,
    private val workspaceRepository: ProjectBundleWorkspaceRepository,
    private val projectIndexEditor: ProjectIndexEditor,
    private val projectIndexPublisher: ProjectIndexPublisher,
    private val projectBundleImporter: ProjectBundleImporter,
    private val mutationLock: ProjectIndexMutationLock,
) {
    suspend fun upload(deviceId: String, map: DeviceMapSummary): Result<DeviceMapUploadResult> {
        val totalStartedAt = SystemClock.elapsedRealtime()
        var succeeded = false
        try {
            return runCatching {
                val userId = appState.userId.value.trim().also { require(it.isNotEmpty()) { "用户 ID 不能为空" } }
                val projectId = appState.projectTree.value.projectId.orEmpty().trim()
                    .also { require(it.isNotEmpty()) { "项目 ID 不能为空" } }
                val token = appState.auth.value?.token.orEmpty().trim()
                    .also { require(it.isNotEmpty()) { "登录凭证不能为空" } }
                require(deviceId.isNotBlank()) { "目标设备不能为空" }
                require(map.mapId.isNotBlank()) { "地图 ID 不能为空" }

                mutationLock.withProjectLock(projectId) {
                    measureMapUploadStep("refreshProjectTree") {
                        appState.refreshProjectTree().getOrThrow()
                    }
                    require(measureMapUploadStep("checkExistingMap") {
                        localMapRepository.getMap(userId, projectId, map.mapId)
                    } == null) {
                        "该地图已上传到云端，不能重复覆盖"
                    }

                    measureMapUploadStep("uploadDeviceMap") {
                        messageGateway.uploadDeviceMap(deviceId, map.mapId).getOrThrow()
                    }
                    var workspace: File? = null
                    var indexPublished = false
                    try {
                        val prepared = measureMapUploadStep("prepareCreateMapWorkspace") {
                            workspaceRepository.prepareCreateMapWorkspace(
                                userId = userId,
                                token = token,
                                projectId = projectId,
                                mapId = map.mapId,
                            ).getOrThrow()
                        }
                        val workspaceDirectory = prepared.directory
                        workspace = workspaceDirectory
                        val indexFile = measureMapUploadStep("mergeProjectIndex") {
                            projectIndexEditor.addUploadedMapAndWrite(
                                workspaceRoot = workspaceDirectory,
                                mapId = map.mapId,
                                mapName = map.name,
                                floorId = map.floorId.orEmpty(),
                                floorName = map.floorName.orEmpty(),
                                alignmentYawDeg = map.alignmentYawDeg.takeIf { map.alignmentYawAvailable },
                            ).getOrThrow()
                        }
                        measureMapUploadStep("validateUploadedMap") {
                            projectIndexEditor.load(workspaceDirectory, map.mapId).getOrThrow()
                        }
                        measureMapUploadStep("publishProjectIndex") {
                            projectIndexPublisher.publish(
                                token,
                                projectId,
                                prepared.projectFolderId,
                                indexFile,
                            ).getOrThrow()
                        }
                        indexPublished = true
                        val officialDirectory = measureMapUploadStep("promoteWorkspace") {
                            workspaceRepository.promote(userId, projectId, workspaceDirectory).getOrThrow()
                        }
                        measureMapUploadStep("importProjectBundle") {
                            projectBundleImporter.importProjectBundle(
                                userId,
                                projectId,
                                officialDirectory,
                            ).getOrThrow()
                        }
                        val warnings = measureMapUploadStep("cleanupObsoleteFormalVersions") {
                            workspaceRepository.cleanupObsoleteFormalVersions(
                                userId = userId,
                                projectId = projectId,
                                activeRoot = officialDirectory,
                            )
                        }
                        DeviceMapUploadResult(map.mapId, warnings)
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        val detail = error.message?.takeIf(String::isNotBlank) ?: error.javaClass.simpleName
                        throw IllegalStateException(
                            if (indexPublished) "云端上传成功、列表刷新失败：$detail"
                            else "地图文件已上传、索引更新失败：$detail",
                            error,
                        )
                    } finally {
                        measureMapUploadStep("discardWorkspace") {
                            workspaceRepository.discard(workspace)
                        }
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }
                .also { succeeded = it.isSuccess }
        } finally {
            if (BuildConfig.DEBUG) {
                LogUtils.d(
                    MAP_UPLOAD_LOG_TAG,
                    "total cost=${SystemClock.elapsedRealtime() - totalStartedAt}ms success=$succeeded",
                )
            }
        }
    }
}

data class DeviceMapUploadResult(
    val mapId: String,
    val localCleanupWarnings: List<String>,
) {
    val hasWarnings: Boolean get() = localCleanupWarnings.isNotEmpty()
}

private suspend fun <T> measureMapUploadStep(step: String, block: suspend () -> T): T {
    val startedAt = SystemClock.elapsedRealtime()
    return try {
        block()
    } finally {
        if (BuildConfig.DEBUG) {
            LogUtils.d(MAP_UPLOAD_LOG_TAG, "$step cost=${SystemClock.elapsedRealtime() - startedAt}ms")
        }
    }
}

private const val MAP_UPLOAD_LOG_TAG = "MapUploadTiming"
