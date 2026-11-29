package com.sinelynx.bricktransporter.core.data.repository

import com.google.gson.Gson
import com.sinelynx.bricktransporter.core.database.dao.LocalMapDao
import com.sinelynx.bricktransporter.core.database.dao.UserDataSyncDao
import com.sinelynx.bricktransporter.core.database.entity.FloorEntity
import com.sinelynx.bricktransporter.core.database.entity.MapPointEntity
import com.sinelynx.bricktransporter.core.database.entity.MapRegionEntity
import com.sinelynx.bricktransporter.core.database.entity.ProjectFileEntity
import com.sinelynx.bricktransporter.core.database.entity.ProjectMapSyncEntity
import com.sinelynx.bricktransporter.core.database.entity.RoadNetworkEntity
import com.sinelynx.bricktransporter.core.database.entity.UserMapEntity
import com.sinelynx.bricktransporter.core.model.local.LocalFloor
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.model.local.LocalMapPoint
import com.sinelynx.bricktransporter.core.model.local.LocalProjectFile
import com.sinelynx.bricktransporter.core.model.local.ProjectRegionDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectRoadNetworkDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectCoordinate
import com.sinelynx.bricktransporter.core.model.local.ProjectPose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import com.google.gson.reflect.TypeToken

/** 一次待写入 Room 的完整项目地图快照。 */
data class ProjectMapCacheSnapshot(
    val userId: String,
    val projectId: String,
    val projectUpdatedAt: Long,
    val syncedAt: Long,
    val floors: List<LocalFloor>,
    val maps: List<LocalMap>,
    val points: List<LocalMapPoint>,
    val regions: List<ProjectRegionDefinition>,
    val roadNetworks: List<ProjectRoadNetworkDefinition>,
    val files: List<LocalProjectFile>,
)

/** 地图点位转换后的预览像素坐标。 */
data class PreviewPixel(val x: Float, val y: Float)

