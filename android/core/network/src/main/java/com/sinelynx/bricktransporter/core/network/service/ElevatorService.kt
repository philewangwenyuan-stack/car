package com.sinelynx.bricktransporter.core.network.service

import com.sinelynx.bricktransporter.core.model.response.common.CommonResourcePaging
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Query
import retrofit2.http.Url

/**
 * 电梯云接口。
 *
 * 电梯云使用独立域名。当前接口数量较少，因此复用应用的 Retrofit，
 * 通过绝对 URL 访问，认证信息由公共拦截器统一添加。
 */
interface ElevatorService {

    /** 按项目和模型注册表类型分页查询设备。 */
    @POST
    suspend fun getModelDevices(
        @Url url: String,
        @Body types: List<String>,
        @Query("pageNumber") pageNumber: Int = 1,
        @Query("pageSize") pageSize: Int = 100,
    ): CommonResourcePaging
}
