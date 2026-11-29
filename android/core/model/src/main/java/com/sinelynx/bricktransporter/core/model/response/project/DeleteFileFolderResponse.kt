package com.sinelynx.bricktransporter.core.model.response.project

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonPrimitive

/**
 * 删除文件服务器文件夹响应。
 *
 * @property code 业务码，可能为数字或字符串（如 "Sucess", "CCFLowSucess", "0", 200）。
 * @property message 服务端提示。
 * @property response 删除是否成功标志。
 * @property reserved 保留字。
 */
@Serializable
data class DeleteFileFolderResponse(
    @SerialName("code") val code: JsonElement? = null,
    @SerialName("msg") val message: String? = null,
    @SerialName("response") val response: Boolean? = null,
    @SerialName("reserved") val reserved: String? = null,
) {
    /** HTTP 请求成功后，进一步判断业务层文件夹删除是否成功。 */
    val isSucceeded: Boolean
        get() {
            if (response == true) return true
            val codeContent = runCatching { code?.jsonPrimitive?.content }.getOrNull()?.trim() ?: return false
            return codeContent.equals("Sucess", ignoreCase = true) ||
                    codeContent.equals("CCFLowSucess", ignoreCase = true) ||
                    codeContent == "0" ||
                    codeContent == "200"
        }
}
