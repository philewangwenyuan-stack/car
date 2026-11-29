package com.sinelynx.bricktransporter.core.data.filedata

import android.content.Context
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.database.dao.UserDataSyncDao
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 协调项目文件下载、本地版本发布和 Room 地图快照导入。
 *
 * 同一时刻仅执行一次同步。失败时保留上一次成功发布的文件目录和数据库快照。
 */
interface UserDataSyncCoordinator {
    val state: StateFlow<UserDataSyncState>

    /**
     * 下载并导入当前用户的项目文件快照。
     *
     * 目录查询、分页查询、文件下载、文件移动和数据库导入均在 IO 线程执行。
     *
     * @param userId GetAppUserInfo 返回的用户 UUID，必须非空。
     * @param token 当前登录 Token，仅用于项目文件元数据接口，必须非空。
     * @param projectId 当前项目 ID，必须是可安全用于本地目录名的非空标识。
     * @return 成功时返回下载与导入统计；任何远程、本地文件、解析或数据库错误均返回失败结果。
     */
    suspend fun sync(
        userId: String,
        token: String,
        projectId: String,
        mode: ProjectFileSyncMode = ProjectFileSyncMode.FULL,
    ): Result<ProjectFileSyncResult>

    /**
     * 清除当前用户、当前项目的 Room 快照、正式项目包和编辑工作区。
     *
     * 与 [sync] 共用互斥锁，避免同步下载和测试清理并发修改同一项目。
     */
    suspend fun clearLocalProject(
        userId: String,
        projectId: String,
    ): Result<ProjectLocalCleanupResult>
}

/** Android 本机项目地图缓存的同步方式。 */
enum class ProjectFileSyncMode {
    /** 重新下载云端项目包并替换本机缓存。 */
    FULL,

    /** 保留本机已有地图，仅补齐云端新增地图。 */
    INCREMENTAL,
}

/** 项目文件同步过程的可观察状态。 */
sealed interface UserDataSyncState {
    data object Idle : UserDataSyncState

    /**
     * @property userId 正在同步的用户 ID。
     * @property projectId 正在同步的项目 ID。
     */
    data class Syncing(
        val userId: String,
        val projectId: String,
    ) : UserDataSyncState

    /**
     * @property result 最近一次成功同步统计。
     * @property completedAt 完成时间，Unix 毫秒。
     */
    data class Succeeded(
        val result: ProjectFileSyncResult,
        val completedAt: Long,
    ) : UserDataSyncState

    /**
     * @property userId 同步失败的用户 ID。
     * @property projectId 同步失败的项目 ID。
     * @property message 可展示或记录的失败原因。
     */
    data class Failed(
        val userId: String,
        val projectId: String,
        val message: String,
    ) : UserDataSyncState
}

/**
 * 项目文件同步完成统计。
 *
 * @property userId 用户 ID。
 * @property projectId 项目 ID。
 * @property fileCount 已下载并纳入快照的文件数。
 * @property totalBytes 下载总字节数。
 * @property mapCount 导入的地图数。
 * @property pointCount 导入的点位数。
 * @property bundleDirectory 当前生效的版本目录绝对路径。
 */
data class ProjectFileSyncResult(
    val userId: String,
    val projectId: String,
    val fileCount: Int,
    val totalBytes: Long,
    val mapCount: Int,
    val pointCount: Int,
    val bundleDirectory: String,
    val requestedMode: ProjectFileSyncMode = ProjectFileSyncMode.FULL,
    val effectiveMode: ProjectFileSyncMode = ProjectFileSyncMode.FULL,
    val addedMapCount: Int = 0,
)

/** 当前项目本地缓存清理结果；失败项非空表示存在未清理的数据。 */
data class ProjectLocalCleanupResult(
    val roomCleared: Boolean,
    val filesCleared: Boolean,
    val failures: List<ProjectLocalCleanupFailure>,
)

/** Room 或受控项目目录清理失败信息。 */
data class ProjectLocalCleanupFailure(
    val target: String,
    val message: String,
)

