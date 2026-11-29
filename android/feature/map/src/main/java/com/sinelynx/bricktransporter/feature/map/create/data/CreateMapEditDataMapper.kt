package com.sinelynx.bricktransporter.feature.map.create.data

import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.TaskPointData
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun JsonElement?.toCreateMapRoadPoints(): List<MapWorldPoint> {
    if (this == null) return emptyList()
    val values = when (this) {
        is JsonArray -> this
        is JsonObject -> this["points"]?.jsonArray ?: return emptyList()
        else -> error("路网数据格式无效")
    }
    return values.mapIndexed { index, element ->
        val point = element.jsonObject
        val x = point["x"]?.jsonPrimitive?.doubleOrNull
            ?: error("路网第 ${index + 1} 个点缺少有效 x")
        val y = point["y"]?.jsonPrimitive?.doubleOrNull
            ?: error("路网第 ${index + 1} 个点缺少有效 y")
        require(x.isFinite() && y.isFinite()) { "路网第 ${index + 1} 个点坐标无效" }
        MapWorldPoint(x.toFloat(), y.toFloat())
    }
}

internal fun List<TaskPointData>.toCreateMapRecordedPoints(): List<CreateMapRecordedPoint> {
    val sequences = mutableMapOf<CreateMapPointType, Int>()
    return mapNotNull { point ->
        val pointType = point.type.toCreateMapPointType() ?: return@mapNotNull null
        val sequence = sequences.getOrDefault(pointType, 0) + 1
        sequences[pointType] = sequence
        CreateMapRecordedPoint(
            id = point.pointId,
            sequence = sequence,
            type = pointType,
            pose = DevicePosePayload(
                x = point.x.toFloat(),
                y = point.y.toFloat(),
                headingDeg = point.headingDeg.toFloat(),
            ),
            persistedName = point.name,
            enabled = point.enabled,
            isPersisted = true,
        )
    }
}

private fun String.toCreateMapPointType(): CreateMapPointType? = when (trim().lowercase()) {
    "loading" -> CreateMapPointType.BRICK_PICKUP
    "unloading" -> CreateMapPointType.BRICK_DROPOFF
    "elevator" -> CreateMapPointType.ELEVATOR
    "parking" -> CreateMapPointType.PARKING
        "elevator_exit" -> CreateMapPointType.ELEVATOR_EXIT
        "waypoint" -> CreateMapPointType.WAYPOINT
    else -> null
}
