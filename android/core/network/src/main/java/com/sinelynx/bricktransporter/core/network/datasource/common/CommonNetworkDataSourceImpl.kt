package com.sinelynx.bricktransporter.core.network.datasource.common

import com.sinelynx.bricktransporter.core.model.entity.OssUpload
import com.sinelynx.bricktransporter.core.model.request.DictDataRequest
import com.sinelynx.bricktransporter.core.model.response.DictDataResponse
import com.sinelynx.bricktransporter.core.model.response.NetworkResponse
import com.sinelynx.bricktransporter.core.model.response.common.CommonResourcePaging
import com.sinelynx.bricktransporter.core.network.BuildConfig
import com.sinelynx.bricktransporter.core.network.base.BaseNetworkDataSource
import com.sinelynx.bricktransporter.core.network.service.CommonService
import com.sinelynx.bricktransporter.core.network.service.ElevatorService
import javax.inject.Inject

/**
 * 通用基础数据源实现类
 * 负责处理所有基础通用功能的网络请求
 *
 * @param commonService 通用基础服务接口，用于发起实际的网络请求
 * @author Dreamj
 */
class CommonNetworkDataSourceImpl @Inject constructor(
    private val commonService: CommonService,
    private val elevatorService: ElevatorService,
) : BaseNetworkDataSource(), CommonNetworkDataSource {

    override suspend fun getModelDevices(
        projectId: String,
        types: List<String>,
        pageNumber: Int,
        pageSize: Int,
    ): CommonResourcePaging {
        return elevatorService.getModelDevices(
            url = "${BuildConfig.ELEVATOR_BASE_URL.ensureTrailingSlash()}bimserver/map/v3/" +
                "modelDevices/projects/$projectId/page",
            types = types,
            pageNumber = pageNumber,
            pageSize = pageSize,
        )
    }

    /**
     * 上传文件
     *
     * @return OSS上传配置信息
     * @author Dreamj
     */
    override suspend fun uploadFile(): NetworkResponse<OssUpload> {
        return commonService.uploadFile()
    }

    /**
     * 获取系统参数配置
     *
     * @param key 参数键
     * @return 参数配置响应数据
     * @author Dreamj
     */
    override suspend fun getParam(key: String): NetworkResponse<String> {
        return commonService.getParam(key)
    }

    /**
     * 获取实体信息与路径
     *
     * @return 实体信息与路径响应数据
     * @author Dreamj
     */
    override suspend fun getEntityPathInfo(): NetworkResponse<Any> {
        return commonService.getEntityPathInfo()
    }

    /**
     * 获取字典数据
     *
     * @param request 请求参数，包含字典类型等
     * @return 字典数据响应数据
     * @author Dreamj
     */
    override suspend fun getDictData(request: DictDataRequest): NetworkResponse<DictDataResponse> {
        return commonService.getDictData(request)
    }

    private fun String.ensureTrailingSlash(): String = if (endsWith('/')) this else "$this/"
}
