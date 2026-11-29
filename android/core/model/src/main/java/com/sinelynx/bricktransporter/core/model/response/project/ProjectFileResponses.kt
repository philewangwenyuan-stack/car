package com.sinelynx.bricktransporter.core.model.response.project

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * 项目文件目录树响应。
 *
 * @property code 业务状态码，0 表示成功。
 * @property message 服务端提示信息。
 * @property data 项目全部根目录节点。
 */
@Serializable
data class ProjectFileTreeResponse(
    @SerialName("code")
    val code: Int = -1,
    @SerialName("msg")
    val message: String? = null,
    @SerialName("data")
    val data: List<ProjectFileTreeNode> = emptyList(),
) {
    val isSucceeded: Boolean
        get() = code == 0 || code == 200
}

/**
 * 文件服务器目录树节点。
 *
 * @property projectId 节点所属项目 ID；文件叶子节点可能为空。
 * @property orderNum 同级显示顺序。
 * @property parentId 父目录节点 ID。
 * @property name 文件或目录名称。
 * @property title 服务端展示标题。
 * @property key 目录树节点键，当前服务端与 id 相同。
 * @property type 服务端节点类型；目录通常为 3。
 * @property disabled 节点是否禁止选择。
 * @property fileFolderType 0 表示目录，1 表示文件。
 * @property filePath 文件在服务器的内部路径，目录节点为空。
 * @property children 子节点；服务端可能返回 null。
 * @property id 目录树节点 ID，也是关联文件对象所使用的 ID。
 */
@Serializable
data class ProjectFileTreeNode(
    @SerialName("projectId")
    val projectId: String? = null,
    @SerialName("orderNum")
    val orderNum: Int = 0,
    @SerialName("parentId")
    val parentId: String? = null,
    @SerialName("name")
    val name: String = "",
    @SerialName("title")
    val title: String = "",
    @SerialName("key")
    val key: String = "",
    @SerialName("type")
    val type: Int? = null,
    @SerialName("disabled")
    val disabled: Boolean = false,
    @SerialName("fileFloderType")
    val fileFolderType: Int = 0,
    @SerialName("filePath")
    val filePath: String? = null,
    @SerialName("children")
    val children: List<ProjectFileTreeNode>? = null,
    @SerialName("id")
    val id: String = "",
) {
    /** 兼容旧目录树的 fileFloderType 与文档树的 type 字段。 */
    val isFileNode: Boolean
        get() = fileFolderType == FILE_FOLDER_TYPE_FILE || type == DOCUMENT_TREE_TYPE_FILE

    /** 未被识别为文件的节点按目录处理，兼容旧接口未返回 type 的情况。 */
    val isDirectoryNode: Boolean
        get() = !isFileNode

    private companion object {
        const val FILE_FOLDER_TYPE_FILE = 1
        const val DOCUMENT_TREE_TYPE_FILE = 5
    }
}

/**
 * 项目文件对象分页响应。
 *
 * @property code 业务状态码，0 表示成功。
 * @property message 服务端提示信息。
 * @property data 当前页文件数据。
 */
@Serializable
data class ProjectFileListResponse(
    @SerialName("code")
    val code: Int = -1,
    @SerialName("msg")
    val message: String? = null,
    @SerialName("data")
    val data: ProjectFilePage? = null,
) {
    val isSucceeded: Boolean
        get() = code == 0 || code == 200
}

/**
 * 项目文件对象分页数据。
 *
 * @property dataList 当前页文件对象。
 * @property totalRows 项目文件总数。
 */
@Serializable
data class ProjectFilePage(
    @SerialName("dataList")
    val dataList: List<ProjectRemoteFile> = emptyList(),
    @SerialName("totalRows")
    val totalRows: Int = 0,
)

/**
 * 文件服务器中的真实文件对象。
 *
 * @property id 文件 ID，用于与目录树叶子节点关联。
 * @property projectId 文件所属项目 ID。
 * @property fileFullName 完整文件名。
 * @property fileName 文件名。
 * @property fileType 服务端文件类型。
 * @property filePath 服务端内部文件路径。
 * @property downloadUrl 可直接下载文件内容的 URL。
 * @property regionId 文件所在目录节点 ID。
 * @property parentId 服务端兼容字段，当前响应可能为空。
 * @property creationTime 文件创建时间文本。
 * @property lastModificationTime 文件最后修改时间文本。
 */
@Serializable
data class ProjectRemoteFile(
    @SerialName("id")
    val id: String = "",
    @SerialName("projectId")
    val projectId: String? = null,
    @SerialName("fileFullName")
    val fileFullName: String? = null,
    @SerialName("fileName")
    val fileName: String = "",
    @SerialName("fileType")
    val fileType: Int? = null,
    @SerialName("filePath")
    val filePath: String? = null,
    @SerialName("downloadUrl")
    val downloadUrl: String? = null,
    @SerialName("regionId")
    val regionId: String? = null,
    @SerialName("parentId")
    val parentId: String? = null,
    @SerialName("creationTime")
    val creationTime: String? = null,
    @SerialName("lastModificationTime")
    val lastModificationTime: String? = null,
)

/**
 * 文件上传或软删除接口的宽松响应模型。
 *
 * @property code 平台业务码，当前环境可能使用 0 或 200 表示成功。
 * @property message 平台提示。
 * @property data 上传接口常用的文件 ID 字段。
 * @property result 部分部署环境使用的备用文件 ID 字段。
 * @property success 可选成功标记。
 * @property id 上传结果直接位于响应顶层时的文件 ID。
 * @property fileId 顶层文件 ID 的兼容字段。
 * @property downloadUrl 覆盖上传后文件的直接下载地址。
 * @property isOverwritten 服务端是否按覆盖模式完成上传。
 */
@Serializable
data class ProjectFileMutationResponse(
    @SerialName("code") val code: Int = -1,
    @SerialName("msg") val message: String? = null,
    @SerialName("data") val data: JsonElement? = null,
    @SerialName("result") val result: JsonElement? = null,
    @SerialName("success") val success: Boolean? = null,
    /** 兼容上传结果直接放在响应顶层的文件 ID。 */
    @SerialName("id") val id: String? = null,
    /** 兼容部分部署使用的顶层 fileId 字段。 */
    @SerialName("fileId") val fileId: String? = null,
    /** 覆盖上传后文件的直接下载地址。 */
    @SerialName("downloadUrl") val downloadUrl: String? = null,
    /** 兼容上传结果直接放在响应顶层的覆盖标记。 */
    @SerialName("isOverwritten") val isOverwritten: Boolean? = null,
) {
    /** HTTP 已成功后，进一步判断平台业务是否成功。 */
    val isSucceeded: Boolean get() = (code == 0 || code == 200) && success != false
}
