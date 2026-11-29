package com.sinelynx.bricktransporter.core.network.service

import com.sinelynx.bricktransporter.core.model.request.ota.OtaUpgradeLogRequest
import com.sinelynx.bricktransporter.core.model.response.UserApiResponse
import com.sinelynx.bricktransporter.core.model.response.ota.OtaUpgradeInfo
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

interface OtaService {

    @GET("api/0.4/ota/upgrade/check")
    suspend fun checkUpgrade(
        @Query("equipmentSN") equipmentSN: String,
        @Query("firmwareTypeCode") firmwareTypeCode: String,
        @Query("currentVersionCode") currentVersionCode: Int? = null,
    ): UserApiResponse<List<OtaUpgradeInfo>>

    @POST("api/0.4/ota/upgrade/log")
    suspend fun reportUpgradeLog(@Body request: OtaUpgradeLogRequest): UserApiResponse<Unit>
}
