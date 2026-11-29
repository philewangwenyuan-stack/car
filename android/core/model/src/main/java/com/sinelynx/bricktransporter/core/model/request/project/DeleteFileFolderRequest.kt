package com.sinelynx.bricktransporter.core.model.request.project

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 删除文件服务器文件夹请求。
 *
 * @property id 要删除的文件夹 ID (UUID)。
 */
@Serializable
data class DeleteFileFolderRequest(
    @SerialName("id") val id: String,
)
