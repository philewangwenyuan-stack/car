package com.sinelynx.bricktransporter.core.model.response.common

import kotlinx.serialization.Serializable

/** 公共资源分页查询响应。 */
@Serializable
data class CommonResourcePaging(
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val pageNumber: Int = 1,
    val pageSize: Int = 100,
    val totalPage: Int = 0,
    val totalElements: Long = 0L,
    val data: CommonResourcePageData = CommonResourcePageData(),
)

/** 公共资源分页数据。 */
@Serializable
data class CommonResourcePageData(
    val items: List<CommonResourceModel> = emptyList(),
    val count: Int = 0,
)

/** 数字建造平台中按模型注册表类型查询到的项目设备。 */
@Serializable
data class CommonResourceModel(
    val id: String? = null,
    val deviceCode: String = "",
    val projectId: String? = null,
    val modelRegistryId: String? = null,
    val status: String? = null,
    val currentUserDeviceCode: String? = null,
    val useStartAt: Long? = null,
    val createAt: Long? = null,
    val updateAt: Long? = null,
)
