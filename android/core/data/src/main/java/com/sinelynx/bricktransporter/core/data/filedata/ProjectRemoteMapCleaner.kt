package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.request.project.DeleteFileFolderRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileDeleteRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode
import com.sinelynx.bricktransporter.core.model.response.project.ProjectRemoteFile
import com.sinelynx.bricktransporter.core.network.datasource.project.ProjectNetworkDataSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按地图目录递归软删除文件服务器中的全部有效文件及对应文件夹。
 *
 * 本类先清空 `TileCarrierProject/map_states/{mapId}` 及其子目录中的文件记录，
 * 待文件清空完成后，自下而上（按目录深度倒序）调用 `DeleteFileFolder` 接口删除空文件夹及地图根文件夹。
 */
@Singleton
class ProjectRemoteMapCleaner @Inject constructor(
    private val networkDataSource: ProjectNetworkDataSource,
    private val fileDataExchange: FileDataExchange,
) {
    /**
     * 递归软删除指定地图目录中的文件与文件夹，并回查残留。
     *
     * 此挂起方法在 IO 线程执行。目标地图目录不存在视为幂等成功。单个文件或文件夹删除失败会记录
     * 在结果中，不会阻断其他清理工作；调用方应根据 [ProjectRemoteMapCleanupResult.failures]
     * 决定是否向用户提示服务器残留。
     *
     * @param token APP 当前登录 Token，供文件列表与删除接口使用。
     * @param projectId 当前项目 ID。
     * @param mapId 待清理地图 ID，对应 `map_states` 下的目录名。
     * @return 成功时返回清理统计；文档树本身查询失败时返回失败。
     */
    suspend fun softDeleteMapFiles(
        token: String,
        projectId: String,
        mapId: String,
    ): Result<ProjectRemoteMapCleanupResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }
            require(mapId.isNotBlank()) { "地图 ID 不能为空" }

            val tree = networkDataSource.getAllFileDocumentTree(
                token = token,
                request = ProjectFileTreeRequest(projectId),
            )
            check(tree.isSucceeded) {
                tree.message?.takeIf(String::isNotBlank) ?: "项目文档树查询失败"
            }
            val root = tree.data.findNode(TILE_CARRIER_PROJECT_NAME)
                ?: error("文件树缺少 $TILE_CARRIER_PROJECT_NAME 根目录")
            val mapStates = root.directDirectory(MAP_STATES_DIRECTORY)
                ?: return@runCatching ProjectRemoteMapCleanupResult(mapId, 0, emptyList())
            val mapDirectory = mapStates.directDirectory(mapId)
                ?: return@runCatching ProjectRemoteMapCleanupResult(mapId, 0, emptyList())

            val directoriesWithDepth = mapDirectory.collectDirectoriesWithDepth()
            val directories = directoriesWithDepth.map { it.first }
            val failures = linkedMapOf<String, ProjectRemoteMapCleanupFailure>()
            val deletedIds = linkedSetOf<String>()

            // 阶段一：软删除文件
            repeat(CLEANUP_PASSES) {
                val activeFiles = directories.flatMap { directory ->
                    fileDataExchange.getFolderFiles(
                        token = token,
                        projectId = projectId,
                        regionId = directory.id,
                    ).fold(
                        onSuccess = { it },
                        onFailure = { error ->
                            failures["directory:${directory.id}"] = ProjectRemoteMapCleanupFailure(
                                fileId = "",
                                fileName = directory.name,
                                message = error.message ?: "目录文件查询失败",
                            )
                            emptyList()
                        },
                    )
                }.distinctBy(ProjectRemoteFile::id)

                activeFiles.forEach { file ->
                    val fileId = file.id.trim()
                    if (fileId.isEmpty()) {
                        failures["empty:${file.fileName}"] = ProjectRemoteMapCleanupFailure(
                            fileId = "",
                            fileName = file.fileName,
                            message = "服务器文件 ID 为空",
                        )
                        return@forEach
                    }
                    runCatching {
                        val response = networkDataSource.softDeleteFile(
                            token = token,
                            request = ProjectFileDeleteRequest(fileId),
                        )
                        check(response.isSucceeded) {
                            response.message?.takeIf(String::isNotBlank) ?: "文件软删除失败"
                        }
                    }.onSuccess {
                        deletedIds += fileId
                        failures.remove("file:$fileId")
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        failures["file:$fileId"] = ProjectRemoteMapCleanupFailure(
                            fileId = fileId,
                            fileName = file.fileFullName ?: file.fileName,
                            message = error.message ?: "文件软删除失败",
                        )
                    }
                }
            }

            directories.forEach { directory ->
                fileDataExchange.getFolderFiles(
                    token = token,
                    projectId = projectId,
                    regionId = directory.id,
                ).onSuccess { remaining ->
                    failures.remove("directory:${directory.id}")
                    remaining.forEach { file ->
                        failures["remaining:${file.id}:${file.fileName}"] = ProjectRemoteMapCleanupFailure(
                            fileId = file.id,
                            fileName = file.fileFullName ?: file.fileName,
                            message = "软删除后文件仍为有效状态",
                        )
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    failures["directory:${directory.id}"] = ProjectRemoteMapCleanupFailure(
                        fileId = "",
                        fileName = directory.name,
                        message = error.message ?: "目录回查失败",
                    )
                }
            }

            // 阶段二：自下而上（按深度降序）删除文件夹
            val sortedDirectoriesByDepthDesc = directoriesWithDepth.sortedByDescending { it.second }
            sortedDirectoriesByDepthDesc.forEach { (directory, _) ->
                val folderId = directory.id.trim()
                if (folderId.isNotBlank()) {
                    runCatching {
                        val response = networkDataSource.deleteFileFolder(
                            token = token,
                            request = DeleteFileFolderRequest(id = folderId),
                        )
                        check(response.isSucceeded) {
                            response.message?.takeIf(String::isNotBlank) ?: "文件夹删除失败"
                        }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        failures["folder:$folderId"] = ProjectRemoteMapCleanupFailure(
                            fileId = "",
                            fileName = directory.name,
                            message = error.message ?: "文件夹删除失败",
                        )
                    }
                }
            }

            // 文件夹删除接口可能对已不存在的目录返回失败。再次查询权威目录树，仅保留确实仍存在的目录警告。
            runCatching {
                val verificationTree = networkDataSource.getAllFileDocumentTree(
                    token = token,
                    request = ProjectFileTreeRequest(projectId),
                )
                check(verificationTree.isSucceeded) {
                    verificationTree.message?.takeIf(String::isNotBlank) ?: "目录删除结果回查失败"
                }
                val verificationRoot = verificationTree.data.findNode(TILE_CARRIER_PROJECT_NAME)
                    ?: error("回查文件树缺少 $TILE_CARRIER_PROJECT_NAME 根目录")
                verificationRoot.directDirectory(MAP_STATES_DIRECTORY)
                    ?.directDirectory(mapId)
                    ?.collectDirectoriesWithDepth()
                    .orEmpty()
                    .mapTo(mutableSetOf()) { (directory, _) -> directory.id }
            }.onSuccess { remainingDirectoryIds ->
                directories.forEach { directory ->
                    val failureKey = "folder:${directory.id}"
                    if (directory.id !in remainingDirectoryIds) {
                        failures.remove(failureKey)
                    } else if (failureKey !in failures) {
                        failures[failureKey] = ProjectRemoteMapCleanupFailure(
                            fileId = "",
                            fileName = directory.name,
                            message = "删除后目录仍存在",
                        )
                    }
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                failures["folder-verification:$mapId"] = ProjectRemoteMapCleanupFailure(
                    fileId = "",
                    fileName = "map_states/$mapId",
                    message = error.message ?: "目录删除结果回查失败",
                )
            }

            ProjectRemoteMapCleanupResult(
                mapId = mapId,
                deletedFileCount = deletedIds.size,
                failures = failures.values.toList(),
            )
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 扫描服务器 `TileCarrierProject/map_states` 目录，一键软删除所有未在 [activeMapIds] 中引用的残留地图文件夹。
     *
     * @param token APP 当前登录 Token。
     * @param projectId 当前项目 ID。
     * @param activeMapIds 当前项目权威 JSON 中仍在使用的有效地图 ID 集合。
     * @param cleanProjectIndex 是否同时软删除根目录下的 `project_index.json`。
     * @param cleanTaskIndex 是否同时软删除 `Android/task_index.json`。
     * @return 每个清理出的残留地图目录的清理统计列表。
     */
    suspend fun cleanOrphanMapFiles(
        token: String,
        projectId: String,
        activeMapIds: Set<String>,
        cleanProjectIndex: Boolean = false,
        cleanTaskIndex: Boolean = false,
    ): Result<List<ProjectRemoteMapCleanupResult>> = withContext(Dispatchers.IO) {
        runCatching {
            require(token.isNotBlank()) { "登录凭证不能为空" }
            require(projectId.isNotBlank()) { "项目 ID 不能为空" }

            val tree = networkDataSource.getAllFileDocumentTree(
                token = token,
                request = ProjectFileTreeRequest(projectId),
            )
            check(tree.isSucceeded) {
                tree.message?.takeIf(String::isNotBlank) ?: "项目文档树查询失败"
            }
            val root = tree.data.findNode(TILE_CARRIER_PROJECT_NAME)
                ?: error("文件树缺少 $TILE_CARRIER_PROJECT_NAME 根目录")
            val mapStates = root.directDirectory(MAP_STATES_DIRECTORY)

            val orphanMapDirectories = mapStates?.children.orEmpty()
                .filter(ProjectFileTreeNode::isDirectoryNode)
                .filter { it.name !in activeMapIds }

            val orphanResults = orphanMapDirectories.map { orphanDir ->
                softDeleteMapFiles(token, projectId, orphanDir.name).getOrThrow()
            }.toMutableList()

            if (cleanProjectIndex || cleanTaskIndex) {
                val indexFailures = deleteRemoteIndexFiles(
                    token = token,
                    projectId = projectId,
                    rootNode = root,
                    cleanProjectIndex = cleanProjectIndex,
                    cleanTaskIndex = cleanTaskIndex,
                )
                orphanResults.add(
                    ProjectRemoteMapCleanupResult(
                        mapId = INDEX_FILES_RESULT_ID,
                        deletedFileCount = 0,
                        failures = indexFailures,
                    )
                )
            }

            orphanResults
        }.onFailure { if (it is CancellationException) throw it }
    }

    /**
     * 软删除服务器根目录下的 `project_index.json` 以及 `Android/task_index.json` 索引文件。
     */
    private suspend fun deleteRemoteIndexFiles(
        token: String,
        projectId: String,
        rootNode: ProjectFileTreeNode,
        cleanProjectIndex: Boolean,
        cleanTaskIndex: Boolean,
    ): List<ProjectRemoteMapCleanupFailure> {
        val failures = mutableListOf<ProjectRemoteMapCleanupFailure>()

        if (cleanProjectIndex) {
            fileDataExchange.getFolderFiles(token, projectId, rootNode.id)
                .onSuccess { files ->
                    files.filter { it.fileFullName.equals("project_index.json", ignoreCase = true) }
                        .forEach { file ->
                            runCatching {
                                val resp = networkDataSource.softDeleteFile(
                                    token = token,
                                    request = ProjectFileDeleteRequest(file.id),
                                )
                                check(resp.isSucceeded) { resp.message ?: "软删除 project_index.json 失败" }
                            }.onFailure { error ->
                                if (error is CancellationException) throw error
                                failures.add(
                                    ProjectRemoteMapCleanupFailure(
                                        fileId = file.id,
                                        fileName = "project_index.json",
                                        message = error.message ?: "删除失败",
                                    )
                                )
                            }
                        }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    failures.add(
                        ProjectRemoteMapCleanupFailure(
                            fileId = "",
                            fileName = "project_index.json",
                            message = error.message ?: "查询根目录文件失败",
                        )
                    )
                }
        }

        if (cleanTaskIndex) {
            val androidFolderId = rootNode.children.orEmpty().taskIndexFolderId(rootNode.id)
            if (androidFolderId != null) {
                fileDataExchange.getFolderFiles(token, projectId, androidFolderId)
                    .onSuccess { files ->
                        files.filter { it.fileFullName.equals("task_index.json", ignoreCase = true) }
                            .forEach { file ->
                                runCatching {
                                    val resp = networkDataSource.softDeleteFile(
                                        token = token,
                                        request = ProjectFileDeleteRequest(file.id),
                                    )
                                    check(resp.isSucceeded) { resp.message ?: "软删除 task_index.json 失败" }
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    failures.add(
                                        ProjectRemoteMapCleanupFailure(
                                            fileId = file.id,
                                            fileName = "Android/task_index.json",
                                            message = error.message ?: "删除失败",
                                        )
                                    )
                                }
                            }
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        failures.add(
                            ProjectRemoteMapCleanupFailure(
                                fileId = "",
                                fileName = "Android/task_index.json",
                                message = error.message ?: "查询 Android 目录文件失败",
                            )
                        )
                    }
            }
        }
        return failures
    }

    private companion object {
        const val TILE_CARRIER_PROJECT_NAME = "TileCarrierProject"
        const val MAP_STATES_DIRECTORY = "map_states"
        const val CLEANUP_PASSES = 2
        const val INDEX_FILES_RESULT_ID = "[IndexFiles]"
    }
}

/**
 * 文件服务器地图资源清理结果。
 *
 * @property mapId 目标地图 ID。
 * @property deletedFileCount 已收到成功响应的去重文件数量。
 * @property failures 查询、软删除、文件夹删除或回查失败项；非空表示服务器可能存在残留。
 */
data class ProjectRemoteMapCleanupResult(
    val mapId: String,
    val deletedFileCount: Int,
    val failures: List<ProjectRemoteMapCleanupFailure>,
)

/**
 * 单个服务器残留或查询失败信息。
 *
 * @property fileId 文件 ID；目录相关失败时为空。
 * @property fileName 文件名或目录名。
 * @property message 失败原因。
 */
data class ProjectRemoteMapCleanupFailure(
    val fileId: String,
    val fileName: String,
    val message: String,
)

/** 深度优先查找指定名称节点。 */
private fun List<ProjectFileTreeNode>.findNode(name: String): ProjectFileTreeNode? =
    asSequence().mapNotNull { node ->
        node.takeIf { it.name.equals(name, ignoreCase = true) }
            ?: node.children.orEmpty().findNode(name)
    }.firstOrNull()

/** 只在当前目录的直接子节点中定位目录，避免同名地图跨路径误删。 */
private fun ProjectFileTreeNode.directDirectory(name: String): ProjectFileTreeNode? =
    children.orEmpty().firstOrNull {
        it.isDirectoryNode && it.name.equals(name, ignoreCase = true)
    }

/** 收集当前目录和所有子目录及其相对深度。 */
private fun ProjectFileTreeNode.collectDirectoriesWithDepth(depth: Int = 0): List<Pair<ProjectFileTreeNode, Int>> =
    listOf(this to depth) + children.orEmpty()
        .filter(ProjectFileTreeNode::isDirectoryNode)
        .flatMap { it.collectDirectoriesWithDepth(depth + 1) }
