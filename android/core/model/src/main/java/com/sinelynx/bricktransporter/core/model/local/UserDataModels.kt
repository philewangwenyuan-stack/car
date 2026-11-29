package com.sinelynx.bricktransporter.core.model.local

/** 本地缓存中的用户文件入口，不约束文件内部格式。 */
data class LocalUserFileIndex(
    val userId: String,
    val mapCatalogFileId: String? = null,
    val taskFileId: String? = null,
    val mapSyncedAt: Long? = null,
    val taskSyncedAt: Long? = null,
)

data class LocalFloor(
    val userId: String,
    val projectId: String,
    val floorId: String,
    val floorName: String,
    val buildingId: String,
    val buildingName: String,
    val sortOrder: Int = 0,
)

data class LocalMap(
    val userId: String,
    val projectId: String,
    val mapId: String,
    val floorId: String,
    val mapName: String,
    val updatedAt: Long,
    val mapOrder: Int,
    val stcmLocalPath: String?,
    val rawGridLocalPath: String,
    val previewRawLocalPath: String?,
    val previewOverlayLocalPath: String?,
    val gridWidth: Int,
    val gridHeight: Int,
    val resolution: Double,
    val originX: Double,
    val originY: Double,
    val areaSquareMeters: Double? = null,
    val estimatedDurationSeconds: Long? = null,
    val alignmentYawDeg: Double = 0.0,
)
