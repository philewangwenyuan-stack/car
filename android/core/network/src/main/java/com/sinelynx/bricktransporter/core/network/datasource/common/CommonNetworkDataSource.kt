package com.sinelynx.bricktransporter.core.network.datasource.common

import com.sinelynx.bricktransporter.core.model.entity.OssUpload
import com.sinelynx.bricktransporter.core.model.request.DictDataRequest
import com.sinelynx.bricktransporter.core.model.response.DictDataResponse
import com.sinelynx.bricktransporter.core.model.response.NetworkResponse
import com.sinelynx.bricktransporter.core.model.response.common.CommonResourcePaging

/**
 * 通用基础数据源接口
 *
 * @author Dreamj
 */
interface CommonNetworkDataSource {

    suspend fun getModelDevices(
        projectId: String,
        types: List<String>,
        pageNumber: Int = 1,
        pageSize: Int = 100,
    ): CommonResourcePaging

    /**
     * 获取文件上传配置
     *
     * @return OSS上传配置响应
     * @author Dreamj
     */
    suspend fun uploadFile(): NetworkResponse<OssUpload>

    /**
     * 获取系统参数配置
     *
     * @param key 参数键
     * @return 参数值响应
     * @author Dreamj
     */
    suspend fun getParam(key: String): NetworkResponse<String>

    /**
     * 获取实体信息与路径
     *
     * @return 实体信息响应
     * @author Dreamj
     */
    suspend fun getEntityPathInfo(): NetworkResponse<Any>

    /**
     * 获取字典数据
     *
     * @param request 字典数据请求参数
     * @return 字典数据响应
     * @author Dreamj
     */
    suspend fun getDictData(request: DictDataRequest): NetworkResponse<DictDataResponse>
}
