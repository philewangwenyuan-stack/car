package com.sinelynx.bricktransporter.core.model.response.project

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class NetworkMapItem(
    @SerialName("MapId") val mapId: String,
    @SerialName("Name") val name: String,
    @SerialName("SizeBytes") val sizeBytes: Long = 0L,
    @SerialName("CreatedAt") val createdAt: String = "",
    @SerialName("TotalWorkAreaM2") val totalWorkAreaM2: Float = 0f,
    @SerialName("EstimatedTimeS") val estimatedTimeS: Float = 0f,
    @SerialName("Base64Image") val base64Image: String = "",
    @SerialName("SaveAt") val saveAt: Long = 0L,
)

@Serializable
data class MapListResponse(
    @SerialName("code") val code: Int = -1,
    @SerialName("msg") val message: String? = null,
    @SerialName("data") val data: List<NetworkMapItem> = emptyList(),
) {
    val isSucceeded: Boolean
        get() = code == SUCCESS_CODE || code == CCFLOW_SUCCESS_CODE

    private companion object {
        const val SUCCESS_CODE = 0
        const val CCFLOW_SUCCESS_CODE = 200
    }
}
