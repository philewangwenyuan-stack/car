package com.sinelynx.bricktransporter.core.model.request.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class GetAppUserInfoRequest(
    @SerialName("projectId") val projectId: String = "",
)
