package com.sinelynx.bricktransporter.core.database.entity

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "user_map",
    primaryKeys = ["userId", "projectId", "mapId"],
    indices = [
        Index(value = ["userId", "projectId", "floorId"]),
        Index(value = ["userId", "projectId", "mapOrder"]),
    ],
)
data class UserMapEntity(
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
