package com.sinelynx.bricktransporter.core.data.filedata

import android.content.Context
import com.sinelynx.bricktransporter.core.data.repository.LocalMapRepository
import com.sinelynx.bricktransporter.core.model.local.AndroidTaskIndexDefinition
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode
import com.sinelynx.bricktransporter.core.model.response.project.ProjectRemoteFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * 管理建图向导进程内编辑工作区，并将最终版本提升为正式本地项目包。
 *
 * 工作区与 Room 正式缓存隔离。只有 Step 4 完成服务器发布后才会调用 [promote]，因此新建地图
 * 在向导中途不会出现在地图列表中。本类不提供跨进程草稿恢复。
 */
@Singleton
class ProjectBundleWorkspaceRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val fileDataExchange: FileDataExchange,
    private val localMapRepository: LocalMapRepository,
    private val projectIndexPublisher: ProjectIndexPublisher,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 查询发布所需目录 ID；供不经过远端工作区准备的本地编辑流程使用。 */
    suspend fun getPublishFolderIds(
        token: String,
        projectId: String,
    ): Result<ProjectPublishFolderIds> = withContext(Dispatchers.IO) {
        runCatching {
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            val tree = fileDataExchange.getProjectFileTree(token, projectId).getOrThrow()
            val root = tree.findNode(TILE_CARRIER_PROJECT_NAME)
                ?: error("文件树缺少 $TILE_CARRIER_PROJECT_NAME 根目录")
            require(root.id.isNotBlank()) { "$TILE_CARRIER_PROJECT_NAME 目录 ID 为空" }
            ProjectPublishFolderIds(
                projectFolderId = root.id,
                androidFolderId = root.children.orEmpty().taskIndexFolderId(root.id),
            )
        }.rethrowCancellation()
    }

    /**
     * 从文件服务器下载完整项目包到新的编辑工作区，不写入 Room。
     *
     * @param userId 当前用户 ID，仅用于本地目录隔离。
     * @param token APP 当前登录 Token。
     * @param projectId 当前项目 ID。
     * @param mapId 本次新建地图的稳定 ID。
     * @return 成功时返回完整 `TileCarrierProject` 工作区根目录；任一文件失败时删除半成品并返回失败。
     */
    suspend fun prepareCreateWorkspace(
        userId: String,
        token: String,
        projectId: String,
        mapId: String,
    ): Result<PreparedProjectWorkspace> = withContext(Dispatchers.IO) {
        runCatching {
            validateKeys(userId, projectId, mapId)
            require(token.isNotBlank()) { "登录凭证不能为空" }
            val workspace = newWorkspaceDirectory(userId, projectId, mapId)
            try {
                val remote = loadRemoteBundle(token, projectId)
                remote.leaves.forEach { leaf -> downloadLeaf(remote, leaf, workspace) }
                val indexFile = File(workspace, PROJECT_INDEX_FILE)
                if (!indexFile.exists()) {
                    writeEmptyProjectIndex(indexFile, projectId)
                }
                remote.toPreparedWorkspace(workspace)
            } catch (throwable: Throwable) {
                workspace.deleteRecursively()
                throw throwable
            }
        }.rethrowCancellation()
    }

    /**
     * 为新建地图准备独立的编辑工作区，不在此阶段修改 Room 或正式本地项目包。
     *
     * 服务器存在 `project_index.json` 时，索引描述的是一个有效项目：优先复用正式本地项目包，
     * 强制刷新服务器索引和当前 [mapId]，并下载本地缺失的其他资源，以维持原有增量同步行为。
     *
     * 服务器不存在 `project_index.json` 时，将其解释为“服务器上的权威项目为空”，不能继承其他设备
     * 遗留在本机的旧索引、地图或任务。此时会清空刚复制到临时工作区的本地基线，只保留服务器中
     * 当前 [mapId] 的上传文件，并创建空索引供后续建图 Step 4 合并当前地图。服务器中的其他
     * `map_states` 和 `Android/task_index.json` 均视为无索引约束的孤立文件，不参与本次建图。
     *
     * 无索引分支要求当前地图至少已上传 `raw_grid/map.yaml` 和 `raw_grid/map.pgm`；任一文件缺失时
     * 准备失败，外层异常处理会删除整个临时工作区。正式缓存及 Room 仍保持不变。
     */
    suspend fun prepareCreateMapWorkspace(
        userId: String,
        token: String,
        projectId: String,
        mapId: String,
    ): Result<PreparedProjectWorkspace> = withContext(Dispatchers.IO) {
        runCatching {
            validateKeys(userId, projectId, mapId)
            require(token.isNotBlank()) { "登录凭证不能为空" }
            val (workspace, hasBaseline) = createWorkspaceWithOptionalFormalBaseline(userId, projectId, mapId)
            try {
                val remote = loadRemoteBundle(token, projectId)
                val plan = planCreateMapWorkspace(remote.leaves.map(WorkspaceLeaf::relativePath), mapId)
                if (plan is CreateMapWorkspacePlan.RefreshIndexedBundle) {
                    // 远端索引存在时维持既有增量策略：本地正式包充当基线，但远端索引和当前地图
                    // 必须覆盖本地版本；其他文件仅在本地缺失时补齐。
                    remote.leaves.forEach { leaf ->
                        val target = workspace.resolveWithinRoot(leaf.relativePath)
                        val mustRefresh = shouldRefreshCreateMapFile(leaf.relativePath, mapId)
                        if (!hasBaseline || mustRefresh || !target.isFile) {
                            downloadLeaf(remote, leaf, workspace)
                        }
                    }
                } else if (plan is CreateMapWorkspacePlan.InitializeEmptyProject) {
                    // 远端无索引代表权威空项目。这里只清理新建的临时工作区，不会删除正式缓存，
                    // 因而用户在 Step 4 前取消建图也不会造成 Room 或首页地图数据丢失。
                    workspace.clearCreateMapWorkspaceContents()
                    val pathsToDownload = plan.relativePaths.toSet()
                    // 计划中只包含当前 mapId 的文件，因此其他孤立地图和旧任务索引不会落入工作区。
                    remote.leaves
                        .filter { it.relativePath in pathsToDownload }
                        .forEach { leaf -> downloadLeaf(remote, leaf, workspace) }
                    writeEmptyProjectIndex(File(workspace, PROJECT_INDEX_FILE), projectId)
                }

                remote.toPreparedWorkspace(workspace)
            } catch (throwable: Throwable) {
                workspace.deleteRecursively()
                throw throwable
            }
        }.rethrowCancellation()
    }

    /**
     * 以正式本地项目包为基线，只刷新任务保存所需的两个索引。
     *
     * 没有正式缓存时退化为一次排除嵌入式地图文件的全量下载，但 `project_index.json` 始终必须来自服务器。
     */
    suspend fun prepareTaskWorkspace(
        userId: String,
        token: String,
        projectId: String,
        workspaceKey: String,
    ): Result<PreparedProjectWorkspace> = withContext(Dispatchers.IO) {
        runCatching {
            validateKeys(userId, projectId, workspaceKey)
            require(token.isNotBlank()) { "登录凭证不能为空" }
            val (workspace, hasBaseline) =
                createWorkspaceWithOptionalFormalBaseline(userId, projectId, workspaceKey)
            try {
                val remote = loadRemoteBundle(token, projectId)
                val projectIndexLeaf = remote.leaves.firstOrNull {
                    it.relativePath.equals(PROJECT_INDEX_FILE, ignoreCase = true)
                } ?: error("文件服务器缺少 $PROJECT_INDEX_FILE")
                val androidFolderId = projectIndexPublisher.resolveAndroidFolderId(
                    token, projectId, remote.projectFolderId, remote.androidFolderId,
                )
                if (hasBaseline) {
                    downloadLeaf(remote, projectIndexLeaf, workspace)
                } else {
                    remote.leaves.filterNot { it.relativePath == ANDROID_TASK_INDEX_PATH }
                        .forEach { leaf -> downloadLeaf(remote, leaf, workspace) }
                }
                refreshAndroidTaskIndex(token, projectId, androidFolderId, workspace)
                validateTaskWorkspaceIndexes(workspace, projectId)
                PreparedProjectWorkspace(workspace, remote.projectFolderId, androidFolderId)
            } catch (throwable: Throwable) {
                workspace.deleteRecursively()
                throw throwable
            }
        }.rethrowCancellation()
    }

    /** 按解析出的目录 ID 读取最新任务索引，目录树可能暂时缺少文件节点。 */
    private suspend fun refreshAndroidTaskIndex(
        token: String,
        projectId: String,
        androidFolderId: String,
        workspace: File,
    ) {
        val files = fileDataExchange.getFolderFiles(
            token, projectId, androidFolderId, "task_index.json",
        ).getOrThrow().filter { file ->
            val folderId = file.regionId?.takeIf(String::isNotBlank)
                ?: file.parentId?.takeIf(String::isNotBlank)
            val name = file.fileFullName ?: file.fileName
            (folderId == null || folderId == androidFolderId) &&
                name.equals("task_index.json", ignoreCase = true)
        }
        check(files.size <= 1) { "Android 目录中存在多个任务索引" }
        val target = workspace.resolveWithinRoot(ANDROID_TASK_INDEX_PATH)
        val file = files.singleOrNull()
        if (file == null) {
            check(!target.exists() || target.delete()) { "无法清理工作区中的旧任务索引" }
            return
        }
        val url = file.downloadUrl?.trim().orEmpty()
        check(url.isNotEmpty()) { "Android 任务索引缺少下载地址" }
        fileDataExchange.downloadFile(url, target).getOrThrow()
    }

    /**
     * 以建图 Session 的编辑工作区为基线，为地图编辑最终发布准备独立工作区。
     *
     * 此流程只刷新服务器最新的 `project_index.json`，不会查询项目全部文件对象，也不会重新下载
     * PGM、YAML、其他地图资源或 Android 任务索引。地图集合的并发变化由上层在合并前校验。
     */
    suspend fun prepareMapEditPublishWorkspace(
        userId: String,
        token: String,
        projectId: String,
        mapId: String,
        sourceWorkspace: File,
    ): Result<PreparedProjectWorkspace> = withContext(Dispatchers.IO) {
        runCatching {
            validateKeys(userId, projectId, mapId)
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(sourceWorkspace.isDirectory) { "地图编辑工作区不存在" }
            require(File(sourceWorkspace, PROJECT_INDEX_FILE).isFile) {
                "地图编辑工作区缺少 $PROJECT_INDEX_FILE"
            }
            val workspace = newWorkspaceDirectory(userId, projectId, mapId)
            try {
                check(sourceWorkspace.copyRecursively(workspace, overwrite = true)) {
                    "无法复制地图编辑工作区"
                }
                workspace.removeEmbeddedMapFiles()

                val tree = fileDataExchange.getProjectFileTree(token, projectId).getOrThrow()
                val root = tree.findNode(TILE_CARRIER_PROJECT_NAME)
                    ?: error("文件树缺少 $TILE_CARRIER_PROJECT_NAME 根目录")
                require(root.id.isNotBlank()) { "$TILE_CARRIER_PROJECT_NAME 目录 ID 为空" }
                val indexLeafIds = root.collectLeaves()
                    .filter { it.relativePath.equals(PROJECT_INDEX_FILE, ignoreCase = true) }
                    .map(WorkspaceLeaf::fileId)
                    .toSet()
                check(indexLeafIds.size == 1) { "文件树中的 $PROJECT_INDEX_FILE 数量异常" }

                val indexObjects = fileDataExchange.getFolderFiles(
                    token = token,
                    projectId = projectId,
                    regionId = root.id,
                    fileFullName = PROJECT_INDEX_FILE,
                ).getOrThrow()
                val remoteIndex = selectRemoteProjectIndex(indexLeafIds.single(), indexObjects)
                val downloadUrl = remoteIndex.downloadUrl?.trim().orEmpty()
                check(downloadUrl.isNotEmpty()) { "$PROJECT_INDEX_FILE 缺少下载地址" }
                fileDataExchange.downloadFile(
                    downloadUrl = downloadUrl,
                    targetFile = workspace.resolveWithinRoot(PROJECT_INDEX_FILE),
                ).getOrThrow()
                PreparedProjectWorkspace(
                    directory = workspace,
                    projectFolderId = root.id,
                    androidFolderId = root.children.orEmpty().taskIndexFolderId(root.id),
                )
            } catch (throwable: Throwable) {
                workspace.deleteRecursively()
                throw throwable
            }
        }.rethrowCancellation()
    }

    /**
     * 将当前正式本地项目包复制到新的编辑工作区。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param mapId 待编辑地图 ID。
     * @return 正式缓存完整时返回工作区；缺少地图或项目索引时返回失败，由调用方决定是否改走服务器下载。
     */
    suspend fun prepareEditWorkspace(
        userId: String,
        projectId: String,
        mapId: String,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            validateKeys(userId, projectId, mapId)
            check(localMapRepository.getMap(userId, projectId, mapId) != null) { "本地不存在目标地图" }
            val files = localMapRepository.getProjectFiles(userId, projectId)
            val index = files.firstOrNull { it.relativePath.invariantPath() == PROJECT_INDEX_FILE }
                ?: error("正式本地项目包缺少 $PROJECT_INDEX_FILE")
            val sourceRoot = File(index.localPath).parentFile?.canonicalFile
                ?: error("正式本地项目根目录无效")
            check(sourceRoot.isDirectory) { "正式本地项目目录不存在" }
            val workspace = newWorkspaceDirectory(userId, projectId, mapId)
            try {
                sourceRoot.copyRecursively(workspace, overwrite = true)
                workspace.removeEmbeddedMapFiles()
                workspace
            } catch (throwable: Throwable) {
                workspace.deleteRecursively()
                throw throwable
            }
        }.rethrowCancellation()
    }

    /**
     * 将已发布的编辑工作区复制为新的正式本地版本目录。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param workspace 已完成最终 JSON 校验与服务器发布的工作区。
     * @return 可直接交给 `ProjectBundleImporter` 的正式版本目录。
     */
    suspend fun promote(userId: String, projectId: String, workspace: File): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(workspace.isDirectory) { "编辑工作区不存在" }
                workspace.removeEmbeddedMapFiles()
                val projectDirectory = File(context.filesDir, "$BUNDLE_ROOT/$userId/$projectId")
                check(projectDirectory.isDirectory || projectDirectory.mkdirs()) { "无法创建正式项目目录" }
                val target = File(projectDirectory, "$VERSION_PREFIX${System.currentTimeMillis()}-${UUID.randomUUID()}")
                workspace.copyRecursively(target, overwrite = false)
                check(File(target, PROJECT_INDEX_FILE).isFile) { "正式项目版本缺少 $PROJECT_INDEX_FILE" }
                target
            }.rethrowCancellation()
        }

    /**
     * 删除指定编辑工作区。
     *
     * @param workspace 由本 Repository 创建的工作区；路径越界时拒绝删除。
     */
    suspend fun discard(workspace: File?) = withContext(Dispatchers.IO) {
        workspace ?: return@withContext
        val root = File(context.cacheDir, WORKSPACE_ROOT).canonicalFile
        val target = workspace.canonicalFile
        if (target.path.startsWith(root.path + File.separator)) target.deleteRecursively()
    }

    /**
     * 删除当前项目不再被 Room 引用的旧正式版本目录。
     *
     * 此方法只能清理 `filesDir/project-bundles/{userId}/{projectId}` 下以 `bundle-` 开头的目录，
     * 且始终保留 [activeRoot]。单个目录删除失败不会中断后续清理。
     *
     * @param userId 当前用户 ID。
     * @param projectId 当前项目 ID。
     * @param activeRoot Room 新快照引用的正式项目根目录。
     * @return 未能删除的安全目录绝对路径；空列表表示全部清理成功。
     */
    suspend fun cleanupObsoleteFormalVersions(
        userId: String,
        projectId: String,
        activeRoot: File,
    ): List<String> = withContext(Dispatchers.IO) {
        validateKeys(userId, projectId, mapId = "_cleanup_")
        val projectDirectory = File(context.filesDir, "$BUNDLE_ROOT/$userId/$projectId").canonicalFile
        val active = activeRoot.canonicalFile
        require(active.path.startsWith(projectDirectory.path + File.separator)) {
            "正式项目版本路径越界"
        }
        projectDirectory.listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.startsWith(VERSION_PREFIX) && it.canonicalFile != active }
            .mapNotNull { directory ->
                directory.absolutePath.takeUnless { directory.deleteRecursively() }
            }
    }

    private fun newWorkspaceDirectory(userId: String, projectId: String, mapId: String): File {
        val parent = File(context.cacheDir, "$WORKSPACE_ROOT/$userId/$projectId")
        check(parent.isDirectory || parent.mkdirs()) { "无法创建地图编辑目录" }
        return File(parent, "$mapId-${UUID.randomUUID()}").also {
            check(it.mkdirs()) { "无法创建地图编辑工作区" }
        }
    }

    private suspend fun loadRemoteBundle(token: String, projectId: String): RemoteBundle {
        val tree = fileDataExchange.getProjectFileTree(token, projectId).getOrThrow()
        val root = tree.findNode(TILE_CARRIER_PROJECT_NAME)
            ?: error("文件树缺少 $TILE_CARRIER_PROJECT_NAME 根目录")
        require(root.id.isNotBlank()) { "$TILE_CARRIER_PROJECT_NAME 目录 ID 为空" }
        val leaves = root.collectLeaves().mapNotNull { leaf ->
            root.localTaskIndexPath(leaf.relativePath)?.let { leaf.copy(relativePath = it) }
        }.filter { shouldDownloadProjectFile(it.relativePath) }
        val remoteById = fileDataExchange.getAllProjectFiles(token, projectId)
            .getOrThrow().associateBy(ProjectRemoteFile::id)
        return RemoteBundle(
            leaves = leaves,
            filesById = remoteById,
            projectFolderId = root.id,
            androidFolderId = if (remoteById.values.any { file ->
                    val folderId = file.regionId?.takeIf(String::isNotBlank) ?: file.parentId
                    folderId == root.id && (file.fileFullName ?: file.fileName).equals(TASK_INDEX_FILE, true)
                }) root.id else root.children.orEmpty().taskIndexFolderId(root.id),
        )
    }

    private suspend fun downloadLeaf(remote: RemoteBundle, leaf: WorkspaceLeaf, workspace: File) {
        val remoteFile = remote.filesById[leaf.fileId]
            ?: error("文件列表缺少 ${leaf.relativePath} 对应对象")
        val url = remoteFile.downloadUrl?.trim().orEmpty()
        check(url.isNotEmpty()) { "${leaf.relativePath} 缺少下载地址" }
        val target = workspace.safeResolve(leaf.relativePath)
        fileDataExchange.downloadFile(url, target).getOrThrow()
        restoreMapImageReference(leaf.relativePath, target)
    }

    private suspend fun createWorkspaceWithOptionalFormalBaseline(
        userId: String,
        projectId: String,
        workspaceKey: String,
    ): Pair<File, Boolean> {
        var workspace = newWorkspaceDirectory(userId, projectId, workspaceKey)
        val sourceRoot = try {
            findFormalProjectRoot(userId, projectId)
        } catch (cancellation: CancellationException) {
            workspace.deleteRecursively()
            throw cancellation
        } catch (_: Throwable) {
            null
        } ?: return workspace to false
        return try {
            sourceRoot.copyRecursively(workspace, overwrite = true)
            workspace.removeEmbeddedMapFiles()
            workspace to true
        } catch (cancellation: CancellationException) {
            workspace.deleteRecursively()
            throw cancellation
        } catch (_: Throwable) {
            workspace.deleteRecursively()
            workspace = newWorkspaceDirectory(userId, projectId, workspaceKey)
            workspace to false
        }
    }

    private suspend fun findFormalProjectRoot(userId: String, projectId: String): File? {
        val index = localMapRepository.getProjectFiles(userId, projectId)
            .firstOrNull { it.relativePath.invariantPath().equals(PROJECT_INDEX_FILE, ignoreCase = true) }
            ?: return null
        val root = File(index.localPath).parentFile?.canonicalFile ?: return null
        return root.takeIf(File::isDirectory)
    }

    private fun validateTaskWorkspaceIndexes(workspace: File, projectId: String) {
        val indexFile = File(workspace, PROJECT_INDEX_FILE)
        require(indexFile.isFile) { "工作区缺少 $PROJECT_INDEX_FILE" }
        val parsedProject = ProjectIndexParser().parse(indexFile)
        require(parsedProject.projectId == projectId) {
            "项目索引 ID ${parsedProject.projectId} 与当前项目 $projectId 不一致"
        }
        val androidIndex = workspace.resolveWithinRoot(ANDROID_TASK_INDEX_PATH)
        if (androidIndex.isFile) {
            val parsed = json.decodeFromString(
                AndroidTaskIndexDefinition.serializer(),
                androidIndex.readText(Charsets.UTF_8),
            )
            require(parsed.projectId.isBlank() || parsed.projectId == projectId) {
                "Android 任务索引属于其他项目：${parsed.projectId}"
            }
        }
    }

    private fun writeEmptyProjectIndex(indexFile: File, projectId: String) {
        indexFile.writeText(
            """
            {
              "projectId": "$projectId",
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

    private fun validateKeys(userId: String, projectId: String, mapId: String) {
        require(userId.isNotBlank()) { "用户 ID 不能为空" }
        require(SAFE_SEGMENT.matches(projectId)) { "项目 ID 包含非法字符" }
        require(SAFE_SEGMENT.matches(mapId)) { "地图 ID 包含非法字符" }
    }

    private companion object {
        const val WORKSPACE_ROOT = "create-map-workspaces"
        const val BUNDLE_ROOT = "project-bundles"
        const val VERSION_PREFIX = "bundle-"
        const val TILE_CARRIER_PROJECT_NAME = "TileCarrierProject"
        const val PROJECT_INDEX_FILE = "project_index.json"
        val SAFE_SEGMENT = Regex("[A-Za-z0-9._-]+")
    }
}

private data class WorkspaceLeaf(val fileId: String, val relativePath: String)
private data class RemoteBundle(
    val leaves: List<WorkspaceLeaf>,
    val filesById: Map<String, ProjectRemoteFile>,
    val projectFolderId: String,
    val androidFolderId: String?,
)

/** 工作区及本次目录树快照中的发布目标 ID。 */
data class PreparedProjectWorkspace(
    val directory: File,
    val projectFolderId: String,
    val androidFolderId: String?,
)

data class ProjectPublishFolderIds(
    val projectFolderId: String,
    val androidFolderId: String?,
)

private fun RemoteBundle.toPreparedWorkspace(directory: File): PreparedProjectWorkspace =
    PreparedProjectWorkspace(directory, projectFolderId, androidFolderId)

internal fun selectRemoteProjectIndex(
    treeFileId: String,
    folderFiles: List<ProjectRemoteFile>,
): ProjectRemoteFile {
    require(treeFileId.isNotBlank()) { "项目索引文件 ID 为空" }
    val matching = folderFiles.filter { remote ->
        remote.id == treeFileId &&
            remote.fileFullName.equals("project_index.json", ignoreCase = true)
    }
    check(matching.size == 1) { "未查询到文件树对应的 project_index.json" }
    return matching.single()
}

internal sealed interface CreateMapWorkspacePlan {
    /** 服务器索引存在，沿用正式本地包加远端增量刷新的原有流程。 */
    data object RefreshIndexedBundle : CreateMapWorkspacePlan

    /**
     * 服务器索引不存在，需要从权威空项目初始化工作区。
     *
     * [relativePaths] 保存服务器文件树中仅属于当前地图的原始相对路径，供下载阶段精确匹配；
     * 其他地图和任务文件不会出现在该列表中。
     */
    data class InitializeEmptyProject(
        val relativePaths: List<String>,
    ) : CreateMapWorkspacePlan
}

/**
 * 根据服务器文件树决定新建地图工作区的同步方式。
 *
 * `project_index.json` 是区分“有效既有项目”和“权威空项目”的唯一依据。只要服务器存在该索引，
 * 就返回 [CreateMapWorkspacePlan.RefreshIndexedBundle]，具体资源仍由原有增量逻辑处理；不会因为某个
 * 地图目录暂时缺失而改变整个项目的同步语义。
 *
 * 服务器无索引时，仅选择 `map_states/{mapId}/` 下的文件，并在执行任何工作区清理或下载之前验证
 * 本次上传是否同时包含 YAML 元数据和 PGM 栅格图。提前校验可以避免先清空临时基线后才发现上传
 * 不完整，也保证失败信息明确指向本次地图，而不是误报为项目索引问题。
 *
 * @param remoteRelativePaths 文件服务器 `TileCarrierProject` 下可下载文件的相对路径。
 * @param mapId 本次新建地图的稳定 ID，用于隔离其他无索引约束的残留地图目录。
 * @return 有索引时返回增量刷新计划；无索引且当前地图上传完整时返回仅包含当前地图的初始化计划。
 * @throws IllegalStateException 服务器无索引且当前地图缺少 `map.yaml` 或 `map.pgm`。
 */
internal fun planCreateMapWorkspace(
    remoteRelativePaths: List<String>,
    mapId: String,
): CreateMapWorkspacePlan {
    if (remoteRelativePaths.any { it.invariantPath().equals("project_index.json", ignoreCase = true) }) {
        return CreateMapWorkspacePlan.RefreshIndexedBundle
    }

    // 尾部斜杠用于确保 map_1 不会错误匹配 map_10；服务器路径比较忽略大小写和分隔符差异。
    val currentMapPrefix = "map_states/$mapId/"
    val currentMapPaths = remoteRelativePaths.filter {
        it.invariantPath().startsWith(currentMapPrefix, ignoreCase = true)
    }
    val normalizedCurrentMapPaths = currentMapPaths
        .map { it.invariantPath().lowercase() }
        .toSet()
    val requiredPaths = listOf(
        "${currentMapPrefix}raw_grid/map.yaml",
        "${currentMapPrefix}raw_grid/map.pgm",
    )
    val missingPaths = requiredPaths.filter { it.lowercase() !in normalizedCurrentMapPaths }
    check(missingPaths.isEmpty()) {
        "本次地图上传不完整，缺少：${missingPaths.joinToString()}"
    }
    return CreateMapWorkspacePlan.InitializeEmptyProject(currentMapPaths)
}

/**
 * 清空一个已经创建好的新建地图临时工作区，同时保留工作区根目录本身。
 *
 * 该方法用于服务器无索引分支，删除从正式本地包复制而来的旧 `project_index.json`、`map_states`、
 * `Android/task_index.json` 及其他项目资源。调用目标始终是本 Repository 刚创建的临时目录，
 * 不会操作 Room 记录或 `filesDir/project-bundles` 下的正式版本。删除任何子项失败都会立即抛错，
 * 随后由 [ProjectBundleWorkspaceRepository.prepareCreateMapWorkspace] 的异常处理删除整个临时工作区。
 *
 * @throws IllegalStateException 工作区不存在、不是目录，或任一旧资源无法删除。
 */
internal fun File.clearCreateMapWorkspaceContents() {
    check(isDirectory) { "地图编辑工作区不存在" }
    listFiles().orEmpty().forEach { child ->
        check(child.deleteRecursively()) { "无法清空地图编辑工作区：${child.path}" }
    }
}

/** 收集根目录内的文件叶子，并保留相对路径。 */
private fun ProjectFileTreeNode.collectLeaves(prefix: String = ""): List<WorkspaceLeaf> {
    val children = children.orEmpty()
    if (children.isEmpty()) return emptyList()
    return children.flatMap { child ->
        val path = listOf(prefix, child.name).filter(String::isNotBlank).joinToString("/")
        if (child.children.orEmpty().isEmpty() && child.isFileNode) {
            listOf(WorkspaceLeaf(child.id, localMapAssetPath(path)))
        } else {
            child.collectLeaves(path)
        }
    }
}

private fun List<ProjectFileTreeNode>.findNode(name: String): ProjectFileTreeNode? =
    asSequence().mapNotNull { it.takeIf { node -> node.name.equals(name, true) } ?: it.children.orEmpty().findNode(name) }
        .firstOrNull()

private fun File.safeResolve(relativePath: String): File {
    require(relativePath.isNotBlank() && !File(relativePath).isAbsolute) { "项目资源路径无效" }
    val root = canonicalFile
    val target = File(root, relativePath.replace('/', File.separatorChar)).canonicalFile
    require(target.path.startsWith(root.path + File.separator)) { "项目资源路径越界" }
    target.parentFile?.let { check(it.isDirectory || it.mkdirs()) { "无法创建项目资源目录" } }
    return target
}

private fun File.resolveWithinRoot(relativePath: String): File {
    require(relativePath.isNotBlank() && !File(relativePath).isAbsolute) { "项目资源路径无效" }
    val root = canonicalFile
    val target = File(root, relativePath.replace('/', File.separatorChar)).canonicalFile
    require(target.path.startsWith(root.path + File.separator)) { "项目资源路径越界" }
    return target
}

internal fun File.removeEmbeddedMapFiles() {
    walkBottomUp()
        .filter { it.isFile && isEmbeddedMapFile(it.name) }
        .forEach { check(it.delete()) { "无法删除本地嵌入式地图文件：${it.path}" } }
}

private fun String.invariantPath(): String = replace('\\', '/').trimStart('/')

private fun <T> Result<T>.rethrowCancellation(): Result<T> = onFailure {
    if (it is CancellationException) throw it
}
