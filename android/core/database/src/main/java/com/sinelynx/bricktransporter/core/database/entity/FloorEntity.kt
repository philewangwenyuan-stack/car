package com.sinelynx.bricktransporter.core.database.entity

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "user_floor",
    primaryKeys = ["userId", "projectId", "floorId"],
    indices = [
        Index(value = ["userId", "projectId"]),
    ],
)
data class FloorEntity(
    val userId: String,
    val projectId: String,
    val floorId: String,
    val floorName: String,
    val buildingId: String,
    val buildingName: String,
    val sortOrder: Int = 0,
)
