package com.sinelynx.bricktransporter.core.model.response.project

import com.sinelynx.bricktransporter.core.model.entity.ProjectRegion
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ProjectTreeResponse(
    @SerialName("code") val code: Int = -1,
    @SerialName("msg") val message: String? = null,
    @SerialName("data") val data: List<ProjectRegion> = emptyList(),
    @SerialName("reserved") val reserved: String? = null,
) {
    val isSucceeded: Boolean
        get() = code == SUCCESS_CODE || code == CCFLOW_SUCCESS_CODE

    private companion object {
        const val SUCCESS_CODE = 0
        const val CCFLOW_SUCCESS_CODE = 200
    }
}
