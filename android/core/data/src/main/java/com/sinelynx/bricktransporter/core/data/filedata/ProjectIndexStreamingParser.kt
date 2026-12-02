package com.sinelynx.bricktransporter.core.data.filedata

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.sinelynx.bricktransporter.core.model.local.AndroidTaskItemDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectCoordinate
import com.sinelynx.bricktransporter.core.model.local.ProjectMapDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectMapIndex
import com.sinelynx.bricktransporter.core.model.local.ProjectPointDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectPose
import com.sinelynx.bricktransporter.core.model.local.ProjectRegionDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectRoadNetworkDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskLoadingPointDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskParkingPointDefinition
import com.sinelynx.bricktransporter.core.model.local.TaskUnloadingPointDefinition
import java.io.File
import java.io.InputStreamReader

/**
 * 流式解析项目索引后的导入数据。
 *
 * JSON 文本和完整 DOM 不会驻留内存；这里只保留 Room 原子导入需要的强类型集合。
 */
internal data class ParsedProjectBundleIndex(
    val index: ProjectMapIndex,
    val tasks: List<ProjectTaskDefinition>,
    val androidTasksById: Map<String, AndroidTaskItemDefinition>,
)

/** 使用 Gson [JsonReader] 顺序读取项目索引，避免构造完整 JSON DOM。 */
internal class ProjectIndexParser {
    /** 兼容现有解析测试及仅需要地图索引的调用。 */
    fun parse(file: File): ProjectMapIndex = parseBundle(file).index

