package com.sinelynx.bricktransporter.core.model.request.project

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 项目文件目录树查询参数。
 *
 * @property projectId 当前账号关联的项目 ID。
 */
@Serializable
data class ProjectFileTreeRequest(
    @SerialName("projectId")
    val projectId: String,
    /** 可选父目录 ID；GetAllFileDocumentTree 使用目录树接口返回的真实节点 ID。 */
    @SerialName("ParentId")
    val parentId: String? = null,
)

/**
 * 项目文件对象分页查询参数。
 *
 * 服务端接口名称虽然包含 Floder，但实际按项目分页返回文件对象，再由客户端结合目录树筛选。
 *
 * @property projectId 当前账号关联的项目 ID。
 * @property regionId 目标文件夹 ID；为空时兼容旧的项目级分页查询。
 * @property pageIndex 从 1 开始的页码。
 * @property pageSize 单页文件数量。
 * @property totalCount 平台分页兼容字段，首次请求固定为 0。
 * @property fileFullName 可选完整文件名过滤条件。
 */
@Serializable
data class ProjectFileListRequest(
    @SerialName("projectId")
    val projectId: String,
    /** 目标文件夹 ID；为空时兼容旧接口的项目级查询。 */
    @SerialName("regionId")
    val regionId: String? = null,
    @SerialName("pageIndex")
    val pageIndex: Int,
    @SerialName("pageSize")
    val pageSize: Int,
    @SerialName("totalCount")
    val totalCount: Int = 0,
    @SerialName("fileFullName")
    val fileFullName: String? = null,
)

/**
 * 文件服务器软删除请求。
 *
 * @property id 要停用的文件主记录 ID。
 */
@Serializable
data class ProjectFileDeleteRequest(
    @SerialName("id") val id: String,
)

/**
 * 创建文件夹请求参数。
 *
 * @property projectId 项目 ID。
 * @property parentId 父文件夹 ID。
 * @property name 文件夹名称。
 * @property code 文件夹编号，默认 null。
 * @property type 节点类型，3 表示文件夹。
 * @property orderNum 显示排序，默认 0。
 */
@Serializable
data class AddFileFolderRequest(
    @SerialName("projectId")
    val projectId: String,
    @SerialName("parentId")
    val parentId: String? = null,
    @SerialName("name")
    val name: String,
    @SerialName("code")
    val code: String? = null,
    @SerialName("type")
    val type: Int = 3,
    @SerialName("orderNum")
    val orderNum: Int = 0,
)
