package com.sinelynx.bricktransporter.core.mqtt.client

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** 多设备命令部分或全部失败，并保留每台失败设备的原始原因。 */
class DeviceBatchException(
    val failures: Map<String, Throwable>,
) : Exception(
    failures.entries.joinToString(
        prefix = "以下设备操作失败：",
        separator = "；",
    ) { (deviceId, error) -> "$deviceId(${error.message ?: "未知错误"})" },
)

internal suspend fun executeDeviceBatchOrThrow(
    deviceIds: Set<String>,
    emptyMessage: String,
    block: suspend (String) -> Unit,
) {
    require(deviceIds.isNotEmpty()) { emptyMessage }
    val failures = coroutineScope {
        deviceIds.map { deviceId ->
            async {
                runCatching { block(deviceId) }.exceptionOrNull()?.let { deviceId to it }
            }
        }.awaitAll().filterNotNull().toMap()
    }
    if (failures.isNotEmpty()) throw DeviceBatchException(failures)
}
