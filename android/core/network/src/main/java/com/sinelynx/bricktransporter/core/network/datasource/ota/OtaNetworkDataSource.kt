package com.sinelynx.bricktransporter.core.network.datasource.ota

import com.sinelynx.bricktransporter.core.model.request.ota.OtaUpgradeCheckRequest
import com.sinelynx.bricktransporter.core.model.request.ota.OtaUpgradeLogRequest
import com.sinelynx.bricktransporter.core.model.response.UserApiResponse
import com.sinelynx.bricktransporter.core.model.response.ota.OtaUpgradeInfo
import com.sinelynx.bricktransporter.core.network.datasource.base.NetworkDataSource

interface OtaNetworkDataSource : NetworkDataSource {
    suspend fun checkUpgrade(request: OtaUpgradeCheckRequest): UserApiResponse<List<OtaUpgradeInfo>>
    suspend fun reportUpgradeLog(request: OtaUpgradeLogRequest): UserApiResponse<Unit>
}
