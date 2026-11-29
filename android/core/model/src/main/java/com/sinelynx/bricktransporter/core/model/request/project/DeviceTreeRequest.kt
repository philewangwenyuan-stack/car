package com.sinelynx.bricktransporter.core.model.request.project

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 项目设备树查询参数。
 *
 * 当前客户端始终查询项目完整设备树，再根据设备类型字典编码在本地过滤。
 *
 * @property projectId 当前账号关联的项目 ID。
 * @property deviceName 可选设备名称过滤条件。
 * @property deviceId 可选设备编号过滤条件。
 * @property deviceType 可选设备类型过滤条件。
 * @property cadCode 可选 CAD 编号过滤条件。
 * @property belongWorkSiteId 可选所在空间过滤条件。
 */
@Serializable
data class DeviceTreeRequest(
    @SerialName("projectId")
    val projectId: String,
    @SerialName("deviceName")
    val deviceName: String = "",
    @SerialName("deviceId")
    val deviceId: String = "",
    @SerialName("deviceType")
    val deviceType: String = "",
    @SerialName("cadCode")
    val cadCode: String = "",
    @SerialName("belongWorkSiteId")
    val belongWorkSiteId: String = "",
)
