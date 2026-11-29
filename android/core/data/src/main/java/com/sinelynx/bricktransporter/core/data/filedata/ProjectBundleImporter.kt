package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.data.repository.LocalTaskRepository
import com.sinelynx.bricktransporter.core.data.repository.ProjectMapCacheSnapshot
import com.sinelynx.bricktransporter.core.model.local.LocalFloor
import com.sinelynx.bricktransporter.core.model.local.LocalMap
import com.sinelynx.bricktransporter.core.model.local.LocalMapPoint
import com.sinelynx.bricktransporter.core.model.local.LocalProjectFile
import com.sinelynx.bricktransporter.core.model.local.MapGridMetadata
import com.sinelynx.bricktransporter.core.model.local.ProjectCoordinate
import com.sinelynx.bricktransporter.core.model.local.ProjectMapDefinition
import com.sinelynx.bricktransporter.core.model.local.ProjectMapIndex
import com.sinelynx.bricktransporter.core.model.local.ProjectPointDefinition
import com.sinelynx.bricktransporter.core.util.log.LogUtils
import com.sinelynx.bricktransporter.core.database.dao.TaskDao
import com.sinelynx.bricktransporter.core.database.entity.TaskEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 项目目录导入成功后的统计信息。
 *
 * @property mapCount 导入地图数。
 * @property pointCount 导入点位数。
 * @property regionCount 导入区域数。
 * @property roadNetworkCount 导入路网数。
 * @property fileCount 项目目录中记录的文件数。
 * @property taskCount 导入任务数。
 */
data class ProjectImportResult(
    val mapCount: Int,
    val pointCount: Int,
    val regionCount: Int,
    val roadNetworkCount: Int,
    val fileCount: Int,
    val taskCount: Int,
)

