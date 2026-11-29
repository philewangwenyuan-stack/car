package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.request.project.DeleteFileFolderRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileDeleteRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileListRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.DeleteFileFolderResponse
import com.sinelynx.bricktransporter.core.model.response.project.MapListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileMutationResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeNode
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectRemoteFile
import com.sinelynx.bricktransporter.core.model.response.project.ProjectTreeResponse
import com.sinelynx.bricktransporter.core.network.datasource.project.ProjectNetworkDataSource
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MultipartBody
import okhttp3.RequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectRemoteMapCleanerTypeCompatibilityTest {
    @Test
    fun documentTreeType_doesNotSendFileNodesToFolderDeleteApi() = runBlocking {
        val state = RemoteFolderState()
        val result = newCleaner(state).softDeleteMapFiles("token", "project", "map_1").getOrThrow()

        assertEquals(1, result.deletedFileCount)
        assertTrue(result.failures.isEmpty())
        assertEquals(listOf("raw_dir", "map_dir"), state.deletedFolderRequestIds)
        assertTrue("file-1" !in state.deletedFolderRequestIds)
    }

    @Test
    fun missingFolderResponse_isIgnoredWhenVerificationShowsFolderGone() = runBlocking {
        val state = RemoteFolderState(missingResponseFolderIds = setOf("raw_dir", "map_dir"))
        val result = newCleaner(state).softDeleteMapFiles("token", "project", "map_1").getOrThrow()

        assertTrue(result.failures.isEmpty())
    }

    @Test
    fun failedFolderDelete_isReportedWhenVerificationShowsFolderRemaining() = runBlocking {
        val state = RemoteFolderState(failedFolderId = "raw_dir")
        val result = newCleaner(state).softDeleteMapFiles("token", "project", "map_1").getOrThrow()

        assertTrue(result.failures.any { it.fileName == "raw_grid" })
    }

    private fun newCleaner(state: RemoteFolderState) = ProjectRemoteMapCleaner(
        networkDataSource = TypeAwareFakeProjectNetworkDataSource(state),
        fileDataExchange = TypeAwareFakeFileDataExchange(state),
    )
}

private data class RemoteFolderState(
    val filesByFolder: MutableMap<String, MutableList<ProjectRemoteFile>> = mutableMapOf(
        "map_dir" to mutableListOf(),
        "raw_dir" to mutableListOf(
            ProjectRemoteFile(id = "file-1", fileName = "map.pgm", fileFullName = "map.pgm"),
        ),
    ),
    val missingResponseFolderIds: Set<String> = emptySet(),
    val failedFolderId: String? = null,
    val remainingFolderIds: MutableSet<String> = mutableSetOf("map_dir", "raw_dir"),
    val deletedFolderRequestIds: MutableList<String> = mutableListOf(),
)

private class TypeAwareFakeProjectNetworkDataSource(
    private val state: RemoteFolderState,
) : ProjectNetworkDataSource {
    override suspend fun getAllFileDocumentTree(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse = ProjectFileTreeResponse(code = 0, data = state.documentTree())

    override suspend fun softDeleteFile(
        token: String,
        request: ProjectFileDeleteRequest,
    ): ProjectFileMutationResponse {
        state.filesByFolder.values.forEach { files -> files.removeAll { it.id == request.id } }
        return ProjectFileMutationResponse(code = 0)
    }

    override suspend fun deleteFileFolder(
        token: String,
        request: DeleteFileFolderRequest,
    ): DeleteFileFolderResponse {
        state.deletedFolderRequestIds += request.id
        val canDelete = request.id != state.failedFolderId &&
            state.filesByFolder[request.id].orEmpty().isEmpty() &&
            !(request.id == "map_dir" && "raw_dir" in state.remainingFolderIds)
        if (canDelete) state.remainingFolderIds -= request.id
        return if (canDelete && request.id !in state.missingResponseFolderIds) {
            DeleteFileFolderResponse(code = JsonPrimitive(0))
        } else {
            DeleteFileFolderResponse(code = JsonPrimitive(500), message = "目录不存在或删除失败")
        }
    }

    override suspend fun getRegionTree(token: String, projectId: String): ProjectTreeResponse = error("unused")
    override suspend fun getMapList(token: String, projectId: String): MapListResponse = error("unused")
    override suspend fun getAllFileFolderTreeList(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse = error("unused")
    override suspend fun getFileListByFolder(
        token: String,
        request: ProjectFileListRequest,
    ): ProjectFileListResponse = error("unused")
    override suspend fun uploadFileToFolder(
        token: String,
        regionId: RequestBody,
        overwrite: RequestBody,
        file: MultipartBody.Part,
    ): ProjectFileMutationResponse = error("unused")
}

private class TypeAwareFakeFileDataExchange(
    private val state: RemoteFolderState,
) : FileDataExchange {
    override suspend fun getFolderFiles(
        token: String,
        projectId: String,
        regionId: String,
        fileFullName: String?,
    ): Result<List<ProjectRemoteFile>> = Result.success(state.filesByFolder[regionId].orEmpty().toList())

    override suspend fun getProjectFileTree(
        token: String,
        projectId: String,
    ): Result<List<ProjectFileTreeNode>> = error("unused")
    override suspend fun getAllProjectFiles(
        token: String,
        projectId: String,
    ): Result<List<ProjectRemoteFile>> = error("unused")
    override suspend fun downloadFile(downloadUrl: String, targetFile: File): Result<Long> = error("unused")
}

private fun RemoteFolderState.documentTree(): List<ProjectFileTreeNode> {
    val rawDirectory = ProjectFileTreeNode(
        id = "raw_dir",
        name = "raw_grid",
        type = 3,
        children = filesByFolder["raw_dir"].orEmpty().map { file ->
            ProjectFileTreeNode(id = file.id, name = file.fileName, type = 5)
        },
    )
    val mapChildren = buildList {
        if ("raw_dir" in remainingFolderIds) add(rawDirectory)
        addAll(filesByFolder["map_dir"].orEmpty().map { file ->
            ProjectFileTreeNode(id = file.id, name = file.fileName, type = 5)
        })
    }
    val mapDirectories = if ("map_dir" in remainingFolderIds) {
        listOf(ProjectFileTreeNode(id = "map_dir", name = "map_1", type = 3, children = mapChildren))
    } else {
        emptyList()
    }
    return listOf(
        ProjectFileTreeNode(
            id = "root",
            name = "TileCarrierProject",
            type = 3,
            children = listOf(
                ProjectFileTreeNode(id = "map_states", name = "map_states", type = 3, children = mapDirectories),
            ),
        ),
    )
}
