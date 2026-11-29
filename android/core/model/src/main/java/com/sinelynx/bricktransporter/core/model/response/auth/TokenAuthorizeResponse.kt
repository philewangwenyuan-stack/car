package com.sinelynx.bricktransporter.core.model.response.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class TokenAuthorizeResponse(
    @SerialName("code") val code: Int = -1,
    @SerialName("msg") val message: String? = null,
    @SerialName("response") val response: JsonElement? = null,
    @SerialName("reserved") val reserved: String? = null,
) {
    val isSucceeded: Boolean
        get() = code == SUCCESS_CODE || code == CCFLOW_SUCCESS_CODE

    private companion object {
        const val SUCCESS_CODE = 0
        const val CCFLOW_SUCCESS_CODE = 200
    }
}