    /**
     * 一次读取 project_index.json，并流式读取同目录下可选的 Android/task_index.json。
     */
    fun parseBundle(file: File): ParsedProjectBundleIndex {
        require(file.isFile) { "缺少 project_index.json" }
        val parsed = file.openJsonReader().use(::readProjectIndex)
        val androidTaskFile = File(file.parentFile, "Android/task_index.json")
        val androidTasksById = if (androidTaskFile.isFile) {
            runCatching {
                androidTaskFile.openJsonReader().use(::readAndroidTasks).associateBy { it.taskId }
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        return parsed.copy(androidTasksById = androidTasksById)
    }

    private fun readProjectIndex(reader: JsonReader): ParsedProjectBundleIndex {
        var projectId = ""
        var updatedAt = 0L
        var maps = emptyList<ProjectMapDefinition>()
        var points = emptyList<ProjectPointDefinition>()
        var regions = emptyList<ProjectRegionDefinition>()
        var roadNetworks = emptyList<ProjectRoadNetworkDefinition>()
        var tasks = emptyList<ProjectTaskDefinition>()

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "projectId" -> projectId = reader.nextScalarString()
                "updatedAt" -> updatedAt = reader.nextLongOrDefault()
                "maps" -> maps = reader.readObjectArrayIndexed(::readMap)
                "points" -> points = reader.readObjectArray(::readPoint)
                "regions" -> regions = reader.readObjectArray(::readRegion)
                "roadNetworks" -> roadNetworks = reader.readObjectArray(::readRoadNetwork)
                "tasks" -> tasks = readTasks(reader)
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        require(projectId.isNotBlank()) { "projectId 不能为空" }
        return ParsedProjectBundleIndex(
            index = ProjectMapIndex(
                projectId = projectId,
                updatedAt = updatedAt,
                maps = maps,
                points = points,
                regions = regions,
                roadNetworks = roadNetworks,
                // 任务已在同一次流式读取中转为强类型列表，无需保留原始 JSON。
                rawTasks = null,
            ),
            tasks = tasks,
            androidTasksById = emptyMap(),
        )
    }

    private fun readMap(reader: JsonReader, order: Int): ProjectMapDefinition {
        var mapId = ""
        var mapName = ""
        var floorId = ""
        var floorName = ""
        var rawGridPath = ""
        var pcdPath = ""
        var alignmentYawDeg = 0.0
        reader.readObjectFields { name ->
            when (name) {
                "mapId" -> mapId = reader.nextScalarString()
                "mapName" -> mapName = reader.nextScalarString()
                "floorId" -> floorId = reader.nextScalarString()
                "floorName" -> floorName = reader.nextScalarString()
                "rawGridPath" -> rawGridPath = reader.nextScalarString()
                "stcmPath" -> pcdPath = reader.nextScalarString()
                "alignmentYawDeg" -> alignmentYawDeg = reader.nextDoubleOrDefault()
                else -> reader.skipValue()
            }
        }
        require(mapId.isNotBlank()) { "mapId 不能为空" }
        require(floorId.isNotBlank()) { "floorId 不能为空" }
        require(rawGridPath.isNotBlank()) { "rawGridPath 不能为空" }
        require(pcdPath.isNotBlank()) { "stcmPath 不能为空" }
        return ProjectMapDefinition(
            mapId = mapId,
            mapName = mapName,
            floorId = floorId,
            floorName = floorName,
            rawGridPath = rawGridPath,
            stcmPath = pcdPath,
            order = order,
            alignmentYawDeg = alignmentYawDeg,
        )
    }

    private fun readPoint(reader: JsonReader): ProjectPointDefinition {
        var pointId = ""
        var name = ""
        var mapId = ""
        var type = ""
        var x = 0.0
        var y = 0.0
        var headingRad = 0.0
        var elevatorDeviceCode = ""
        var elevatorPointId = ""
        var enabled = false
        reader.readObjectFields { field ->
            when (field) {
                "pointId" -> pointId = reader.nextScalarString()
                "name" -> name = reader.nextScalarString()
                "mapId" -> mapId = reader.nextScalarString()
                "type" -> type = reader.nextScalarString()
                "x" -> x = reader.nextDoubleOrDefault()
                "y" -> y = reader.nextDoubleOrDefault()
                "headingRad" -> headingRad = reader.nextDoubleOrDefault()
                "elevatorDeviceCode" -> elevatorDeviceCode = reader.nextScalarString()
                "elevatorPointId" -> elevatorPointId = reader.nextScalarString()
                "enabled" -> enabled = reader.nextBooleanOrDefault()
                else -> reader.skipValue()
            }
        }
        require(pointId.isNotBlank()) { "pointId 不能为空" }
        require(mapId.isNotBlank()) { "mapId 不能为空" }
        return ProjectPointDefinition(
            pointId = pointId,
            name = name,
            mapId = mapId,
            type = type,
            x = x,
            y = y,
            headingRad = headingRad,
            elevatorDeviceCode = elevatorDeviceCode,
            enabled = enabled,
            elevatorPointId = elevatorPointId,
        )
    }

    private fun readRegion(reader: JsonReader): ProjectRegionDefinition {
        var regionId = ""
        var name = ""
        var mapId = ""
        var type = ""
        var enabled = false
        var order = 0
        var direction = ""
        var speedLimit = 0.0
        var headingDeg = 0.0
        var startPose = ProjectPose(0.0, 0.0, 0.0)
        var endPose = ProjectPose(0.0, 0.0, 0.0)
        var points = emptyList<ProjectCoordinate>()
        reader.readObjectFields { field ->
            when (field) {
                "regionId" -> regionId = reader.nextScalarString()
                "name" -> name = reader.nextScalarString()
                "mapId" -> mapId = reader.nextScalarString()
                "type" -> type = reader.nextScalarString()
                "enabled" -> enabled = reader.nextBooleanOrDefault()
                "order" -> order = reader.nextIntOrDefault()
                "direction" -> direction = reader.nextScalarString()
                "speedLimit" -> speedLimit = reader.nextDoubleOrDefault()
                "headingDeg" -> headingDeg = reader.nextDoubleOrDefault()
                "startPose" -> startPose = readPose(reader)
                "endPose" -> endPose = readPose(reader)
                "points" -> points = reader.readObjectArray(::readCoordinate)
                else -> reader.skipValue()
            }
        }
        require(regionId.isNotBlank()) { "regionId 不能为空" }
        require(mapId.isNotBlank()) { "mapId 不能为空" }
        return ProjectRegionDefinition(
            regionId, name, mapId, type, enabled, order, direction, speedLimit, headingDeg,
            startPose, endPose, points
        )
    }

    private fun readRoadNetwork(reader: JsonReader): ProjectRoadNetworkDefinition {
        var mapId = ""
        var version = 0
        var updatedAt = 0L
        var closed = false
        var points = emptyList<ProjectCoordinate>()
        reader.readObjectFields { field ->
            when (field) {
                "mapId" -> mapId = reader.nextScalarString()
                "version" -> version = reader.nextIntOrDefault()
                "updatedAt" -> updatedAt = reader.nextLongOrDefault()
                "closed" -> closed = reader.nextBooleanOrDefault()
                "points" -> points = reader.readObjectArray(::readCoordinate)
                else -> reader.skipValue()
            }
        }
        require(mapId.isNotBlank()) { "mapId 不能为空" }
        return ProjectRoadNetworkDefinition(mapId, version, updatedAt, closed, points)
    }

    private fun readPose(reader: JsonReader): ProjectPose {
        var x = 0.0
        var y = 0.0
        var headingRad = 0.0
        reader.readObjectFields { field ->
            when (field) {
                "x" -> x = reader.nextDoubleOrDefault()
                "y" -> y = reader.nextDoubleOrDefault()
                "headingRad" -> headingRad = reader.nextDoubleOrDefault()
                else -> reader.skipValue()
            }
        }
        return ProjectPose(x, y, headingRad)
    }

    private fun readCoordinate(reader: JsonReader): ProjectCoordinate {
        var x = 0.0
        var y = 0.0
        var z = 0.0
        reader.readObjectFields { field ->
            when (field) {
                "x" -> x = reader.nextDoubleOrDefault()
                "y" -> y = reader.nextDoubleOrDefault()
                "z" -> z = reader.nextDoubleOrDefault()
                else -> reader.skipValue()
            }
        }
        return ProjectCoordinate(x, y, z)
    }

    private fun readTasks(reader: JsonReader): List<ProjectTaskDefinition> {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return emptyList()
        }
        val tasks = mutableListOf<ProjectTaskDefinition>()
        reader.beginArray()
        while (reader.hasNext()) {
            readTask(reader)?.let(tasks::add)
        }
        reader.endArray()
        return tasks
    }

    private fun readTask(reader: JsonReader): ProjectTaskDefinition? {
        var projectId = ""
        var taskId = ""
        var loadingPoints = emptyList<TaskLoadingPointDefinition>()
        var unloadingPoints = emptyList<TaskUnloadingPointDefinition>()
        var parkingPoints = emptyList<TaskParkingPointDefinition>()
        var runSpeed = 0.1
        reader.readObjectFields { field ->
            when (field) {
                "projectId" -> projectId = reader.nextScalarString()
                "taskId" -> taskId = reader.nextScalarString()
                "loadingPoints" -> loadingPoints = reader.readObjectArrayNotNull(::readLoadingPoint)
                "unloadingPoints" -> unloadingPoints = reader.readObjectArrayNotNull(::readUnloadingPoint)
                "parkingPoints" -> parkingPoints = reader.readObjectArrayNotNull(::readParkingPoint)
                "runSpeed" -> runSpeed = reader.nextDoubleOrDefault(0.1)
                else -> reader.skipValue()
            }
        }
        if (projectId.isBlank() || taskId.isBlank()) return null
        return ProjectTaskDefinition(
            projectId, taskId, loadingPoints, unloadingPoints, parkingPoints, runSpeed
        )
    }

    private fun readLoadingPoint(reader: JsonReader): TaskLoadingPointDefinition? {
        var pointId = ""
        var mapId = ""
        reader.readObjectFields { field ->
            when (field) {
                "pointId" -> pointId = reader.nextScalarString()
                "mapId" -> mapId = reader.nextScalarString()
                else -> reader.skipValue()
            }
        }
        return if (pointId.isNotBlank() && mapId.isNotBlank()) {
            TaskLoadingPointDefinition(pointId, mapId)
        } else null
    }

    private fun readUnloadingPoint(reader: JsonReader): TaskUnloadingPointDefinition? {
        var pointId = ""
        var mapId = ""
        var repeat = 1
        var outbound = emptyList<String>()
        var returning = emptyList<String>()
        var outboundStops = emptyList<String>()
        var returnStops = emptyList<String>()
        reader.readObjectFields { field ->
            when (field) {
                "pointId" -> pointId = reader.nextScalarString()
                "mapId" -> mapId = reader.nextScalarString()
                "repeat" -> repeat = reader.nextIntOrDefault(1)
                "outboundWaypointIds" -> outbound = reader.readStringList()
                "returnWaypointIds" -> returning = reader.readStringList()
                "outboundStopWaypointIds" -> outboundStops = reader.readStringList()
                "returnStopWaypointIds" -> returnStops = reader.readStringList()
                else -> reader.skipValue()
            }
        }
        return if (pointId.isNotBlank() && mapId.isNotBlank()) {
            TaskUnloadingPointDefinition(pointId, mapId, repeat, outbound, returning, outboundStops, returnStops)
        } else null
    }

    private fun JsonReader.readStringList(): List<String> = buildList {
        if (peek() != JsonToken.BEGIN_ARRAY) {
            skipValue()
            return@buildList
        }
        beginArray()
        while (hasNext()) add(nextScalarString())
        endArray()
    }

    private fun readParkingPoint(reader: JsonReader): TaskParkingPointDefinition? {
        var mapId = ""
        var pointId = ""
        var elevatorPointId = ""
        var elevatorDeviceCode = ""
        var exitPointId = ""
        reader.readObjectFields { field ->
            when (field) {
                "mapId" -> mapId = reader.nextScalarString()
                "pointId" -> pointId = reader.nextScalarString()
                "elevatorPointId" -> elevatorPointId = reader.nextScalarString()
                "elevatorDeviceCode" -> elevatorDeviceCode = reader.nextScalarString()
                "exitPointId" -> exitPointId = reader.nextScalarString()
                else -> reader.skipValue()
            }
        }
        return if (
            pointId.isNotBlank() &&
            mapId.isNotBlank() &&
            elevatorPointId.isNotBlank() &&
            elevatorDeviceCode.isNotBlank()
        ) {
            TaskParkingPointDefinition(mapId, pointId, elevatorPointId, elevatorDeviceCode, exitPointId)
        } else null
    }

    private fun readAndroidTasks(reader: JsonReader): List<AndroidTaskItemDefinition> {
        var tasks = emptyList<AndroidTaskItemDefinition>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "tasks" -> tasks = reader.readObjectArrayNotNull(::readAndroidTask)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return tasks
    }

    private fun readAndroidTask(reader: JsonReader): AndroidTaskItemDefinition? {
        var taskId = ""
        var devices = emptyList<String>()
        var startTime = 0L
        var endTime = 0L
        var status = "执行中"
        reader.readObjectFields { field ->
            when (field) {
                "taskId" -> taskId = reader.nextScalarString()
                "devices" -> devices = reader.readScalarStringArray()
                "startTime" -> startTime = reader.nextLongOrDefault()
                "endTime" -> endTime = reader.nextLongOrDefault()
                "status" -> status = reader.nextScalarString("执行中")
                else -> reader.skipValue()
            }
        }
        return taskId.takeIf(String::isNotBlank)?.let {
            AndroidTaskItemDefinition(it, devices, startTime, endTime, status)
        }
    }
}

private fun File.openJsonReader(): JsonReader =
    JsonReader(InputStreamReader(inputStream().buffered(), Charsets.UTF_8))

private inline fun JsonReader.readObjectFields(block: (String) -> Unit) {
    beginObject()
    while (hasNext()) block(nextName())
    endObject()
}

private inline fun <T> JsonReader.readObjectArray(readItem: (JsonReader) -> T): List<T> {
    if (peek() != JsonToken.BEGIN_ARRAY) {
        skipValue()
        return emptyList()
    }
    val result = mutableListOf<T>()
    beginArray()
    while (hasNext()) result += readItem(this)
    endArray()
    return result
}

private inline fun <T : Any> JsonReader.readObjectArrayNotNull(
    readItem: (JsonReader) -> T?,
): List<T> {
    if (peek() != JsonToken.BEGIN_ARRAY) {
        skipValue()
        return emptyList()
    }
    val result = mutableListOf<T>()
    beginArray()
    while (hasNext()) readItem(this)?.let(result::add)
    endArray()
    return result
}

private inline fun <T> JsonReader.readObjectArrayIndexed(
    readItem: (JsonReader, Int) -> T,
): List<T> {
    if (peek() != JsonToken.BEGIN_ARRAY) {
        skipValue()
        return emptyList()
    }
    val result = mutableListOf<T>()
    beginArray()
    var index = 0
    while (hasNext()) result += readItem(this, index++)
    endArray()
    return result
}

private fun JsonReader.readScalarStringArray(): List<String> {
    if (peek() != JsonToken.BEGIN_ARRAY) {
        skipValue()
        return emptyList()
    }
    val result = mutableListOf<String>()
    beginArray()
    while (hasNext()) result += nextScalarString()
    endArray()
    return result
}

private fun JsonReader.nextScalarString(default: String = ""): String = when (peek()) {
    JsonToken.STRING, JsonToken.NUMBER -> nextString()
    JsonToken.BOOLEAN -> nextBoolean().toString()
    JsonToken.NULL -> {
        nextNull()
        default
    }
    else -> {
        skipValue()
        default
    }
}

private fun JsonReader.nextLongOrDefault(default: Long = 0L): Long =
    nextScalarString().toLongOrNull() ?: default

private fun JsonReader.nextIntOrDefault(default: Int = 0): Int =
    nextScalarString().toIntOrNull() ?: default

private fun JsonReader.nextDoubleOrDefault(default: Double = 0.0): Double =
    nextScalarString().toDoubleOrNull() ?: default

private fun JsonReader.nextBooleanOrDefault(default: Boolean = false): Boolean =
    nextScalarString().toBooleanStrictOrNull() ?: default
