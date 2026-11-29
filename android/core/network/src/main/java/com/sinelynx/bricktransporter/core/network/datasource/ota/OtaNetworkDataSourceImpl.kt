package com.sinelynx.bricktransporter.core.network.datasource.ota

import com.sinelynx.bricktransporter.core.model.request.ota.OtaUpgradeCheckRequest
import com.sinelynx.bricktransporter.core.model.request.ota.OtaUpgradeLogRequest
import com.sinelynx.bricktransporter.core.model.response.UserApiResponse
import com.sinelynx.bricktransporter.core.model.response.ota.OtaUpgradeInfo
import com.sinelynx.bricktransporter.core.network.base.BaseNetworkDataSource
import com.sinelynx.bricktransporter.core.network.service.OtaService
import jakarta.inject.Inject

class OtaNetworkDataSourceImpl @Inject constructor(
    private val otaService: OtaService,
) : BaseNetworkDataSource(), OtaNetworkDataSource {

    override suspend fun checkUpgrade(request: OtaUpgradeCheckRequest): UserApiResponse<List<OtaUpgradeInfo>> {
        return otaService.checkUpgrade(
            equipmentSN = request.equipmentSN,
            firmwareTypeCode = request.firmwareTypeCode,
            currentVersionCode = request.currentVersionCode
        )
    }

    override suspend fun reportUpgradeLog(request: OtaUpgradeLogRequest): UserApiResponse<Unit> {
        return otaService.reportUpgradeLog(request)
    }
}
