package com.sinelynx.bricktransporter.core.model.request.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class LoginRequest(
    @SerialName("userName") val userName: String,
    @SerialName("password") val password: String,
    @SerialName("uuid") val uuid: String = "",
    @SerialName("code") val code: String = "",
)
