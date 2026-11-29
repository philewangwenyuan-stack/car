package com.sinelynx.bricktransporter.core.model.entity

import kotlinx.serialization.Serializable

/**
 * 任务台账列表实体
 */
@Serializable
data class TaskItem(
    val id: String,
    val devices: List<String>,
    val startTime: String,
    val endTime: String,
    val status: String, // "待发", "运行中", "已完成"
)