/** 默认项目文件同步实现。 */
@Singleton
class UserDataSyncCoordinatorImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val fileDataExchange: FileDataExchange,
    private val projectBundleImporter: ProjectBundleImporter,
    private val localMapRepository: LocalMapRepository,
    private val userDataSyncDao: UserDataSyncDao,
    private val mutationLock: ProjectIndexMutationLock,
) : UserDataSyncCoordinator {
    // syncMutex 只串行化本协调器的同步调用，保证单份同步状态不会被多个请求交错更新；
    // 它不能阻止任务模块写索引，因此 sync 内还需获取跨模块共享的 mutationLock。
    // 当前获取顺序是先 syncMutex、再项目锁；已持项目锁的调用不能再嵌套调用 sync。
    private val syncMutex = Mutex()
    private val mutableState = MutableStateFlow<UserDataSyncState>(UserDataSyncState.Idle)
    override val state: StateFlow<UserDataSyncState> = mutableState.asStateFlow()

    override suspend fun sync(
        userId: String,
        token: String,
        projectId: String,
        mode: ProjectFileSyncMode,
    ): Result<ProjectFileSyncResult> = syncMutex.withLock {
        val normalizedProjectId = projectId.trim()
        mutableState.value = UserDataSyncState.Syncing(userId, normalizedProjectId)
        try {
            val result = runCatching {
                // 同步虽然不上传索引，但会用读取到的项目包替换本地缓存和任务记录。
                // 若先下载旧索引、等删除完成后再导入，已删除任务就会被恢复；
                // 所以必须从查询远端文件树之前持锁，一直覆盖下载、正式目录提交和 Room 导入。
                // 锁只排除本进程内使用同一实例的操作，不保证其他客户端不会同时修改云端。
                mutationLock.withProjectLock(normalizedProjectId) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            require(userId.isNotBlank()) { "用户 ID 不能为空" }
                            require(token.isNotBlank()) { "登录凭证不能为空" }
                            require(PROJECT_ID_PATTERN.matches(normalizedProjectId)) { "项目 ID 包含非法字符" }

                            val tree = fileDataExchange.getProjectFileTree(token, normalizedProjectId).getOrThrow()
                            val projectRoot = tree.findNode(TILE_CARRIER_PROJECT_NAME)
                                ?: error("文件树缺少 $TILE_CARRIER_PROJECT_NAME 根目录")
                            val bundleFiles = projectRoot.collectBundleFiles()
                                .filter { shouldDownloadProjectFile(it.relativePath) }
                            check(bundleFiles.isNotEmpty()) { "$TILE_CARRIER_PROJECT_NAME 目录中没有文件" }
                            check(bundleFiles.any { it.relativePath == PROJECT_INDEX_FILE }) {
                                "$TILE_CARRIER_PROJECT_NAME 目录缺少 $PROJECT_INDEX_FILE"
                            }

                            val remoteFiles = fileDataExchange.getAllProjectFiles(token, normalizedProjectId)
                                .getOrThrow()
                                .associateBy { it.id }
                            val resolvedFiles = bundleFiles.map { bundleFile ->
                                val remoteFile = remoteFiles[bundleFile.fileId]
                                    ?: error("文件列表缺少 ${bundleFile.relativePath} 对应的文件对象")
                                val downloadUrl = remoteFile.downloadUrl?.trim().orEmpty()
                                check(downloadUrl.isNotEmpty()) { "文件 ${bundleFile.relativePath} 缺少下载地址" }
                                bundleFile.copy(downloadUrl = downloadUrl)
                            }

                            val projectDirectory = File(
                                context.filesDir,
                                "$BUNDLE_ROOT/$userId/$normalizedProjectId",
                            )
                            check(projectDirectory.isDirectory || projectDirectory.mkdirs()) {
                                "无法创建项目文件目录：${projectDirectory.path}"
                            }
                            val versionSuffix = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
                            // 下载和合并先落到独立暂存目录，不直接覆盖 Room 正在引用的正式包。
                            // 后续目录提交与数据库导入仍是顺序执行，不应视为跨文件系统和 Room 的事务。
                            val stagingDirectory = File(projectDirectory, ".$STAGING_PREFIX$versionSuffix")
                            val versionDirectory = File(projectDirectory, "$VERSION_PREFIX$versionSuffix")
                            try {
                                check(stagingDirectory.mkdirs()) { "无法创建项目暂存目录" }
                                val localBundleRoot = if (mode == ProjectFileSyncMode.INCREMENTAL) {
                                    findLocalBundleRoot(userId, normalizedProjectId)
                                } else {
                                    null
                                }
                                val effectiveMode = resolveEffectiveSyncMode(mode, localBundleRoot != null)
                                var totalBytes = 0L
                                var baselineMapCount = 0
                                // 增量模式以本地包为基线，只补远端新增地图及其资源，保留本地任务索引；
                                // 全量模式才按远端文件集合重新下载。共享锁不改变两种模式的数据合并规则。
                                // 因此增量模式也要在锁内读取本地基线，避免复制到删除前的任务快照。
                                if (effectiveMode == ProjectFileSyncMode.INCREMENTAL) {
                                    check(localBundleRoot!!.copyRecursively(stagingDirectory, overwrite = true)) {
                                        "无法复制本机项目缓存"
                                    }
                                    val remoteIndex = File(stagingDirectory, ".$PROJECT_INDEX_FILE.remote")
                                    val remoteIndexFile = resolvedFiles.first { it.relativePath == PROJECT_INDEX_FILE }
                                    totalBytes += fileDataExchange.downloadFile(
                                        downloadUrl = remoteIndexFile.downloadUrl,
                                        targetFile = remoteIndex,
                                    ).getOrThrow()
                                    try {
                                        val localIndex = stagingDirectory.safeResolve(PROJECT_INDEX_FILE)
                                        val merge = mergeMissingProjectMaps(
                                            localProjectIndex = localIndex.readText(),
                                            remoteProjectIndex = remoteIndex.readText(),
                                        )
                                        baselineMapCount = merge.localMapCount
                                        resolvedFiles.asSequence()
                                            .filter { file ->
                                                shouldDownloadIncrementalProjectFile(
                                                    relativePath = file.relativePath,
                                                    missingMapIds = merge.missingMapIds,
                                                )
                                            }
                                            .forEach { bundleFile ->
                                                totalBytes += fileDataExchange.downloadFile(
                                                    downloadUrl = bundleFile.downloadUrl,
                                                    targetFile = stagingDirectory.safeResolve(bundleFile.relativePath),
                                                ).getOrThrow()
                                                restoreMapImageReference(bundleFile.relativePath, stagingDirectory.safeResolve(bundleFile.relativePath))
                                            }
                                        localIndex.writeText(merge.mergedProjectIndex)
                                    } finally {
                                        remoteIndex.delete()
                                    }
                                } else {
                                    resolvedFiles.forEach { bundleFile ->
                                        totalBytes += fileDataExchange.downloadFile(
                                            downloadUrl = bundleFile.downloadUrl,
                                            targetFile = stagingDirectory.safeResolve(bundleFile.relativePath),
                                        ).getOrThrow()
                                        restoreMapImageReference(bundleFile.relativePath, stagingDirectory.safeResolve(bundleFile.relativePath))
                                    }
                                }
                                // 先把下载结果放到正式目录，再让导入器更新文件引用和有效任务。
                                // 在导入完成前不能释放项目锁，否则后续操作可能读到旧的本地引用。
                                moveDirectory(stagingDirectory, versionDirectory)
                                val importResult = projectBundleImporter.importProjectBundle(
                                    userId = userId,
                                    projectId = normalizedProjectId,
                                    rootDirectory = versionDirectory,
                                ).getOrThrow()
                                cleanupOldVersions(projectDirectory, versionDirectory)
                                ProjectFileSyncResult(
                                    userId = userId,
                                    projectId = normalizedProjectId,
                                    fileCount = resolvedFiles.size,
                                    totalBytes = totalBytes,
                                    mapCount = importResult.mapCount,
                                    pointCount = importResult.pointCount,
                                    bundleDirectory = versionDirectory.absolutePath,
                                    requestedMode = mode,
                                    effectiveMode = effectiveMode,
                                    addedMapCount = if (effectiveMode == ProjectFileSyncMode.INCREMENTAL) {
                                        (importResult.mapCount - baselineMapCount).coerceAtLeast(0)
                                    } else {
                                        importResult.mapCount
                                    },
                                )
                            } catch (throwable: Throwable) {
                                stagingDirectory.deleteRecursively()
                                // 已发布目录可能已经被一次成功提交的 Room 快照引用，失败或取消时不冒险删除。
                                // 未被引用的孤立版本会在下一次成功同步后由 cleanupOldVersions 清理。
                                throw throwable
                            }
                        }.rethrowCancellation()
                    }
                }
            // 内层 Result 表示同步业务结果；外层还覆盖等待/获取项目锁时的异常。
            // 两层都透传协程取消，不能把生命周期取消转换成普通“同步失败”。
            }.rethrowCancellation().getOrElse { Result.failure(it) }
            result.onSuccess { syncResult ->
                mutableState.value = UserDataSyncState.Succeeded(
                    result = syncResult,
                    completedAt = System.currentTimeMillis(),
                )
            }.onFailure { throwable ->
                mutableState.value = UserDataSyncState.Failed(
                    userId = userId,
                    projectId = normalizedProjectId,
                    message = throwable.message?.takeIf(String::isNotBlank) ?: "项目文件同步失败",
                )
            }
            result
        } catch (cancellation: CancellationException) {
            mutableState.value = UserDataSyncState.Idle
            throw cancellation
        }
    }

    /** 返回 Room 当前引用的正式项目包根目录；缓存不完整时由调用方退化为全量同步。 */
    private suspend fun findLocalBundleRoot(userId: String, projectId: String): File? {
        val index = localMapRepository.getProjectFiles(userId, projectId)
            .firstOrNull { it.relativePath.replace('\\', '/') == PROJECT_INDEX_FILE }
            ?: return null
        val indexFile = File(index.localPath).canonicalFile.takeIf(File::isFile) ?: return null
        return indexFile.parentFile?.canonicalFile?.takeIf(File::isDirectory)
    }

    override suspend fun clearLocalProject(
        userId: String,
        projectId: String,
    ): Result<ProjectLocalCleanupResult> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val normalizedUserId = userId.trim()
                val normalizedProjectId = projectId.trim()
                val directories = resolveLocalProjectCacheDirectories(
                    filesDir = context.filesDir,
                    cacheDir = context.cacheDir,
                    userId = normalizedUserId,
                    projectId = normalizedProjectId,
                )
                val failures = mutableListOf<ProjectLocalCleanupFailure>()

                val roomCleared = runCatching {
                    userDataSyncDao.clearProject(normalizedUserId, normalizedProjectId)
                }.fold(
                    onSuccess = { true },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        failures += ProjectLocalCleanupFailure(
                            target = "Room",
                            message = error.message ?: "当前项目 Room 数据清理失败",
                        )
                        false
                    },
                )

                directories.forEach { directory ->
                    runCatching {
                        check(!directory.exists() || directory.deleteRecursively()) {
                            "目录删除失败：${directory.path}"
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        failures += ProjectLocalCleanupFailure(
                            target = directory.path,
                            message = error.message ?: "本地项目目录清理失败",
                        )
                    }
                }

                ProjectLocalCleanupResult(
                    roomCleared = roomCleared,
                    filesCleared = failures.none { it.target != "Room" },
                    failures = failures,
                )
            }.rethrowCancellation()
        }
    }

    /**
     * 收集根目录下全部文件叶子节点，并生成不包含根目录名称的相对路径。
     *
     * @return 文件 ID、相对路径及待填充下载 URL 的列表。
     */
    private fun ProjectFileTreeNode.collectBundleFiles(): List<BundleFile> {
        val files = mutableListOf<BundleFile>()

        /** 按目录层级递归构建文件相对路径。 */
        fun visit(node: ProjectFileTreeNode, parentSegments: List<String>) {
            val safeName = node.name.requireSafePathSegment()
            if (node.isFileNode) {
                check(node.id.isNotBlank()) { "文件 ${node.name} 缺少 ID" }
                val path = localTaskIndexPath((parentSegments + safeName).joinToString("/")) ?: return
                files += BundleFile(
                    fileId = node.id,
                    relativePath = localMapAssetPath(path),
                )
                return
            }
            node.children.orEmpty().forEach { child -> visit(child, parentSegments + safeName) }
        }

        children.orEmpty().forEach { child -> visit(child, emptyList()) }
        check(files.map(BundleFile::fileId).distinct().size == files.size) { "目录树包含重复文件 ID" }
        check(files.map(BundleFile::relativePath).distinct().size == files.size) { "目录树包含重复文件路径" }
        return files
    }

    /**
     * 在整棵目录树中按名称查找节点。
     *
     * @param nodeName 目标节点名称，按大小写敏感方式匹配。
     * @return 首个匹配节点，不存在时返回 null。
     */
    private fun List<ProjectFileTreeNode>.findNode(nodeName: String): ProjectFileTreeNode? {
        for (node in this) {
            if (node.name == nodeName) return node
            node.children.orEmpty().findNode(nodeName)?.let { return it }
        }
        return null
    }

    /**
     * 在指定根目录内安全解析相对路径，阻止绝对路径及 `..` 目录逃逸。
     *
     * @param relativePath 使用 `/` 分隔的项目内相对路径。
     * @return 位于当前根目录内的规范化文件。
     */
    private fun File.safeResolve(relativePath: String): File {
        require(relativePath.isNotBlank() && !File(relativePath).isAbsolute) { "文件相对路径无效" }
        val root = canonicalFile
        val target = File(root, relativePath.replace('/', java.io.File.separatorChar)).canonicalFile
        require(target.path.startsWith(root.path + File.separator)) { "文件路径越过项目目录：$relativePath" }
        return target
    }

    /** 校验服务端文件名可以安全作为单个本地路径片段。 */
    private fun String.requireSafePathSegment(): String {
        val normalized = trim()
        require(
            normalized.isNotEmpty() &&
                normalized != "." &&
                normalized != ".." &&
                '/' !in normalized &&
                '\\' !in normalized &&
                normalized.none(Char::isISOControl)
        ) { "目录树包含非法名称：$this" }
        return normalized
    }

    /**
     * 将完整暂存目录发布为不可变版本目录，文件系统不支持原子移动时退化为普通移动。
     *
     * @param source 已完整下载的暂存目录。
     * @param target 尚不存在的版本目录。
     */
    private fun moveDirectory(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath())
        }
    }

    /**
     * 在新版本已经完成 Room 导入后删除同项目的旧版本和遗留暂存目录。
     *
     * @param projectDirectory 当前用户、当前项目的受控文件根目录。
     * @param activeDirectory Room 当前引用的生效版本目录。
     */
    private fun cleanupOldVersions(projectDirectory: File, activeDirectory: File) {
        projectDirectory.listFiles().orEmpty()
            .filter { child ->
                child.isDirectory &&
                    child != activeDirectory &&
                    (child.name.startsWith(VERSION_PREFIX) || child.name.startsWith(".$STAGING_PREFIX"))
            }
            .forEach(File::deleteRecursively)
    }

    private data class BundleFile(
        val fileId: String,
        val relativePath: String,
        val downloadUrl: String = "",
    )

    private companion object {
        const val TILE_CARRIER_PROJECT_NAME = "TileCarrierProject"
        const val PROJECT_INDEX_FILE = "project_index.json"
        const val BUNDLE_ROOT = "project-bundles"
        const val STAGING_PREFIX = "staging-"
        const val VERSION_PREFIX = "bundle-"
        val PROJECT_ID_PATTERN = Regex("[A-Za-z0-9._-]+")
    }
}

