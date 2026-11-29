package com.sinelynx.bricktransporter.core.model.response.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AppUserInfoResponse(
    @SerialName("code") val code: Int = -1,
    @SerialName("msg") val message: String? = null,
    @SerialName("data") val data: AppUserInfoData? = null,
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
data class AppUserInfoData(
    @SerialName("user") val user: AppUserProfile? = null,
    @SerialName("roles") val roles: List<AppUserRole> = emptyList(),
)

@Serializable
data class AppUserProfile(
    @SerialName("id") val id: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("userName") val userName: String? = null,
    @SerialName("projectId") val projectId: String? = null,
)

@Serializable
data class AppUserRole(
    @SerialName("roleName") val roleName: String? = null,
)