/** 用户项目地图缓存的唯一数据访问入口。 */
@Singleton
class LocalMapRepository @Inject constructor(
    private val mapDao: LocalMapDao,
    private val syncDao: UserDataSyncDao,
) {
    private val gson = Gson()

    /**
     * 观察项目楼层。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     */
    fun observeFloors(userId: String, projectId: String): Flow<List<LocalFloor>> =
        mapDao.observeFloors(userId, projectId).map { values -> values.map(FloorEntity::toModel) }

    /**
     * 观察项目全部地图，结果按 project_index 顺序倒序排列。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     */
    fun observeMaps(userId: String, projectId: String): Flow<List<LocalMap>> =
        mapDao.observeMaps(userId, projectId).map { values -> values.map(UserMapEntity::toModel) }

    /**
     * 观察指定楼层全部地图。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param floorId 项目树楼层 ID。
     */
    fun observeMapsByFloor(userId: String, projectId: String, floorId: String): Flow<List<LocalMap>> =
        mapDao.observeMapsByFloor(userId, projectId, floorId)
            .map { values -> values.map(UserMapEntity::toModel) }

    /**
     * 观察指定楼层最新地图。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param floorId 项目树楼层 ID。
     */
    fun observeLatestMapByFloor(userId: String, projectId: String, floorId: String): Flow<LocalMap?> =
        mapDao.observeLatestMapByFloor(userId, projectId, floorId).map { it?.toModel() }

    /**
     * 观察指定地图。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 项目内地图 ID。
     */
    fun observeMap(userId: String, projectId: String, mapId: String): Flow<LocalMap?> =
        mapDao.observeMap(userId, projectId, mapId).map { it?.toModel() }

    /**
     * 观察指定地图全部点位，坐标保持米制世界坐标。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 项目内地图 ID。
     */
    fun observePoints(userId: String, projectId: String, mapId: String): Flow<List<LocalMapPoint>> =
        mapDao.observePoints(userId, projectId, mapId).map { values -> values.map(MapPointEntity::toModel) }

    /**
     * 观察指定地图、指定业务类型的启用点位。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 项目内地图 ID。
     * @param type 文件协议中的点位类型，例如 loading 或 unloading。
     */
    fun observeEnabledPointsByType(
        userId: String,
        projectId: String,
        mapId: String,
        type: String,
    ): Flow<List<LocalMapPoint>> = mapDao.observeEnabledPointsByType(userId, projectId, mapId, type)
        .map { values -> values.map(MapPointEntity::toModel) }

    /** 观察指定地图路网并还原强类型世界坐标。 */
    fun observeRoadNetwork(
        userId: String,
        projectId: String,
        mapId: String,
    ): Flow<ProjectRoadNetworkDefinition?> = mapDao.observeRoadNetwork(userId, projectId, mapId)
        .map { it?.toModel(gson) }

    /**
     * 在 IO 线程一次性读取目标地图。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 待编辑地图 ID。
     * @return 地图不存在时返回 null。
     */
    suspend fun getMap(userId: String, projectId: String, mapId: String): LocalMap? =
        withContext(Dispatchers.IO) { mapDao.getMap(userId, projectId, mapId)?.toModel() }

    /** 一次性读取目标地图的米制世界坐标点位。 */
    suspend fun getPoints(userId: String, projectId: String, mapId: String): List<LocalMapPoint> =
        withContext(Dispatchers.IO) { mapDao.getPoints(userId, projectId, mapId).map(MapPointEntity::toModel) }

    /** 一次性读取目标地图区域并还原强类型坐标。 */
    suspend fun getRegions(
        userId: String,
        projectId: String,
        mapId: String,
    ): List<ProjectRegionDefinition> = withContext(Dispatchers.IO) {
        mapDao.getRegions(userId, projectId, mapId).map { it.toModel(gson) }
    }

    /** 一次性读取目标地图路网并还原强类型坐标。 */
    suspend fun getRoadNetwork(
        userId: String,
        projectId: String,
        mapId: String,
    ): ProjectRoadNetworkDefinition? = withContext(Dispatchers.IO) {
        mapDao.getRoadNetwork(userId, projectId, mapId)?.toModel(gson)
    }

    /** 一次性读取正式项目包文件清单。 */
    suspend fun getProjectFiles(userId: String, projectId: String): List<LocalProjectFile> =
        withContext(Dispatchers.IO) {
            mapDao.getProjectFiles(userId, projectId).map(ProjectFileEntity::toModel)
        }

    /**
     * 在 IO 线程中原子替换一份项目地图缓存。
     *
     * @param snapshot 已完成文件校验和强类型解析的权威项目快照。
     * @return 写入成功返回 Unit；归属校验或 Room 事务失败时返回失败结果。
     */
    suspend fun replaceProjectCache(snapshot: ProjectMapCacheSnapshot): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                snapshot.validate()
                syncDao.replaceProjectMapCache(
                    sync = ProjectMapSyncEntity(
                        snapshot.userId,
                        snapshot.projectId,
                        snapshot.projectUpdatedAt,
                        snapshot.syncedAt,
                    ),
                    floors = snapshot.floors.map(LocalFloor::toEntity),
                    maps = snapshot.maps.map(LocalMap::toEntity),
                    points = snapshot.points.map(LocalMapPoint::toEntity),
                    regions = snapshot.regions.map { it.toEntity(snapshot.userId, snapshot.projectId, gson) },
                    roadNetworks = snapshot.roadNetworks.map {
                        it.toEntity(snapshot.userId, snapshot.projectId, gson)
                    },
                    files = snapshot.files.map(LocalProjectFile::toEntity),
                )
            }
        }
}

/**
 * 将米制世界坐标转换为缩略图像素坐标。
 *
 * @param map 提供 ROS 栅格原点、分辨率与栅格尺寸的地图。
 * @param previewWidth 实际预览图宽度，单位为像素。
 * @param previewHeight 实际预览图高度，单位为像素。
 * @return 以预览图左上角为原点的像素坐标。
 */
fun LocalMapPoint.toPreviewPixel(map: LocalMap, previewWidth: Int, previewHeight: Int): PreviewPixel {
    require(map.resolution > 0.0 && map.gridWidth > 0 && map.gridHeight > 0)
    val gridX = (worldX - map.originX) / map.resolution
    val gridY = map.gridHeight - (worldY - map.originY) / map.resolution
    return PreviewPixel(
        x = (gridX * previewWidth / map.gridWidth).toFloat(),
        y = (gridY * previewHeight / map.gridHeight).toFloat(),
    )
}