internal data class IncrementalProjectIndexMerge(
    val mergedProjectIndex: String,
    val missingMapIds: Set<String>,
    val localMapCount: Int,
)

/** 以本机索引为基线，仅合并远端新增地图及其关联数据。 */
internal fun mergeMissingProjectMaps(
    localProjectIndex: String,
    remoteProjectIndex: String,
): IncrementalProjectIndexMerge {
    val local = Json.parseToJsonElement(localProjectIndex).jsonObject
    val remote = Json.parseToJsonElement(remoteProjectIndex).jsonObject
    require(local["projectId"]?.jsonPrimitive?.contentOrNull == remote["projectId"]?.jsonPrimitive?.contentOrNull) {
        "本机项目索引与云端项目不一致"
    }
    val localMapIds = local.array("maps").mapNotNull(JsonElement::mapId).toSet()
    val missingMapIds = remote.array("maps").mapNotNull(JsonElement::mapId).toSet() - localMapIds
    if (missingMapIds.isEmpty()) {
        return IncrementalProjectIndexMerge(localProjectIndex, emptySet(), localMapIds.size)
    }
    val merged = buildJsonObject {
        local.forEach { (key, value) -> put(key, value) }
        listOf("maps", "points", "regions", "roadNetworks").forEach { key ->
            put(
                key,
                JsonArray(local.array(key) + remote.array(key).filter { it.mapId() in missingMapIds }),
            )
        }
        remote["updatedAt"]?.let { put("updatedAt", it) }
    }
    return IncrementalProjectIndexMerge(merged.toString(), missingMapIds, localMapIds.size)
}

