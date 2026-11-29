package com.sinelynx.bricktransporter.core.data.repository

import com.sinelynx.bricktransporter.core.model.response.common.CommonResourceModel
import com.sinelynx.bricktransporter.core.network.datasource.common.CommonNetworkDataSource
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CommonResourceRepository @Inject constructor(
    private val commonNetworkDataSource: CommonNetworkDataSource,
) {
    /** 查询当前项目的全部电梯设备，并按设备编码去重。 */
    suspend fun getElevators(
        projectId: String,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        simulatedDeviceCodes: Set<String> = emptySet(),
    ): Result<List<CommonResourceModel>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(projectId.isNotBlank()) { "projectId must not be blank" }
                require(pageSize > 0) { "pageSize must be greater than 0" }
                val simulated = simulatedDeviceCodes.filter(String::isNotBlank).map { code ->
                    CommonResourceModel(deviceCode = code, projectId = projectId, status = "simulated")
                }
                val platform = runCatching { getPlatformElevators(projectId, pageSize) }
                    .getOrElse { error ->
                        if (error is kotlinx.coroutines.CancellationException || simulated.isEmpty()) throw error
                        emptyList()
                    }
                (simulated + platform)
                    .filter { it.deviceCode.isNotBlank() }
                    .distinctBy(CommonResourceModel::deviceCode)
            }
        }

    private suspend fun getPlatformElevators(projectId: String, pageSize: Int): List<CommonResourceModel> {
        val resources = mutableListOf<CommonResourceModel>()
        var pageNumber = FIRST_PAGE_NUMBER
        do {
            val page = commonNetworkDataSource.getModelDevices(
                projectId = projectId,
                types = listOf(ELEVATOR_MODEL_REGISTRY_TYPE),
                pageNumber = pageNumber,
                pageSize = pageSize,
            )
            resources += page.data.items
            pageNumber++
        } while (page.hasNext)
        return resources
    }

    private companion object {
        const val ELEVATOR_MODEL_REGISTRY_TYPE = "elevator"
        const val DEFAULT_PAGE_SIZE = 100
        const val FIRST_PAGE_NUMBER = 1
    }
}
