package com.sinelynx.bricktransporter.core.model.local

import kotlinx.serialization.Serializable

/**
 * TileCarrierProject/Android/task_index.json 的结构定义。
 *
 * 持久化存储 Android 客户端特有的任务元数据（如设备 code、设备名称、开始结束时间、状态等）。
 */
@Serializable
data class AndroidTaskIndexDefinition(
    val projectId: String,
    val updatedAt: Long,
    val tasks: List<AndroidTaskItemDefinition> = emptyList(),
)

@Serializable
data class AndroidTaskItemDefinition(
    val taskId: String,
    val devices: List<String> = emptyList(),
    val startTime: Long = 0L,
    val endTime: Long = 0L,
    val status: String = "执行中",
)