private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: JsonArray(emptyList())

private fun JsonElement.mapId(): String? = (this as? JsonObject)
    ?.get("mapId")
    ?.let { it as? JsonPrimitive }
    ?.contentOrNull
    ?.trim()
    ?.takeIf(String::isNotEmpty)

internal fun shouldDownloadIncrementalProjectFile(
    relativePath: String,
    missingMapIds: Set<String>,
): Boolean = missingMapIds.any { mapId -> relativePath.startsWith("map_states/$mapId/") }

internal fun resolveEffectiveSyncMode(
    requestedMode: ProjectFileSyncMode,
    hasLocalBundle: Boolean,
): ProjectFileSyncMode = if (requestedMode == ProjectFileSyncMode.INCREMENTAL && !hasLocalBundle) {
    ProjectFileSyncMode.FULL
} else {
    requestedMode
}

/**
 * 解析当前项目允许删除的正式目录和工作区目录，并阻止用户或项目标识逃逸受控根目录。
 */
internal fun resolveLocalProjectCacheDirectories(
    filesDir: File,
    cacheDir: File,
    userId: String,
    projectId: String,
): List<File> {
    require(userId.isSafeLocalPathSegment()) { "用户 ID 包含非法字符" }
    require(projectId.isSafeLocalPathSegment()) { "项目 ID 包含非法字符" }
    return listOf(
        filesDir to BUNDLE_ROOT_PATH,
        cacheDir to WORKSPACE_ROOT_PATH,
    ).map { (base, relativeRoot) ->
        val root = File(base, relativeRoot).canonicalFile
        val target = File(root, "$userId/$projectId").canonicalFile
        require(target.path.startsWith(root.path + File.separator)) { "本地项目目录路径越界" }
        target
    }
}

private fun String.isSafeLocalPathSegment(): Boolean =
    this != "." && this != ".." && LOCAL_PATH_SEGMENT.matches(this)

/** 保证协程取消不会被包装为普通 Result.failure。 */
private fun <T> Result<T>.rethrowCancellation(): Result<T> = onFailure { throwable ->
    if (throwable is CancellationException) throw throwable
}

private const val BUNDLE_ROOT_PATH = "project-bundles"
private const val WORKSPACE_ROOT_PATH = "create-map-workspaces"
private val LOCAL_PATH_SEGMENT = Regex("[A-Za-z0-9._-]+")
