package com.sinelynx.bricktransporter.core.database.entity

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "task_record",
    primaryKeys = ["userId", "projectId", "taskId"],
    indices = [
        Index(value = ["userId", "projectId", "startTime"]),
        Index(value = ["userId", "projectId", "createdAt"]),
    ],
)
data class TaskEntity(
    val userId: String,
    val projectId: String,
    val taskId: String,
    val devicesJson: String = "[]",
    val runSpeed: Double,
    val loadingPointsJson: String,
    val unloadingPointsJson: String,
    val parkingPointsJson: String,
    val startTime: Long,
    val endTime: Long = 0L,
    val status: String,
    val createdAt: Long = System.currentTimeMillis(),
)
