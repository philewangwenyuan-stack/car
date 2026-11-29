package com.sinelynx.bricktransporter.core.model.response.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AppLoginResponse(
    @SerialName("code") val code: Int = -1,
    @SerialName("msg") val message: String? = null,
    @SerialName("data") val data: AppLoginData? = null,
    @SerialName("reserved") val reserved: String? = null,
) {
    val isSucceeded: Boolean
        get() = code == SUCCESS_CODE || code == CCFLOW_SUCCESS_CODE

    private companion object {
        const val SUCCESS_CODE = 0
        const val CCFLOW_SUCCESS_CODE = 200
    }
}

@Serializable
data class AppLoginData(
    @SerialName("token") val token: String? = null,
)
