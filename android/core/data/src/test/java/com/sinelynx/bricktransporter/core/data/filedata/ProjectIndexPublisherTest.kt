package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileDeleteRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileListRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.request.project.AddFileFolderRequest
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectIndexPublisherTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun projectPublicationUsesUploadResponseWithoutQueriesOrDeletion() = runBlocking {
        val remote = PublisherFixture(ResponseShape.NESTED_DATA)
        val publisher = ProjectIndexPublisher(remote, remote.exchange)
        val file = temp.newFile().apply { writeText("""{"projectId":"p"}""") }

        val result = publisher.publish("token", "p", "project-folder", file)

        assertEquals("uploaded-id", result.getOrThrow())
        remote.assertSingleOverwrite("project-folder", "project_index.json", file)
        assertEquals(0, remote.downloadCount)
        assertFalse(File(file.parentFile, ".project_index.verify.tmp").exists())
    }

    @Test
    fun androidPublicationAcceptsTopLevelUploadReferenceWithoutQueriesOrDeletion() = runBlocking {
        val remote = PublisherFixture(ResponseShape.TOP_LEVEL)
        val publisher = ProjectIndexPublisher(remote, remote.exchange)
        val file = temp.newFile().apply { writeText("""{"projectId":"p","tasks":[]}""") }

        val result = publisher.publishAndroidTaskIndex(
            "token", "p", "project-folder", "android-folder", file,
        )

        assertEquals("uploaded-id", result.getOrThrow())
        remote.assertSingleOverwrite("android-folder", "task_index.json", file)
        assertEquals(0, remote.downloadCount)
        assertFalse(File(file.parentFile, ".task_index.verify.tmp").exists())
    }

    @Test
    fun projectPublicationAcceptsResultWrappedUploadReference() = runBlocking {
        val remote = PublisherFixture(ResponseShape.NESTED_RESULT)
        val publisher = ProjectIndexPublisher(remote, remote.exchange)
        val file = temp.newFile().apply { writeText("""{"projectId":"p"}""") }

        assertEquals("uploaded-id", publisher.publish("token", "p", "project-folder", file).getOrThrow())
        remote.assertSingleOverwrite("project-folder", "project_index.json", file)
        assertEquals(0, remote.downloadCount)
    }

    @Test
    fun existingAndroidFolderIsReusedWhenWorkspaceHasNoFolderId() = runBlocking {
        val remote = PublisherFixture(ResponseShape.TOP_LEVEL).apply { androidFolderVisible = true }
        val file = temp.newFile().apply { writeText("{}") }
        ProjectIndexPublisher(remote, remote.exchange)
            .publishAndroidTaskIndex("token", "p", "project-folder", null, file).getOrThrow()
        assertEquals(0, remote.createFolderCount)
        assertEquals("android-folder", remote.regionId)
        assertEquals(1, remote.uploadCount)
    }

    @Test
    fun concurrentFolderCreationLooksUpTheWinningFolder() = runBlocking {
        val remote = PublisherFixture(ResponseShape.TOP_LEVEL).apply { concurrentFolderCreate = true }
        val file = temp.newFile().apply { writeText("{}") }
        ProjectIndexPublisher(remote, remote.exchange)
            .publishAndroidTaskIndex("token", "p", "project-folder", null, file).getOrThrow()
        assertEquals(1, remote.createFolderCount)
        assertEquals(2, remote.documentTreeCount)
        assertEquals("android-folder", remote.regionId)
    }

    @Test
    fun firstTaskCreatesAndroidFolderAndUsesReturnedId() = runBlocking {
        val remote = PublisherFixture(ResponseShape.NOT_OVERWRITTEN)
        val file = temp.newFile().apply { writeText("{}") }
        ProjectIndexPublisher(remote, remote.exchange)
            .publishAndroidTaskIndex("token", "p", "project-folder", null, file).getOrThrow()
        assertEquals(1, remote.createFolderCount)
        assertEquals("android-folder", remote.regionId)
    }

    @Test
    fun inaccessibleReservedFolderUsesOneStableAlternateForCreateAndDelete() = runBlocking {
        val remote = PublisherFixture(ResponseShape.LEGACY_STRING_ID).apply { reservedFolderHidden = true }
        val file = temp.newFile().apply { writeText("{}") }
        val publisher = ProjectIndexPublisher(remote, remote.exchange)
        repeat(2) {
            assertEquals("uploaded-id",
                publisher.publishAndroidTaskIndex("token", "p", "project-folder", null, file).getOrThrow())
            assertEquals("alternate-id", remote.regionId)
        }
        assertEquals(listOf("Android", "Android-project-folder"), remote.attemptedFolderNames)
        assertEquals(2, remote.folderQueryCount)
        assertEquals(2, remote.uploadCount)
    }

    @Test
    fun bothHiddenReservedFoldersFallBackToProjectRootAndReuseItOnNextWrite() = runBlocking {
        val remote = PublisherFixture(ResponseShape.LEGACY_STRING_ID).apply {
            reservedFolderHidden = true
            alternateFolderHidden = true
        }
        val file = temp.newFile().apply { writeText("""{"projectId":"p","tasks":[]}""") }
        val publisher = ProjectIndexPublisher(remote, remote.exchange)

        repeat(2) {
            assertEquals("uploaded-id",
                publisher.publishAndroidTaskIndex("token", "p", "project-folder", null, file).getOrThrow())
            assertEquals("project-folder", remote.regionId)
        }
        assertEquals(listOf("Android", "Android-project-folder"), remote.attemptedFolderNames)
        assertEquals(2, remote.folderQueryCount)
        assertEquals(2, remote.uploadCount)
        assertEquals(0, remote.deleteCount)
    }

    @Test
    fun taskProjectIndexAcceptsIdOnlyReceiptAfterVerifyingTheActiveFile() = runBlocking {
        val remote = PublisherFixture(ResponseShape.LEGACY_STRING_ID).apply { verifyProjectReadback = true }
        val publisher = ProjectIndexPublisher(remote, remote.exchange)
        val file = temp.newFile().apply { writeText("""{"projectId":"p","tasks":[]}""") }

        assertEquals("uploaded-id", publisher.publish(
            "token", "p", "project-folder", file, verifyLegacyReceipt = true,
        ).getOrThrow())
        assertEquals(1, remote.downloadCount)
        remote.readbackMatches = false
        assertTrue(publisher.publish("token", "p", "project-folder", file, verifyLegacyReceipt = true).isFailure)
        assertEquals(0, remote.deleteCount)
    }

    @Test
    fun publicationFailsStrictlyForInvalidResponse() = runBlocking {
        val cases = listOf(
            ResponseShape.UPLOAD_FAILURE,
            ResponseShape.MISSING_ID,
            ResponseShape.MISSING_URL,
            ResponseShape.MISSING_OVERWRITTEN,
            ResponseShape.NOT_OVERWRITTEN,
            ResponseShape.LEGACY_STRING_ID,
        )
        cases.forEach { shape ->
            val remote = PublisherFixture(shape)
            val publisher = ProjectIndexPublisher(remote, remote.exchange)
            val file = temp.newFile().apply { writeText("""{"projectId":"p"}""") }

            assertTrue("$shape should fail", publisher.publish("token", "p", "project-folder", file).isFailure)
            assertEquals(0, remote.folderQueryCount)
            assertEquals(0, remote.documentTreeCount)
            assertEquals(0, remote.deleteCount)
            assertEquals(0, remote.downloadCount)
            assertFalse(File(file.parentFile, ".project_index.verify.tmp").exists())
        }
    }
}

