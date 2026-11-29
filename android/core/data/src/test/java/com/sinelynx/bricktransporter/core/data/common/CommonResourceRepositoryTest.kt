package com.sinelynx.bricktransporter.core.data.common

import com.sinelynx.bricktransporter.core.data.repository.CommonResourceRepository
import com.sinelynx.bricktransporter.core.model.entity.OssUpload
import com.sinelynx.bricktransporter.core.model.request.DictDataRequest
import com.sinelynx.bricktransporter.core.model.response.DictDataResponse
import com.sinelynx.bricktransporter.core.model.response.NetworkResponse
import com.sinelynx.bricktransporter.core.model.response.common.CommonResourceModel
import com.sinelynx.bricktransporter.core.model.response.common.CommonResourcePageData
import com.sinelynx.bricktransporter.core.model.response.common.CommonResourcePaging
import com.sinelynx.bricktransporter.core.network.datasource.common.CommonNetworkDataSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CommonResourceRepositoryTest {

    @Test
    fun `load elevators from first page and deduplicate by device code`() = runBlocking {
        val dataSource = RecordingCommonNetworkDataSource(
            pages = mapOf(
                1 to page(
                    hasNext = true,
                    items = listOf(resource("LIFT-001"), resource("")),
                ),
                2 to page(
                    hasNext = false,
                    items = listOf(resource("LIFT-001"), resource("LIFT-002")),
                ),
            ),
        )

        val result = CommonResourceRepository(dataSource).getElevators(
            projectId = PROJECT_ID,
            pageSize = 10,
        ).getOrThrow()

        assertEquals(listOf(1, 2), dataSource.requestedPageNumbers)
        assertEquals(listOf(PROJECT_ID, PROJECT_ID), dataSource.requestedProjectIds)
        assertEquals(listOf(listOf("elevator"), listOf("elevator")), dataSource.requestedTypes)
        assertEquals(listOf("LIFT-001", "LIFT-002"), result.map { it.deviceCode })
    }

    @Test
    fun `project elevator query includes simulator when platform is unavailable`() = runBlocking {
        val repository = CommonResourceRepository(RecordingCommonNetworkDataSource(emptyMap()))

        val result = repository.getElevators(
            projectId = PROJECT_ID,
            simulatedDeviceCodes = setOf("construction_elevator_proxy"),
        ).getOrThrow()

        assertEquals("construction_elevator_proxy", result.single().deviceCode)
        assertEquals("simulated", result.single().status)
    }

    private fun page(
        hasNext: Boolean,
        items: List<CommonResourceModel>,
    ): CommonResourcePaging = CommonResourcePaging(
        hasNext = hasNext,
        pageNumber = if (hasNext) 1 else 2,
        totalPage = 2,
        totalElements = items.size.toLong(),
        data = CommonResourcePageData(items = items, count = items.size),
    )

    private fun resource(deviceCode: String): CommonResourceModel = CommonResourceModel(
        deviceCode = deviceCode,
    )

    private companion object {
        const val PROJECT_ID = "232d2644-928b-67b4-8252-3a1b8a819ba2"
    }
}

private class RecordingCommonNetworkDataSource(
    private val pages: Map<Int, CommonResourcePaging>,
) : CommonNetworkDataSource {
    val requestedPageNumbers = mutableListOf<Int>()
    val requestedProjectIds = mutableListOf<String>()
    val requestedTypes = mutableListOf<List<String>>()

    override suspend fun getModelDevices(
        projectId: String,
        types: List<String>,
        pageNumber: Int,
        pageSize: Int,
    ): CommonResourcePaging {
        requestedProjectIds += projectId
        requestedPageNumbers += pageNumber
        requestedTypes += types
        return requireNotNull(pages[pageNumber]) { "Unexpected page: $pageNumber" }
    }

    override suspend fun uploadFile(): NetworkResponse<OssUpload> = unsupported()

    override suspend fun getParam(key: String): NetworkResponse<String> = unsupported()

    override suspend fun getEntityPathInfo(): NetworkResponse<Any> = unsupported()

    override suspend fun getDictData(request: DictDataRequest): NetworkResponse<DictDataResponse> =
        unsupported()

    private fun <T> unsupported(): T = error("Not used in this test")
}