/** 将 TileCarrierProject 本地目录转换为页面可观察的 Room 项目快照。 */
@Singleton
class ProjectBundleImporter @Inject constructor(
    private val localMapRepository: LocalMapRepository,
    private val localTaskRepository: LocalTaskRepository,
    private val taskDao: TaskDao,
) {
    private val parser = ProjectIndexParser()

    /**
     * 解析指定项目目录，并以原子事务替换该用户、该项目的本地地图缓存。
     *
     * 文件读取与数据库写入均在 IO 线程执行。只有目录校验、索引解析和 Room 事务全部成功，
     * 页面才会观察到新快照。
     *
     * @param userId GetAppUserInfo 返回的用户 UUID，必须非空。
     * @param projectId 当前项目 ID，必须非空且与索引声明一致。
     * @param rootDirectory TileCarrierProject 在本地的根目录。
     * @return 导入成功后的统计结果；解析、关联校验或数据库写入失败时返回失败结果。
     */
    suspend fun importProjectBundle(
        userId: String,
        projectId: String,
        rootDirectory: File,
    ): Result<ProjectImportResult> = importProjectBundleInternal(
        userId = userId,
        projectId = projectId,
        rootDirectory = rootDirectory,
        syncTasks = true,
    )

    /**
     * 导入地图相关项目快照，但保持 Room 中现有任务数据完全不变。
     *
     * 地图编辑只发布 `project_index.json`，任务由任务保存或项目同步流程负责，因此这里不会调用
     * [LocalTaskRepository.syncValidTasks]，也不会根据项目索引增删任务。
     */
    suspend fun importMapProjectBundle(
        userId: String,
        projectId: String,
        rootDirectory: File,
    ): Result<ProjectImportResult> = importProjectBundleInternal(
        userId = userId,
        projectId = projectId,
        rootDirectory = rootDirectory,
        syncTasks = false,
    )

    private suspend fun importProjectBundleInternal(
        userId: String,
        projectId: String,
        rootDirectory: File,
        syncTasks: Boolean,
    ): Result<ProjectImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(userId.isNotBlank()) { "用户 ID 不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            require(rootDirectory.isDirectory) { "项目根目录不存在：${rootDirectory.path}" }

            val parsedIndex = parseAndValidateProjectBundle(
                projectId = projectId,
                rootDirectory = rootDirectory,
                skipMissingMapDirectories = true,
            )
            val index = parsedIndex.index

            val localMaps = index.maps.map { definition ->
                definition.toLocalMap(userId, projectId, index.updatedAt, rootDirectory)
            }
            val floors = index.maps.distinctBy(ProjectMapDefinition::floorId).mapIndexed { order, map ->
                LocalFloor(
                    userId = userId,
                    projectId = projectId,
                    floorId = map.floorId,
                    floorName = map.floorName.ifBlank { map.floorId },
                    buildingId = "",
                    buildingName = "",
                    sortOrder = order,
                )
            }
            val points = index.points.map { it.toLocalPoint(userId, projectId) }
            val files = rootDirectory.walkTopDown()
                .filter(File::isFile)
                .map { file ->
                    LocalProjectFile(
                        userId = userId,
                        projectId = projectId,
                        relativePath = file.relativeTo(rootDirectory).invariantSeparatorsPath,
                        localPath = file.absolutePath,
                        sizeBytes = file.length(),
                    )
                }
                .toList()

            localMapRepository.replaceProjectCache(
                ProjectMapCacheSnapshot(
                    userId = userId,
                    projectId = projectId,
                    projectUpdatedAt = index.updatedAt,
                    syncedAt = System.currentTimeMillis(),
                    floors = floors,
                    maps = localMaps,
                    points = points,
                    regions = index.regions,
                    roadNetworks = index.roadNetworks,
                    files = files,
                )
            ).getOrThrow()

            val importedTaskCount = if (syncTasks) {
                val taskEntities = parsedIndex.tasks.map { taskDef ->
                    val meta = parsedIndex.androidTasksById[taskDef.taskId]
                    val now = System.currentTimeMillis()
                    TaskEntity(
                        userId = userId,
                        projectId = projectId,
                        taskId = taskDef.taskId,
                        devicesJson = Json.encodeToString(meta?.devices.orEmpty()),
                        runSpeed = taskDef.runSpeed,
                        loadingPointsJson = Json.encodeToString(taskDef.loadingPoints),
                        unloadingPointsJson = Json.encodeToString(taskDef.unloadingPoints),
                        parkingPointsJson = Json.encodeToString(taskDef.parkingPoints),
                        startTime = meta?.startTime ?: now,
                        endTime = meta?.endTime ?: 0L,
                        status = meta?.status ?: "执行中",
                        createdAt = meta?.startTime ?: now,
                    )
                }
                val mergedTaskEntities = taskEntities.map { task ->
                    val existing = taskDao.getTaskById(userId, projectId, task.taskId)
                    if (existing != null) {
                        task.copy(
                            startTime = if (existing.startTime > 0L) existing.startTime else task.startTime,
                            endTime = if (existing.endTime > 0L) existing.endTime else task.endTime,
                            status = if (existing.status.isNotBlank()) existing.status else task.status,
                            devicesJson = if (existing.devicesJson.isNotBlank() && existing.devicesJson != "[]") existing.devicesJson else task.devicesJson,
                        )
                    } else {
                        task
                    }
                }
                localTaskRepository.syncValidTasks(userId, projectId, mergedTaskEntities).getOrThrow()
                mergedTaskEntities.size
            } else {
                0
            }

            ProjectImportResult(
                mapCount = localMaps.size,
                pointCount = points.size,
                regionCount = index.regions.size,
                roadNetworkCount = index.roadNetworks.size,
                fileCount = files.size,
                taskCount = importedTaskCount,
            )
        }
    }

    /**
     * 只解析并校验项目包，不修改 Room。
     *
     * 此挂起方法在 IO 线程读取 JSON、YAML、PGM 和关联资源，供服务器发布前验证工作区。
     * 空地图项目是合法状态。任何引用、路径或栅格元数据错误都会返回失败。
     *
     * @param projectId 当前项目 ID，必须与索引声明一致。
     * @param rootDirectory `TileCarrierProject` 本地根目录。
     * @return 校验通过返回 Unit；文件或数据不完整时返回失败。
     */
    suspend fun validateProjectBundle(
        projectId: String,
        rootDirectory: File,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            require(rootDirectory.isDirectory) { "项目根目录不存在：${rootDirectory.path}" }
            parseAndValidateProjectBundle(
                projectId = projectId,
                rootDirectory = rootDirectory,
                skipMissingMapDirectories = false,
            )
            Unit
        }
    }

    /** 解析索引并校验全部引用及剩余地图资源，不产生数据库写入。 */
    private fun parseAndValidateProjectBundle(
        projectId: String,
        rootDirectory: File,
        skipMissingMapDirectories: Boolean,
    ): ParsedProjectBundleIndex {
        val parsedIndex = parser.parseBundle(File(rootDirectory, PROJECT_INDEX_FILE))
        val index = parsedIndex.index
        require(index.projectId == projectId) {
            "项目索引 ID ${index.projectId} 与当前项目 $projectId 不一致"
        }
        val mapIds = index.maps.mapTo(mutableSetOf(), ProjectMapDefinition::mapId)
        require(index.points.all { it.mapId in mapIds }) { "项目点位引用了不存在的地图" }
        require(index.regions.all { it.mapId in mapIds }) { "项目区域引用了不存在的地图" }
        require(index.roadNetworks.all { it.mapId in mapIds }) { "项目路网引用了不存在的地图" }

        val importIndex = if (skipMissingMapDirectories) {
            index.filterAndValidateAvailableMaps(rootDirectory)
        } else {
            index.maps.forEach { definition ->
                definition.toLocalMap(
                    userId = VALIDATION_USER_ID,
                    projectId = projectId,
                    updatedAt = index.updatedAt,
                    rootDirectory = rootDirectory,
                )
            }
            index
        }
        if (importIndex.maps.size != index.maps.size) {
            val skippedMapIds = index.maps.map(ProjectMapDefinition::mapId) -
                importIndex.maps.map(ProjectMapDefinition::mapId).toSet()
            LogUtils.w(
                "ProjectBundleImporter",
                "跳过缺少栅格目录的地图：${skippedMapIds.joinToString()}",
            )
        }
        return parsedIndex.copy(index = importIndex)
    }

    private companion object {
        const val PROJECT_INDEX_FILE = "project_index.json"
    }
}