private enum class ResponseShape {
    NESTED_DATA,
    NESTED_RESULT,
    TOP_LEVEL,
    UPLOAD_FAILURE,
    MISSING_ID,
    MISSING_URL,
    MISSING_OVERWRITTEN,
    NOT_OVERWRITTEN,
    LEGACY_STRING_ID,
}

private class PublisherFixture(private val shape: ResponseShape) : ProjectNetworkDataSource {
    var uploadedBytes = byteArrayOf()
    var uploadCount = 0
    var folderQueryCount = 0
    var documentTreeCount = 0
    var androidFolderVisible = false
    var concurrentFolderCreate = false
    var createFolderCount = 0
    var reservedFolderHidden = false
    var alternateFolderVisible = false
    var alternateFolderHidden = false
    var rootTaskIndexVisible = false
    var verifyProjectReadback = false
    var readbackMatches = true
    val attemptedFolderNames = mutableListOf<String>()
    var deleteCount = 0
    var regionId: String? = null
    var overwriteValue: String? = null
    var uploadedFileName: String? = null
    var downloadCount = 0

    val exchange = object : FileDataExchange {
        override suspend fun getFolderFiles(
            token: String,
            projectId: String,
            regionId: String,
            fileFullName: String?,
        ): Result<List<ProjectRemoteFile>> {
            folderQueryCount++
            if (verifyProjectReadback) {
                assertEquals("project-folder", regionId)
                assertEquals("project_index.json", fileFullName)
                return Result.success(listOf(ProjectRemoteFile(
                    id = "uploaded-id", fileFullName = "project_index.json", downloadUrl = DOWNLOAD_URL,
                    regionId = "project-folder",
                )))
            }
            check(shape == ResponseShape.LEGACY_STRING_ID && reservedFolderHidden)
            assertEquals(if (alternateFolderHidden) "project-folder" else "alternate-id", regionId)
            assertEquals("task_index.json", fileFullName)
            return Result.success(listOf(ProjectRemoteFile(
                id = "uploaded-id", fileFullName = "task_index.json", downloadUrl = DOWNLOAD_URL,
            )))
        }

        override suspend fun getProjectFileTree(
            token: String,
            projectId: String,
        ): Result<List<ProjectFileTreeNode>> = error("unused")

        override suspend fun getAllProjectFiles(
            token: String,
            projectId: String,
        ): Result<List<ProjectRemoteFile>> = error("unused")

        override suspend fun downloadFile(downloadUrl: String, targetFile: File): Result<Long> {
            downloadCount++
            check(verifyProjectReadback)
            val bytes = if (readbackMatches) uploadedBytes else "{}".toByteArray()
            targetFile.writeBytes(bytes)
            return Result.success(bytes.size.toLong())
        }
    }

