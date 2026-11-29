package com.sinelynx.bricktransporter.core.data.filedata

import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileListRequest
import com.sinelynx.bricktransporter.core.model.request.project.ProjectFileTreeRequest
import com.sinelynx.bricktransporter.core.model.response.project.MapListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileListResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFilePage
import com.sinelynx.bricktransporter.core.model.response.project.ProjectFileTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.ProjectRemoteFile
import com.sinelynx.bricktransporter.core.model.response.project.ProjectTreeResponse
import com.sinelynx.bricktransporter.core.network.datasource.project.ProjectNetworkDataSource
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileDataExchangeImplTest {
    @Test
    fun getAllProjectFiles_readsSinglePageWhenTotalFitsPageSize() = runBlocking {
        val sourceFiles = (1..205).map { index ->
            ProjectRemoteFile(
                id = "file-$index",
                projectId = "project",
                fileName = "file-$index.dat",
                downloadUrl = "http://files.example/file-$index.dat",
            )
        }
        val networkDataSource = PagingProjectNetworkDataSource(sourceFiles)
        val exchange = FileDataExchangeImpl(networkDataSource, OkHttpClient())

        val result = exchange.getAllProjectFiles("token", "project")

        assertTrue(result.isSuccess)
        assertEquals(205, result.getOrThrow().size)
        assertEquals(listOf(1), networkDataSource.requestedPages)
        assertTrue(networkDataSource.requests.all { it.pageSize == 1_000 })
    }

    @Test
    fun getAllProjectFiles_readsEveryPageUntilTotalRows() = runBlocking {
        val sourceFiles = (1..2_005).map { index ->
            ProjectRemoteFile(
                id = "file-$index",
                projectId = "project",
                fileName = "file-$index.dat",
                downloadUrl = "http://files.example/file-$index.dat",
            )
        }
        val networkDataSource = PagingProjectNetworkDataSource(sourceFiles)
        val exchange = FileDataExchangeImpl(networkDataSource, OkHttpClient())

        val result = exchange.getAllProjectFiles("token", "project")

        assertTrue(result.isSuccess)
        assertEquals(2_005, result.getOrThrow().size)
        assertEquals(listOf(1, 2, 3), networkDataSource.requestedPages)
        assertTrue(networkDataSource.requests.all { it.pageSize == 1_000 })
    }
}

/** 仅用于验证分页聚合行为的项目网络数据源。 */
private class PagingProjectNetworkDataSource(
    private val files: List<ProjectRemoteFile>,
) : ProjectNetworkDataSource {
    val requests = mutableListOf<ProjectFileListRequest>()
    val requestedPages: List<Int>
        get() = requests.map(ProjectFileListRequest::pageIndex)

    override suspend fun getFileListByFolder(
        token: String,
        request: ProjectFileListRequest,
    ): ProjectFileListResponse {
        requests += request
        val fromIndex = (request.pageIndex - 1) * request.pageSize
        val pageFiles = files.drop(fromIndex).take(request.pageSize)
        return ProjectFileListResponse(
            code = 0,
            data = ProjectFilePage(dataList = pageFiles, totalRows = files.size),
        )
    }

    override suspend fun getAllFileFolderTreeList(
        token: String,
        request: ProjectFileTreeRequest,
    ): ProjectFileTreeResponse = ProjectFileTreeResponse(code = 0)

    override suspend fun getRegionTree(token: String, projectId: String): ProjectTreeResponse =
        error("本测试不会调用项目区域树")

    override suspend fun getMapList(token: String, projectId: String): MapListResponse =
        error("本测试不会调用旧地图列表")
}
