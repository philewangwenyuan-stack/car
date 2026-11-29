package com.sinelynx.bricktransporter.core.database.entity

import androidx.room.Entity
import androidx.room.Index

/** 地图点位缓存，坐标字段均为米制世界坐标。 */
@Entity(
    tableName = "map_point",
    primaryKeys = ["userId", "projectId", "pointId"],
    indices = [Index(value = ["userId", "projectId", "mapId", "type"])],
)
data class MapPointEntity(
    val userId: String,
    val projectId: String,
    val pointId: String,
    val mapId: String,
    val name: String,
    val type: String,
    val worldX: Double,
    val worldY: Double,
    val headingRad: Double,
    val elevatorDeviceCode: String,
    val enabled: Boolean,
    val elevatorPointId: String = "",
)

/** 地图区域缓存；顶点使用紧凑 JSON 保存，由 Repository 转为强类型坐标。 */
@Entity(
    tableName = "map_region",
    primaryKeys = ["userId", "projectId", "regionId"],
    indices = [Index(value = ["userId", "projectId", "mapId"])],
)
data class MapRegionEntity(
    val userId: String,
    val projectId: String,
    val regionId: String,
    val mapId: String,
    val name: String,
    val type: String,
    val enabled: Boolean,
    val sortOrder: Int,
    val direction: String,
    val speedLimit: Double,
    val headingDeg: Double,
    val startPoseJson: String,
    val endPoseJson: String,
    val pointsJson: String,
)

/** 路网缓存；顶点使用紧凑 JSON 保存。 */
@Entity(
    tableName = "road_network",
    primaryKeys = ["userId", "projectId", "mapId"],
)
data class RoadNetworkEntity(
    val userId: String,
    val projectId: String,
    val mapId: String,
    val version: Int,
    val updatedAt: Long,
    val closed: Boolean,
    val pointsJson: String,
)

/** 项目根目录中的文件清单，远端标识在下载协议明确后补齐。 */
@Entity(
    tableName = "project_file",
    primaryKeys = ["userId", "projectId", "relativePath"],
    indices = [Index(value = ["userId", "projectId"])],
)
data class ProjectFileEntity(
    val userId: String,
    val projectId: String,
    val relativePath: String,
    val localPath: String,
    val fileId: String?,
    val code: String?,
    val sizeBytes: Long,
)

/** 一份已成功导入的项目快照版本。 */
@Entity(tableName = "project_map_sync", primaryKeys = ["userId", "projectId"])
data class ProjectMapSyncEntity(
    val userId: String,
    val projectId: String,
    val projectUpdatedAt: Long,
    val syncedAt: Long,
)