    override suspend fun uploadFileToFolder(
        token: String,
        regionId: RequestBody,
        overwrite: RequestBody,
        file: MultipartBody.Part,
    ): ProjectFileMutationResponse {
        uploadCount++
        this.regionId = regionId.readUtf8()
        overwriteValue = overwrite.readUtf8()
        uploadedFileName = file.headers?.get("Content-Disposition")
            ?.substringAfter("filename=\"")?.substringBefore('"')
        val buffer = Buffer()
        file.body.writeTo(buffer)
        uploadedBytes = buffer.readByteArray()
        if (alternateFolderHidden && uploadedFileName == "task_index.json") rootTaskIndexVisible = true
        return when (shape) {
            ResponseShape.UPLOAD_FAILURE -> ProjectFileMutationResponse(code = 500, message = "upload failed")
            ResponseShape.MISSING_ID -> nestedResponse(id = null, url = DOWNLOAD_URL, overwritten = true)
            ResponseShape.MISSING_URL -> nestedResponse(id = "uploaded-id", url = null, overwritten = true)
            ResponseShape.MISSING_OVERWRITTEN -> nestedResponse(
                id = "uploaded-id", url = DOWNLOAD_URL, overwritten = null,
            )
            ResponseShape.NOT_OVERWRITTEN -> nestedResponse(
                id = "uploaded-id", url = DOWNLOAD_URL, overwritten = false,
            )
            ResponseShape.LEGACY_STRING_ID -> ProjectFileMutationResponse(
                code = 0,
                data = JsonPrimitive("uploaded-id"),
            )
            ResponseShape.TOP_LEVEL -> ProjectFileMutationResponse(
                code = 0,
                fileId = "uploaded-id",
                downloadUrl = DOWNLOAD_URL,
                isOverwritten = true,
            )
            ResponseShape.NESTED_RESULT -> ProjectFileMutationResponse(
                code = 0,
                result = uploadFields("uploaded-id", DOWNLOAD_URL, true),
            )
            else -> nestedResponse(id = "uploaded-id", url = DOWNLOAD_URL, overwritten = true)
        }
    }