/**
 * 过滤服务器快照中缺少实际栅格目录的地图，并同步剔除其关联地图数据。
 *
 * 已存在栅格目录的地图仍执行完整 YAML、PGM 与元数据校验，避免静默接受损坏资源。
 */
internal fun ProjectMapIndex.filterAndValidateAvailableMaps(rootDirectory: File): ProjectMapIndex {
    val availableMaps = maps.filter { definition ->
        rootDirectory.safeResolve(definition.rawGridPath).isDirectory
    }
    availableMaps.forEach { definition ->
        definition.toLocalMap(
            userId = VALIDATION_USER_ID,
            projectId = projectId,
            updatedAt = updatedAt,
            rootDirectory = rootDirectory,
        )
    }
    val availableMapIds = availableMaps.mapTo(mutableSetOf(), ProjectMapDefinition::mapId)
    return copy(
        maps = availableMaps,
        points = points.filter { it.mapId in availableMapIds },
        regions = regions.filter { it.mapId in availableMapIds },
        roadNetworks = roadNetworks.filter { it.mapId in availableMapIds },
    )
}

private const val VALIDATION_USER_ID = "_validation_"

/** 解析地图 YAML 和 PGM 文件，并构建带本地路径的地图缓存模型。 */
private fun ProjectMapDefinition.toLocalMap(
    userId: String,
    projectId: String,
    updatedAt: Long,
    rootDirectory: File,
): LocalMap {
    val rawGridDirectory = rootDirectory.safeResolve(rawGridPath)
    require(rawGridDirectory.isDirectory) { "地图 $mapId 缺少栅格目录 $rawGridPath" }
    val yamlFile = File(rawGridDirectory, "map.yaml")
    val pgmFile = File(rawGridDirectory, "map.pgm")
    val metadata = parseGridMetadata(yamlFile, pgmFile)
    val mapDirectory = rawGridDirectory.parentFile
    // PCD 由嵌入式端使用；APP 只校验索引路径不越界，不持久化该文件。
    rootDirectory.safeResolve(stcmPath)
    return LocalMap(
        userId = userId,
        projectId = projectId,
        mapId = mapId,
        floorId = floorId,
        mapName = mapName.ifBlank { mapId },
        updatedAt = updatedAt,
        mapOrder = order,
        stcmLocalPath = null,
        rawGridLocalPath = rawGridDirectory.absolutePath,
        previewRawLocalPath = File(mapDirectory, "preview_raw.jpg").takeIf(File::isFile)?.absolutePath,
        previewOverlayLocalPath = File(mapDirectory, "preview_overlay.jpg").takeIf(File::isFile)?.absolutePath,
        gridWidth = metadata.width,
        gridHeight = metadata.height,
        resolution = metadata.resolution,
        originX = metadata.originX,
        originY = metadata.originY,
        alignmentYawDeg = alignmentYawDeg,
    )
}

