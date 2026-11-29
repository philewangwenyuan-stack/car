package com.sinelynx.bricktransporter.core.model.response.project

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 叉砖车设备类型的稳定字典编码。 */
const val BRICK_FORKLIFT_DICT_VALUE = "brickForklift"

/**
 * 项目设备树响应。
 *
 * @property data 服务端返回的设备分类树；真实字段名为 data。
 */
@Serializable
data class DeviceTreeResponse(
    @SerialName("code")
    val code: Int = -1,
    @SerialName("msg")
    val message: String? = null,
    @SerialName("data")
    val data: List<DeviceTreeNode> = emptyList(),
    @SerialName("reserved")
    val reserved: String? = null,
) {
    val isSucceeded: Boolean
        get() = code == 0 || code == 200
}

/** 设备分类或设备实例节点。type 为 0 时表示类型，为 1 时表示设备实例。 */
@Serializable
data class DeviceTreeNode(
    @SerialName("id")
    val id: String = "",
    @SerialName("thirdId")
    val thirdId: String? = null,
    @SerialName("creationTime")
    val creationTime: String? = null,
    @SerialName("creatorId")
    val creatorId: String? = null,
    @SerialName("remark")
    val remark: String? = null,
    @SerialName("parentId")
    val parentId: String? = null,
    @SerialName("parentName")
    val parentName: String? = null,
    @SerialName("listClass")
    val listClass: String? = null,
    @SerialName("cssClass")
    val cssClass: String? = null,
    @SerialName("dictType")
    val dictType: String? = null,
    @SerialName("dictLabel")
    val dictLabel: String = "",
    @SerialName("dictValue")
    val dictValue: String = "",
    @SerialName("isDefault")
    val isDefault: Boolean = false,
    @SerialName("orderNum")
    val orderNum: Int = 0,
    @SerialName("state")
    val state: Boolean = false,
    @SerialName("type")
    val type: Int = 0,
    @SerialName("applicationMode")
    val applicationMode: String? = null,
    @SerialName("ancillaryEquipment")
    val ancillaryEquipment: String? = null,
    @SerialName("relateMasterEquipment")
    val relateMasterEquipment: String? = null,
    @SerialName("fileModel")
    val fileModel: String? = null,
    @SerialName("fileUrn")
    val fileUrn: String? = null,
    @SerialName("objectKey")
    val objectKey: String? = null,
    @SerialName("jobType")
    val jobType: String? = null,
    @SerialName("externalId")
    val externalId: String? = null,
    @SerialName("deviceId")
    val deviceId: String? = null,
    @SerialName("cadCode")
    val cadCode: String? = null,
    @SerialName("children")
    val children: List<DeviceTreeNode>? = null,
)

/** 判断设备树是否包含指定稳定字典编码的设备类型节点。 */
fun List<DeviceTreeNode>.containsDeviceType(dictValue: String): Boolean =
    any { node ->
        node.isDeviceType(dictValue) || node.children.orEmpty().containsDeviceType(dictValue)
    }

/**
 * 提取指定设备类型节点下的全部有效设备实例，并按 deviceId 去重。
 *
 * 类型节点允许位于树中任意层级；设备实例允许继续嵌套在类型节点的后代中。
 */
fun List<DeviceTreeNode>.findDevicesByType(dictValue: String): List<DeviceTreeNode> {
    val devices = mutableListOf<DeviceTreeNode>()
    forEach { node -> node.collectDevicesForType(dictValue, devices) }
    return devices.distinctBy { it.deviceId }
}

/** 提取叉砖车类型下的全部有效设备实例。 */
fun List<DeviceTreeNode>.findBrickForkliftDevices(): List<DeviceTreeNode> =
    findDevicesByType(BRICK_FORKLIFT_DICT_VALUE)

private fun DeviceTreeNode.isDeviceType(expectedValue: String): Boolean =
    type == 0 && dictType == "device_type" && dictValue == expectedValue

private fun DeviceTreeNode.collectDevicesForType(
    expectedValue: String,
    destination: MutableList<DeviceTreeNode>,
) {
    if (isDeviceType(expectedValue)) {
        children.orEmpty().forEach { it.collectDeviceDescendants(destination) }
    } else {
        children.orEmpty().forEach { it.collectDevicesForType(expectedValue, destination) }
    }
}

private fun DeviceTreeNode.collectDeviceDescendants(
    destination: MutableList<DeviceTreeNode>,
) {
    if (type == 1 && !deviceId.isNullOrBlank()) {
        destination += this
    }
    children.orEmpty().forEach { it.collectDeviceDescendants(destination) }
}