private fun ProjectMapCacheSnapshot.validate() {
    require(userId.isNotBlank()) { "A valid user id is required" }
    require(projectId.isNotBlank()) { "Project id is required" }
    val mapIds = maps.mapTo(mutableSetOf(), LocalMap::mapId)
    require(floors.all { it.userId == userId && it.projectId == projectId })
    require(maps.all { it.userId == userId && it.projectId == projectId })
    require(points.all { it.userId == userId && it.projectId == projectId && it.mapId in mapIds })
    require(regions.all { it.mapId in mapIds })
    require(roadNetworks.all { it.mapId in mapIds })
    require(files.all { it.userId == userId && it.projectId == projectId })
}

private fun FloorEntity.toModel() = LocalFloor(
    userId, projectId, floorId, floorName, buildingId, buildingName, sortOrder
)

private fun LocalFloor.toEntity() = FloorEntity(
    userId, projectId, floorId, floorName, buildingId, buildingName, sortOrder
)

private fun UserMapEntity.toModel() = LocalMap(
    userId, projectId, mapId, floorId, mapName, updatedAt, mapOrder, stcmLocalPath,
    rawGridLocalPath, previewRawLocalPath, previewOverlayLocalPath, gridWidth, gridHeight,
    resolution, originX, originY, areaSquareMeters, estimatedDurationSeconds, alignmentYawDeg,
)

private fun LocalMap.toEntity() = UserMapEntity(
    userId, projectId, mapId, floorId, mapName, updatedAt, mapOrder, stcmLocalPath,
    rawGridLocalPath, previewRawLocalPath, previewOverlayLocalPath, gridWidth, gridHeight,
    resolution, originX, originY, areaSquareMeters, estimatedDurationSeconds, alignmentYawDeg,
)

private fun MapPointEntity.toModel() = LocalMapPoint(
    userId, projectId, pointId, mapId, name, type, worldX, worldY, headingRad,
    elevatorDeviceCode, enabled, elevatorPointId,
)

private fun LocalMapPoint.toEntity() = MapPointEntity(
    userId, projectId, pointId, mapId, name, type, worldX, worldY, headingRad,
    elevatorDeviceCode, enabled, elevatorPointId,
)

private fun ProjectRegionDefinition.toEntity(userId: String, projectId: String, gson: Gson) =
    MapRegionEntity(
        userId, projectId, regionId, mapId, name, type, enabled, order, direction, speedLimit,
        headingDeg, gson.toJson(startPose), gson.toJson(endPose), gson.toJson(points),
    )

private fun ProjectRoadNetworkDefinition.toEntity(userId: String, projectId: String, gson: Gson) =
    RoadNetworkEntity(userId, projectId, mapId, version, updatedAt, closed, gson.toJson(points))

private fun LocalProjectFile.toEntity() = ProjectFileEntity(
    userId, projectId, relativePath, localPath, fileId, code, sizeBytes
)

private fun ProjectFileEntity.toModel() = LocalProjectFile(
    userId, projectId, relativePath, localPath, fileId, code, sizeBytes
)

/** Room 中的紧凑 JSON 仅在 Repository 边界还原为模型。 */
private fun MapRegionEntity.toModel(gson: Gson) = ProjectRegionDefinition(
    regionId = regionId,
    name = name,
    mapId = mapId,
    type = type,
    enabled = enabled,
    order = sortOrder,
    direction = direction,
    speedLimit = speedLimit,
    headingDeg = headingDeg,
    startPose = gson.fromJson(startPoseJson, ProjectPose::class.java),
    endPose = gson.fromJson(endPoseJson, ProjectPose::class.java),
    points = gson.fromJson(pointsJson, object : TypeToken<List<ProjectCoordinate>>() {}.type),
)

/** Room 中的紧凑 JSON 仅在 Repository 边界还原为模型。 */
private fun RoadNetworkEntity.toModel(gson: Gson) = ProjectRoadNetworkDefinition(
    mapId = mapId,
    version = version,
    updatedAt = updatedAt,
    closed = closed,
    points = gson.fromJson(pointsJson, object : TypeToken<List<ProjectCoordinate>>() {}.type),
)