/** 将索引点位转换为始终保存世界坐标的本地模型。 */
private fun ProjectPointDefinition.toLocalPoint(userId: String, projectId: String) = LocalMapPoint(
    userId, projectId, pointId, mapId, name, type, x, y, headingRad,
    elevatorDeviceCode, enabled, elevatorPointId,
)

/**
 * 解析 ROS YAML 的 resolution/origin 和 PGM 头部尺寸。
 *
 * @param yamlFile 地图 YAML 文件。
 * @param pgmFile YAML 引用的 PGM 文件。
 */
internal fun parseGridMetadata(yamlFile: File, pgmFile: File): MapGridMetadata {
    require(yamlFile.isFile) { "缺少地图 map.yaml" }
    require(pgmFile.isFile) { "缺少地图 map.pgm" }
    val yaml = yamlFile.readLines(Charsets.UTF_8)
    val resolution = yaml.valueAfter("resolution:").toDouble()
    val origin = yaml.valueAfter("origin:").removeSurrounding("[", "]")
        .split(',').map(String::trim).map(String::toDouble)
    require(origin.size >= 2) { "map.yaml origin 格式无效" }
    val (width, height) = readPgmSize(pgmFile)
    require(resolution > 0.0) { "地图分辨率必须大于 0" }
    return MapGridMetadata(width, height, resolution, origin[0], origin[1])
}

/** 读取 P2/P5 PGM 头部并跳过注释，返回宽高像素。 */
private fun readPgmSize(file: File): Pair<Int, Int> {
    val tokens = mutableListOf<String>()
    file.bufferedReader(Charsets.US_ASCII).useLines { lines ->
        lines.takeWhile { tokens.size < 4 }.forEach { line ->
            tokens += line.substringBefore('#').trim().split(Regex("\\s+")).filter(String::isNotBlank)
        }
    }
    require(tokens.firstOrNull() in setOf("P2", "P5") && tokens.size >= 3) { "PGM 头部无效" }
    return tokens[1].toInt() to tokens[2].toInt()
}

/** 防止索引相对路径通过 .. 或绝对路径逃逸项目根目录。 */
private fun File.safeResolve(relativePath: String): File {
    require(relativePath.isNotBlank() && !File(relativePath).isAbsolute) { "项目资源路径无效：$relativePath" }
    val root = canonicalFile
    val target = File(root, relativePath.replace('/', File.separatorChar)).canonicalFile
    require(target.path.startsWith(root.path + File.separator)) { "项目资源路径越界：$relativePath" }
    return target
}

private fun List<String>.valueAfter(prefix: String): String =
    firstOrNull { it.trimStart().startsWith(prefix) }?.substringAfter(prefix)?.trim()
        ?: error("map.yaml 缺少 $prefix")
