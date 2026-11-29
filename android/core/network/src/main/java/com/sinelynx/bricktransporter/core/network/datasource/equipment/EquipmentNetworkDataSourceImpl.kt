package com.sinelynx.bricktransporter.core.network.datasource.equipment

import com.sinelynx.bricktransporter.core.model.request.equipment.EquipmentCreateRequest
import com.sinelynx.bricktransporter.core.model.response.UserApiResponse
import com.sinelynx.bricktransporter.core.model.response.equipment.EquipmentLogUploadResult
import com.sinelynx.bricktransporter.core.network.base.BaseNetworkDataSource
import com.sinelynx.bricktransporter.core.network.service.EquipmentService
import jakarta.inject.Inject
import okhttp3.MultipartBody
import okhttp3.RequestBody

class EquipmentNetworkDataSourceImpl @Inject constructor(
    private val equipmentService: EquipmentService,
) : BaseNetworkDataSource(), EquipmentNetworkDataSource {

    override suspend fun uploadEquipmentLog(
        equipmentSn: RequestBody,
        softwareVersion: RequestBody?,
        filePart: MultipartBody.Part,
    ): UserApiResponse<EquipmentLogUploadResult> {
        return equipmentService.uploadEquipmentLog(equipmentSn, softwareVersion, filePart)
    }

    override suspend fun createEquipmentDevice(request: EquipmentCreateRequest): UserApiResponse<Unit> {
        return equipmentService.createEquipmentDevice(request)
    }
}
