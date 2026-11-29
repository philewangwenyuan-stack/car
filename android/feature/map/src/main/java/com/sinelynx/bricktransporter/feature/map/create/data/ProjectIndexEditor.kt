package com.sinelynx.bricktransporter.feature.map.create.data

import com.sinelynx.bricktransporter.core.model.local.ProjectTaskDefinition
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapCircleRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapClearRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapControlRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapDraft
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapPointType
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRecordedPoint
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRectangleRegion
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionShape
import com.sinelynx.bricktransporter.feature.map.create.model.CreateMapRegionType
import com.sinelynx.bricktransporter.feature.map.create.model.MapWorldPoint
import com.sinelynx.bricktransporter.feature.map.create.model.DEFAULT_ROAD_WIDTH_M
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 基于原始 `JsonObject` 加载和定向修改目标地图，避免全量重建时丢失未知扩展字段。
 */
class ProjectIndexEditor @Inject constructor(
    private val pgmMapDecoder: PgmMapDecoder,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    /**
     * 从完整工作区加载目标地图和可编辑草稿。
     *
     * PGM 解码和 JSON 文件读取在 IO 线程执行。未知类型区域、点位及根扩展字段不会进入 UI，
     * 但会保留在 [ProjectEditingBundle.originalJson] 供最终合并透传。
     *
     * @param workspaceRoot `TileCarrierProject` 工作区根目录。
     * @param mapId 目标地图 ID。
     * @return 可供 Step 2～4 共用的原始 JSON 与解码草稿；必需资源缺失或格式非法时返回失败。
     */
    suspend fun load(workspaceRoot: File, mapId: String): Result<ProjectEditingBundle> =
        withContext(Dispatchers.IO) {
            runCatching {
                val indexFile = File(workspaceRoot, PROJECT_INDEX_FILE)
                if (!indexFile.isFile) {
                    indexFile.writeText(
                        """
                        {
                          "projectId": "",
                          "updatedAt": "${System.currentTimeMillis()}",
                          "maps": [],
                          "points": [],
                          "regions": [],
                          "roadNetworks": [],
                          "tasks": ""
                        }
                        """.trimIndent(),
                        Charsets.UTF_8,
                    )
                }
                val root = json.parseToJsonElement(indexFile.readText(Charsets.UTF_8)).jsonObject
                val map = root.array(MAPS).map(JsonElement::jsonObject)
                    .firstOrNull { it.string(MAP_ID) == mapId }
                    ?: JsonObject(mapOf(
                        MAP_ID to JsonPrimitive(mapId),
                        MAP_NAME to JsonPrimitive(""),
                        FLOOR_ID to JsonPrimitive(""),
                        FLOOR_NAME to JsonPrimitive(""),
                        RAW_GRID_PATH to JsonPrimitive("map_states/$mapId/raw_grid"),
                        EMBEDDED_MAP_PATH to JsonPrimitive(defaultPcdPath(mapId)),
                    ))
                map.requiredString(EMBEDDED_MAP_PATH)
                val rawGridPath = map.requiredString(RAW_GRID_PATH)
                val rawGrid = workspaceRoot.safeResolve(rawGridPath)
                require(rawGrid.isDirectory) { "地图 $mapId 缺少 raw_grid 目录" }
                val yaml = File(rawGrid, MAP_YAML)
                val raster = pgmMapDecoder.decode(workspaceRoot, yaml).getOrThrow()

                val clearRegions = root.array(REGIONS).map(JsonElement::jsonObject)
                    .filter { it.string(MAP_ID) == mapId && it.string(TYPE) == TYPE_ERASE }
                    .mapNotNull { region ->
                        region.worldPoints().takeIf { it.size >= 3 }?.let { points ->
                            CreateMapClearRegion(
                                id = stableLongId(region.requiredString(REGION_ID)),
                                points = points,
                                regionId = region.requiredString(REGION_ID),
                            )
                        }
                    }
                val controls = root.array(REGIONS).map(JsonElement::jsonObject)
                    .filter { it.string(MAP_ID) == mapId && it.string(TYPE) in CONTROL_TYPES }
                    .mapNotNull(JsonObject::toControlRegion)
                val points = root.array(POINTS).map(JsonElement::jsonObject)
                    .filter { it.string(MAP_ID) == mapId }
                    .mapNotNull(JsonObject::toRecordedPoint)
                val roadObject = root.array(ROAD_NETWORKS).map(JsonElement::jsonObject)
                    .firstOrNull { it.string(MAP_ID) == mapId }
                val road = roadObject?.worldPoints().orEmpty()
                val roadCenterLine = roadObject?.worldPoints(ROAD_CENTER_LINE).orEmpty()
                val roadWidthM = roadObject?.number(ROAD_WIDTH_M)?.toFloat()
                    ?.takeIf { it > 0f } ?: DEFAULT_ROAD_WIDTH_M

                ProjectEditingBundle(
                    workspaceRoot = workspaceRoot,
                    originalJson = root,
                    mapId = mapId,
                    mapName = map.string(MAP_NAME),
                    floorId = map.string(FLOOR_ID),
                    floorName = map.string(FLOOR_NAME),
                    draft = CreateMapDraft(
                        raster = raster,
                        roadCenterLine = roadCenterLine,
                        roadPolygon = road,
                        recordedPoints = points,
                        roadWidthM = roadWidthM,
                        mapClearRegions = clearRegions,
                        controlRegions = controls,
                    ),
                )
            }.onFailure { if (it is CancellationException) throw it }
        }

    /**
     * 将已经解码的编辑结果重基到服务器最新项目索引，不再次读取 YAML 或解码 PGM。
     *
     * 地图集合发生变化时拒绝继续发布；其他地图的数据和根级未知字段以最新服务器索引为准。
     */
    suspend fun rebaseForPublish(
        workspaceRoot: File,
        editingBundle: ProjectEditingBundle,
    ): Result<ProjectEditingBundle> = withContext(Dispatchers.IO) {
        runCatching {
            require(workspaceRoot.isDirectory) { "地图发布工作区不存在" }
            val indexFile = File(workspaceRoot, PROJECT_INDEX_FILE)
            require(indexFile.isFile) { "地图发布工作区缺少 $PROJECT_INDEX_FILE" }
            val latestRoot = json.parseToJsonElement(indexFile.readText(Charsets.UTF_8)).jsonObject
            val originalProjectId = editingBundle.originalJson.string("projectId")
            val latestProjectId = latestRoot.string("projectId")
            require(originalProjectId.isNotBlank() && originalProjectId == latestProjectId) {
                "服务器项目索引与当前编辑项目不一致"
            }

            val originalMapIds = editingBundle.originalJson.uniqueMapIds()
            val latestMapIds = latestRoot.uniqueMapIds()
            if (originalMapIds != latestMapIds || editingBundle.mapId !in latestMapIds) {
                throw ProjectMapSetConflictException()
            }
            val latestMap = latestRoot.array(MAPS)
                .map(JsonElement::jsonObject)
                .single { it.string(MAP_ID) == editingBundle.mapId }
            val latestFloorId = latestMap.string(FLOOR_ID)
            require(latestFloorId.isNotBlank()) { "云端地图缺少楼层 ID，无法保存" }

            editingBundle.copy(
                workspaceRoot = workspaceRoot,
                originalJson = latestRoot,
                mapName = latestMap.string(MAP_NAME),
                floorId = latestFloorId,
                floorName = latestMap.string(FLOOR_NAME),
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 为设备已上传的底图补写基础地图索引，不创建点位、区域或路网。
     * 同一 mapId 已存在时拒绝覆盖，避免底图与既有业务坐标失配。
     */
    suspend fun addUploadedMapAndWrite(
        workspaceRoot: File,
        mapId: String,
        mapName: String,
        floorId: String,
        floorName: String,
        alignmentYawDeg: Double?,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(workspaceRoot.isDirectory) { "地图上传工作区不存在" }
            require(mapId.isNotBlank()) { "地图 ID 不能为空" }
            require(floorId.isNotBlank()) { "楼层 ID 不能为空" }
            val indexFile = File(workspaceRoot, PROJECT_INDEX_FILE)
            require(indexFile.isFile) { "地图上传工作区缺少 $PROJECT_INDEX_FILE" }
            val root = json.parseToJsonElement(indexFile.readText(Charsets.UTF_8)).jsonObject
            val maps = root.array(MAPS).map(JsonElement::jsonObject)
            require(maps.none { it.string(MAP_ID) == mapId }) { "该地图已上传到云端，不能重复覆盖" }

            val rawGridPath = "map_states/$mapId/raw_grid"
            val rawGrid = workspaceRoot.safeResolve(rawGridPath)
            require(rawGrid.isDirectory && File(rawGrid, MAP_YAML).isFile) {
                "上传后的地图缺少 raw_grid/map.yaml"
            }
            val fields = mutableMapOf<String, JsonElement>(
                MAP_ID to JsonPrimitive(mapId),
                MAP_NAME to JsonPrimitive(mapName.trim().ifBlank { mapId }),
                FLOOR_ID to JsonPrimitive(floorId),
                FLOOR_NAME to JsonPrimitive(floorName.trim()),
                RAW_GRID_PATH to JsonPrimitive(rawGridPath),
                EMBEDDED_MAP_PATH to JsonPrimitive(defaultPcdPath(mapId)),
            )
            alignmentYawDeg?.takeIf(Double::isFinite)?.let {
                fields[ALIGNMENT_YAW_DEG] = numericString(it)
            }
            val merged = JsonObject(root + mapOf(
                UPDATED_AT to numericString(System.currentTimeMillis()),
                MAPS to JsonArray(maps + JsonObject(fields)),
            ))
            val temp = File(workspaceRoot, ".$PROJECT_INDEX_FILE.upload.tmp")
            try {
                temp.writeText(json.encodeToString(JsonObject.serializer(), merged), Charsets.UTF_8)
                json.parseToJsonElement(temp.readText(Charsets.UTF_8)).jsonObject
                Files.move(temp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
            indexFile
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 将 UI 草稿合并回原始 JSON 并原子替换工作区项目索引。
     *
     * 所有坐标均取 [CreateMapDraft] 的米制世界坐标，Bitmap 与 Canvas 缩放不参与序列化。
     * 对目标地图的已支持点位、区域和路网执行完整替换；其他地图、任务、未知字段和未知类型元素透传。
     *
     * @param bundle 初始加载结果，提供原始 JSON 与工作区。
     * @param draft Step 2～3 保存的最终草稿。
     * @param mapName 去除首尾空格后的非空地图名称。
     * @return 成功时返回已写入的 `project_index.json` 文件；校验或原子替换失败时返回失败。
     */
    suspend fun mergeAndWrite(
        bundle: ProjectEditingBundle,
        draft: CreateMapDraft,
        mapName: String,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedName = mapName.trim()
            require(normalizedName.isNotEmpty()) { "地图名称不能为空" }
            require(bundle.floorId.isNotBlank()) { "云端地图缺少楼层 ID，无法保存" }
            val root = bundle.originalJson
            val targetMapId = bundle.mapId

            val maps = root.array(MAPS).map(JsonElement::jsonObject).toMutableList()
            val mapIndex = maps.indexOfFirst { it.string(MAP_ID) == targetMapId }
            val existingMap = maps.getOrNull(mapIndex) ?: JsonObject(emptyMap())
            val pcdPath = existingMap.string(EMBEDDED_MAP_PATH)
                .ifBlank { defaultPcdPath(targetMapId) }
            val mapFields = mutableMapOf<String, JsonElement>(
                MAP_ID to JsonPrimitive(targetMapId),
                MAP_NAME to JsonPrimitive(normalizedName),
                RAW_GRID_PATH to JsonPrimitive(existingMap.string(RAW_GRID_PATH).ifBlank {
                    "map_states/$targetMapId/raw_grid"
                }),
                EMBEDDED_MAP_PATH to JsonPrimitive(pcdPath),
            )
            val mapUpdate = existingMap + mapFields
            if (mapIndex >= 0) maps[mapIndex] = JsonObject(mapUpdate) else maps += JsonObject(mapUpdate)

            val points = mergeSupportedById(
                original = root.array(POINTS),
                targetMapId = targetMapId,
                supportedTypes = POINT_TYPES,
                idKey = POINT_ID,
                replacements = draft.recordedPoints.map { it.toJson(targetMapId) },
            )
            val regionReplacements = buildList {
                addAll(draft.mapClearRegions.map { it.toJson(targetMapId) })
                addAll(draft.controlRegions.map { it.toJson(targetMapId) })
            }
            val regions = mergeSupportedById(
                original = root.array(REGIONS),
                targetMapId = targetMapId,
                supportedTypes = SUPPORTED_REGION_TYPES,
                idKey = REGION_ID,
                replacements = regionReplacements,
            )
            val originalRoads = root.array(ROAD_NETWORKS).filterNot {
                it.jsonObject.string(MAP_ID) == targetMapId
            }
            val previousRoad = root.array(ROAD_NETWORKS).map(JsonElement::jsonObject)
                .firstOrNull { it.string(MAP_ID) == targetMapId }
            val road = JsonObject(previousRoad.orEmpty() + mapOf(
                MAP_ID to JsonPrimitive(targetMapId),
                "version" to numericString((previousRoad?.number("version") ?: 0.0).toInt() + 1),
                UPDATED_AT to numericString(System.currentTimeMillis()),
                "closed" to booleanString(true),
                ROAD_CENTER_LINE to JsonArray(draft.roadCenterLine.map(MapWorldPoint::toCoordinateJson)),
                ROAD_WIDTH_M to numericString(draft.roadWidthM),
                POINTS to JsonArray(draft.roadPolygon.map(MapWorldPoint::toCoordinateJson)),
            ))
            val merged = JsonObject(root + mapOf(
                UPDATED_AT to numericString(System.currentTimeMillis()),
                MAPS to JsonArray(maps),
                POINTS to JsonArray(points),
                REGIONS to JsonArray(regions),
                ROAD_NETWORKS to JsonArray(originalRoads + road),
            ))
            val target = File(bundle.workspaceRoot, PROJECT_INDEX_FILE)
            val temp = File(bundle.workspaceRoot, ".$PROJECT_INDEX_FILE.tmp")
            try {
                temp.writeText(json.encodeToString(JsonObject.serializer(), merged), Charsets.UTF_8)
                val persisted = json.parseToJsonElement(temp.readText(Charsets.UTF_8)).jsonObject
                validatePublishIndex(
                    root = persisted,
                    expectedMapIds = root.uniqueMapIds() + targetMapId,
                    targetMapId = targetMapId,
                )
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
            target
            }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 从工作区项目索引中删除目标地图及其全部关联业务数据，并删除对应本地资源目录。
     *
     * 此挂起方法在 IO 线程执行。删除前会校验目标地图的栅格和嵌入式地图路径都位于
     * `map_states/{mapId}`，避免异常索引导致越界删除。`tasks`、其他地图及根节点未知字段
     * 均保持原样。任一校验、原子写入或目录删除失败时返回失败，调用方不得发布该工作区。
     *
     * @param workspaceRoot `TileCarrierProject` 删除工作区根目录。
     * @param mapId 待删除的项目内地图 ID。
     * @return 成功时返回新索引文件和已删除的地图相对目录。
     */
    suspend fun deleteMapAndWrite(
        workspaceRoot: File,
        mapId: String,
    ): Result<ProjectMapIndexDeletion> = withContext(Dispatchers.IO) {
        runCatching {
            require(workspaceRoot.isDirectory) { "地图删除工作区不存在" }
            require(mapId.isNotBlank()) { "地图 ID 不能为空" }
            val indexFile = File(workspaceRoot, PROJECT_INDEX_FILE)
            require(indexFile.isFile) { "删除工作区缺少 $PROJECT_INDEX_FILE" }
            val root = json.parseToJsonElement(indexFile.readText(Charsets.UTF_8)).jsonObject
            val targetMaps = root.array(MAPS).mapNotNull { it as? JsonObject }
                .filter { it.string(MAP_ID) == mapId }
            require(targetMaps.isNotEmpty()) { "项目索引中不存在地图 $mapId" }

            val relativeMapDirectory = "map_states/$mapId"
            val mapDirectory = workspaceRoot.safeResolve(relativeMapDirectory)
            targetMaps.forEach { map ->
                val rawGrid = workspaceRoot.safeResolve(map.requiredString(RAW_GRID_PATH))
                val pcd = workspaceRoot.safeResolve(
                    map.requiredString(EMBEDDED_MAP_PATH),
                )
                require(rawGrid.parentFile?.canonicalFile == mapDirectory.canonicalFile) {
                    "地图 $mapId 的 rawGridPath 不属于 $relativeMapDirectory"
                }
                require(pcd.parentFile?.canonicalFile == mapDirectory.canonicalFile) {
                    "地图 $mapId 的 stcmPath 不属于 $relativeMapDirectory"
                }
            }
            val merged = JsonObject(root + mapOf(
                UPDATED_AT to numericString(System.currentTimeMillis()),
                MAPS to root.array(MAPS).withoutMap(mapId),
                POINTS to root.array(POINTS).withoutMap(mapId),
                REGIONS to root.array(REGIONS).withoutMap(mapId),
                ROAD_NETWORKS to root.array(ROAD_NETWORKS).withoutMap(mapId),
            ))
            val temp = File(workspaceRoot, ".$PROJECT_INDEX_FILE.delete.tmp")
            try {
                temp.writeText(json.encodeToString(JsonObject.serializer(), merged), Charsets.UTF_8)
                json.parseToJsonElement(temp.readText(Charsets.UTF_8)).jsonObject
                Files.move(
                    temp.toPath(),
                    indexFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } finally {
                temp.delete()
            }
            if (mapDirectory.exists()) {
                check(mapDirectory.deleteRecursively()) { "无法删除本地地图目录：$relativeMapDirectory" }
            }
            ProjectMapIndexDeletion(
                mapId = mapId,
                projectIndexFile = indexFile,
                relativeMapDirectory = relativeMapDirectory,
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 将新建或修改的任务写回 project_index.json 的 `tasks` 节点，并原子替换工作区项目索引。
     *
     * @param workspaceRoot 编辑工作区根目录。
     * @param taskDefinition 拟保存的任务数据对象。
     * @return 成功时返回已更新的 `project_index.json` 文件。
     */
    suspend fun mergeTaskAndWrite(
        workspaceRoot: File,
        taskDefinition: ProjectTaskDefinition,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(workspaceRoot.isDirectory) { "工作区目录不存在" }
            val indexFile = File(workspaceRoot, PROJECT_INDEX_FILE)
            require(indexFile.isFile) { "工作区缺少 $PROJECT_INDEX_FILE" }

            val root = json.parseToJsonElement(indexFile.readText(Charsets.UTF_8)).jsonObject
            val currentTasks = root.array(TASKS).mapNotNull { it as? JsonObject }.toMutableList()

            val newTaskJson = json.encodeToJsonElement(ProjectTaskDefinition.serializer(), taskDefinition).jsonObject
            val existingIndex = currentTasks.indexOfFirst { it.string(TASK_ID) == taskDefinition.taskId }
            if (existingIndex >= 0) {
                currentTasks[existingIndex] = newTaskJson
            } else {
                currentTasks.add(newTaskJson)
            }

            val merged = JsonObject(root + mapOf(
                UPDATED_AT to numericString(System.currentTimeMillis()),
                TASKS to JsonArray(currentTasks),
            ))

            val temp = File(workspaceRoot, ".$PROJECT_INDEX_FILE.task.tmp")
            try {
                temp.writeText(json.encodeToString(JsonObject.serializer(), merged), Charsets.UTF_8)
                json.parseToJsonElement(temp.readText(Charsets.UTF_8)).jsonObject
                Files.move(temp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
            indexFile
        }.onFailure { if (it is CancellationException) throw it }
    }

    private companion object {
        const val PROJECT_INDEX_FILE = "project_index.json"
        const val MAP_YAML = "map.yaml"
        const val MAPS = "maps"
        const val POINTS = "points"
        const val REGIONS = "regions"
        const val ROAD_NETWORKS = "roadNetworks"
        const val ROAD_CENTER_LINE = "centerLine"
        const val ROAD_WIDTH_M = "widthM"
        const val TASKS = "tasks"
        const val MAP_ID = "mapId"
        const val MAP_NAME = "mapName"
        const val FLOOR_ID = "floorId"
        const val FLOOR_NAME = "floorName"
        const val ALIGNMENT_YAW_DEG = "alignmentYawDeg"
        const val RAW_GRID_PATH = "rawGridPath"
        const val EMBEDDED_MAP_PATH = "stcmPath"
        const val TYPE = "type"
        const val POINT_ID = "pointId"
        const val REGION_ID = "regionId"
        const val TASK_ID = "taskId"
        const val UPDATED_AT = "updatedAt"
        const val TYPE_ERASE = "erase"
        val POINT_TYPES = setOf("loading", "unloading", "elevator", "parking", "elevator_exit", "waypoint")
        val CONTROL_TYPES = setOf("obstacle", "slowdown", "oneWay")
        val SUPPORTED_REGION_TYPES = CONTROL_TYPES + TYPE_ERASE
    }
}

/**
 * Step 2～4 共享且只解码一次的编辑项目包。
 *
 * @property workspaceRoot 编辑工作区根目录。
 * @property originalJson 初始项目索引，用于最终保留未知字段。
 * @property mapId 当前目标地图 ID。
 * @property mapName 初始地图名称。
 * @property floorId 初始楼层 ID。
 * @property floorName 初始楼层名称。
 * @property draft 已从 PGM/YAML 和 JSON 恢复的可编辑草稿。
 */
data class ProjectEditingBundle(
    val workspaceRoot: File,
    val originalJson: JsonObject,
    val mapId: String,
    val mapName: String,
    val floorId: String,
    val floorName: String,
    val draft: CreateMapDraft,
)

/** 服务器地图集合在本次编辑期间发生变化，当前工作区不能安全提升为完整本地项目包。 */
class ProjectMapSetConflictException : IllegalStateException(MESSAGE) {
    companion object {
        const val MESSAGE = "云端地图列表已变化，请先同步后重新编辑"
    }
}

/**
 * 工作区地图索引删除结果。
 *
 * @property mapId 已删除地图 ID。
 * @property projectIndexFile 已原子写入的新项目索引。
 * @property relativeMapDirectory 已删除的工作区地图相对目录。
 */
data class ProjectMapIndexDeletion(
    val mapId: String,
    val projectIndexFile: File,
    val relativeMapDirectory: String,
)

/** 删除数组中全部引用目标地图的对象，并原样保留非对象扩展元素。 */
private fun JsonArray.withoutMap(mapId: String): JsonArray = JsonArray(filterNot { element ->
    (element as? JsonObject)?.string("mapId") == mapId
})

private fun mergeSupportedById(
    original: JsonArray,
    targetMapId: String,
    supportedTypes: Set<String>,
    idKey: String,
    replacements: List<JsonObject>,
): List<JsonElement> {
    val oldById = original.map(JsonElement::jsonObject).associateBy { it.string(idKey) }
    val passthrough = original.filter { item ->
        val value = item.jsonObject
        value.string("mapId") != targetMapId || value.string("type") !in supportedTypes
    }
    return passthrough + replacements.map { replacement ->
        JsonObject(oldById[replacement.string(idKey)].orEmpty() + replacement)
    }
}

internal fun CreateMapRecordedPoint.toJson(mapId: String) = JsonObject(mapOf(
    "pointId" to JsonPrimitive(id),
    "name" to JsonPrimitive(name),
    "mapId" to JsonPrimitive(mapId),
    "type" to JsonPrimitive(type.mqttType),
    "x" to numericString(pose.x),
    "y" to numericString(pose.y),
    "headingRad" to numericString(pose.headingDeg * PI / 180.0),
    "elevatorDeviceCode" to JsonPrimitive(elevatorDeviceCode),
    "elevatorPointId" to JsonPrimitive(elevatorPointId),
    "enabled" to booleanString(enabled),
))

private fun CreateMapClearRegion.toJson(mapId: String) = JsonObject(mapOf(
    "regionId" to JsonPrimitive(regionId), "name" to JsonPrimitive("地图擦除区$id"),
    "mapId" to JsonPrimitive(mapId), "type" to JsonPrimitive("erase"),
    "enabled" to booleanString(true), "order" to numericString(0),
    "points" to JsonArray(points.map(MapWorldPoint::toCoordinateJson)),
))

private fun CreateMapControlRegion.toJson(mapId: String): JsonObject {
    val protocolType = when (type) {
        CreateMapRegionType.FORBIDDEN -> "obstacle"
        CreateMapRegionType.SLOW -> "slowdown"
        CreateMapRegionType.ONE_WAY -> "oneWay"
    }
    val boundary = when (shape) {
        CreateMapRegionShape.RECTANGLE -> requireNotNull(rectangle).boundaryPoints()
        CreateMapRegionShape.CIRCLE -> requireNotNull(circle).boundaryPoints()
        CreateMapRegionShape.POLYGON -> emptyList()
    }
    val values = mutableMapOf<String, JsonElement>(
        "regionId" to JsonPrimitive(regionId), "name" to JsonPrimitive(type.label),
        "mapId" to JsonPrimitive(mapId), "type" to JsonPrimitive(protocolType),
        "enabled" to booleanString(true), "order" to numericString(0),
        "points" to JsonArray(boundary.map(MapWorldPoint::toCoordinateJson)),
    )
    if (type == CreateMapRegionType.SLOW) values["speedLimit"] = numericString(0.3)
    if (type == CreateMapRegionType.ONE_WAY) {
        val base = rectangle?.rotationDeg ?: 0f
        values["headingDeg"] = numericString(base + if (oneWayForward) 0f else 180f)
    }
    return JsonObject(values)
}

private fun CreateMapRectangleRegion.boundaryPoints(): List<MapWorldPoint> {
    val radians = rotationDeg * PI / 180.0
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    return listOf(
        -widthM / 2f to -heightM / 2f, widthM / 2f to -heightM / 2f,
        widthM / 2f to heightM / 2f, -widthM / 2f to heightM / 2f,
    ).map { (x, y) -> MapWorldPoint(center.x + x * c - y * s, center.y + x * s + y * c) }
}

private fun CreateMapCircleRegion.boundaryPoints(): List<MapWorldPoint> = List(32) { index ->
    val radians = 2.0 * PI * index / 32
    MapWorldPoint(center.x + radiusM * cos(radians).toFloat(), center.y + radiusM * sin(radians).toFloat())
}

private fun MapWorldPoint.toCoordinateJson() = JsonObject(mapOf(
    "x" to numericString(x), "y" to numericString(y), "z" to numericString(0),
))

private fun JsonObject.toRecordedPoint(): CreateMapRecordedPoint? {
    val pointType = when (string("type")) {
        "loading" -> CreateMapPointType.BRICK_PICKUP
        "unloading" -> CreateMapPointType.BRICK_DROPOFF
        "elevator" -> CreateMapPointType.ELEVATOR
        "parking" -> CreateMapPointType.PARKING
        "elevator_exit" -> CreateMapPointType.ELEVATOR_EXIT
        "waypoint" -> CreateMapPointType.WAYPOINT
        else -> return null
    }
    val persistedName = string("name")
    return CreateMapRecordedPoint(
        id = requiredString("pointId"),
        sequence = inferPointSequence(pointType, persistedName),
        type = pointType,
        pose = DevicePosePayload(number("x").toFloat(), number("y").toFloat(), (number("headingRad") * 180 / PI).toFloat()),
        elevatorDeviceCode = string("elevatorDeviceCode"),
        elevatorPointId = string("elevatorPointId"),
        persistedName = persistedName,
        enabled = boolean("enabled", true),
        isPersisted = true,
    )
}

internal fun inferPointSequence(type: CreateMapPointType, persistedName: String): Int =
    persistedName
        .trim()
        .takeIf { it.startsWith(type.namePrefix) }
        ?.removePrefix(type.namePrefix)
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
        ?: 0

private fun JsonObject.toControlRegion(): CreateMapControlRegion? {
    val points = worldPoints()
    if (points.size < 3) return null
    val type = when (string("type")) {
        "obstacle" -> CreateMapRegionType.FORBIDDEN
        "slowdown" -> CreateMapRegionType.SLOW
        "oneWay" -> CreateMapRegionType.ONE_WAY
        else -> return null
    }
    val minX = points.minOf(MapWorldPoint::x)
    val maxX = points.maxOf(MapWorldPoint::x)
    val minY = points.minOf(MapWorldPoint::y)
    val maxY = points.maxOf(MapWorldPoint::y)
    val heading = number("headingDeg").toFloat()
    return CreateMapControlRegion(
        id = stableLongId(requiredString("regionId")), type = type, shape = CreateMapRegionShape.RECTANGLE,
        rectangle = CreateMapRectangleRegion(
            center = MapWorldPoint((minX + maxX) / 2f, (minY + maxY) / 2f),
            widthM = (maxX - minX).coerceAtLeast(0.01f), heightM = (maxY - minY).coerceAtLeast(0.01f),
            rotationDeg = heading,
        ), regionId = requiredString("regionId"),
    )
}

private fun JsonObject.worldPoints(key: String = "points"): List<MapWorldPoint> = array(key).mapNotNull {
    val point = it as? JsonObject ?: return@mapNotNull null
    MapWorldPoint(point.number("x").toFloat(), point.number("y").toFloat())
}

private fun JsonObject.array(key: String): JsonArray = get(key) as? JsonArray ?: JsonArray(emptyList())

private fun JsonObject.uniqueMapIds(): Set<String> {
    val ids = array("maps").map(JsonElement::jsonObject).map { it.requiredString("mapId") }
    require(ids.distinct().size == ids.size) { "项目索引包含重复地图 ID" }
    return ids.toSet()
}

private fun validatePublishIndex(
    root: JsonObject,
    expectedMapIds: Set<String>,
    targetMapId: String,
) {
    require(root.string("projectId").isNotBlank()) { "projectId 不能为空" }
    val mapIds = root.uniqueMapIds()
    require(mapIds == expectedMapIds && targetMapId in mapIds) { "发布后的地图集合异常" }
    root.array("maps").map(JsonElement::jsonObject)
        .single { it.string("mapId") == targetMapId }
        .requiredString("floorId")
    listOf("points", "regions", "roadNetworks").forEach { key ->
        root.array(key).map(JsonElement::jsonObject).forEach { element ->
            require(element.requiredString("mapId") in mapIds) { "$key 引用了不存在的地图" }
        }
    }
}

private fun JsonObject.string(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.requiredString(key: String): String = string(key).also { require(it.isNotBlank()) { "$key 不能为空" } }
private fun JsonObject.number(key: String): Double = (get(key) as? JsonPrimitive)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() } ?: 0.0
private fun JsonObject.boolean(key: String, default: Boolean): Boolean = string(key).let {
    when { it.equals("true", true) -> true; it.equals("false", true) -> false; else -> default }
}
private fun numericString(value: Number): JsonPrimitive = JsonPrimitive(value.toString())

/** 嵌入式端约定的 PCD 地图相对路径；APP 不要求该文件在本地落盘。 */
internal fun defaultPcdPath(mapId: String): String = "map_states/$mapId/$mapId.pcd"
private fun booleanString(value: Boolean): JsonPrimitive = JsonPrimitive(value.toString())
private fun stableLongId(value: String): Long = value.hashCode().toLong() and 0xffffffffL

private fun File.safeResolve(relativePath: String): File {
    require(relativePath.isNotBlank() && !File(relativePath).isAbsolute) { "项目资源路径无效" }
    val root = canonicalFile
    val target = File(root, relativePath.replace('/', File.separatorChar)).canonicalFile
    require(target.path.startsWith(root.path + File.separator)) { "项目资源路径越界" }
    return target
}