    override suspend fun getAllFileDocumentTree(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse {
        documentTreeCount++
        assertEquals("project-folder", request.parentId)
        return ProjectFileTreeResponse(code = 0, data = buildList {
            if (rootTaskIndexVisible) add(
                ProjectFileTreeNode(
                    id = "uploaded-id", name = "task_index.json", parentId = "project-folder", type = 5,
                )
            )
            if (androidFolderVisible) add(
                ProjectFileTreeNode(id = "android-folder", name = "Android", parentId = "project-folder")
            )
            if (alternateFolderVisible) add(
                ProjectFileTreeNode(id = "alternate-id", name = "Android-project-folder", parentId = "project-folder")
            )
        })
    }

    override suspend fun addFileFolder(
        token: String,
        request: AddFileFolderRequest,
    ): ProjectFileMutationResponse {
        createFolderCount++
        assertEquals("project-folder", request.parentId)
        attemptedFolderNames += request.name
        if (reservedFolderHidden) {
            if (request.name == "Android" || alternateFolderHidden) {
                return ProjectFileMutationResponse(code = 400, message = "添加失败：文件夹已存在")
            }
            alternateFolderVisible = true
            return ProjectFileMutationResponse(code = 0, id = "alternate-id")
        }
        androidFolderVisible = true
        return if (concurrentFolderCreate) {
            ProjectFileMutationResponse(code = 400, message = "添加失败：文件夹已存在")
        } else {
            ProjectFileMutationResponse(code = 0, id = "android-folder")
        }
    }

    override suspend fun softDeleteFile(
        token: String,
        request: ProjectFileDeleteRequest,
    ): ProjectFileMutationResponse {
        deleteCount++
        error("覆盖上传不应软删除旧文件")
    }

    fun assertSingleOverwrite(expectedRegionId: String, expectedFileName: String, localFile: File) {
        assertEquals(1, uploadCount)
        assertEquals(expectedRegionId, regionId)
        assertEquals("true", overwriteValue)
        assertEquals(expectedFileName, uploadedFileName)
        assertArrayEquals(localFile.readBytes(), uploadedBytes)
        assertEquals(0, folderQueryCount)
        assertEquals(0, documentTreeCount)
        assertEquals(0, deleteCount)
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

    private fun nestedResponse(
        id: String?,
        url: String?,
        overwritten: Boolean?,
    ): ProjectFileMutationResponse = ProjectFileMutationResponse(
        code = 0,
        data = uploadFields(id, url, overwritten),
    )

    private fun uploadFields(id: String?, url: String?, overwritten: Boolean?): JsonObject {
        val fields = buildMap {
            id?.let { put("fileId", JsonPrimitive(it)) }
            url?.let { put("downloadUrl", JsonPrimitive(it)) }
            overwritten?.let { put("isOverwritten", JsonPrimitive(it)) }
        }
        return JsonObject(fields)
    }

    private fun RequestBody.readUtf8(): String = Buffer().also { writeTo(it) }.readUtf8()

    private companion object {
        const val DOWNLOAD_URL = "https://example.invalid/uploaded"
    }
}
