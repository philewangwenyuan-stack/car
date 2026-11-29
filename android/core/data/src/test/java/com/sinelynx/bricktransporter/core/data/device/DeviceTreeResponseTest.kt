package com.sinelynx.bricktransporter.core.data.device

import com.sinelynx.bricktransporter.core.model.response.project.BRICK_FORKLIFT_DICT_VALUE
import com.sinelynx.bricktransporter.core.model.response.project.DeviceTreeNode
import com.sinelynx.bricktransporter.core.model.response.project.DeviceTreeResponse
import com.sinelynx.bricktransporter.core.model.response.project.containsDeviceType
import com.sinelynx.bricktransporter.core.model.response.project.findBrickForkliftDevices
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTreeResponseTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `deserialize real response shape and extract brick forklift device`() {
        val response = json.decodeFromString<DeviceTreeResponse>(
            """
            {
              "code": 0,
              "msg": "查询成功",
              "data": [{
                "id": "ab5ee434-9286-4004-9247-e8a7fe4daec4",
                "dictType": "device_type",
                "dictLabel": "建筑机器人",
                "dictValue": "buildRobot",
                "type": 0,
                "children": [{
                  "id": "68af3654-e5cb-4448-ed4c-3a22a53e79d5",
                  "dictType": "device_type",
                  "dictLabel": "叉砖车",
                  "dictValue": "brickForklift",
                  "type": 0,
                  "children": [{
                    "id": "c8185065-d5c7-9cdb-4761-3a22a54b41fe",
                    "parentId": "68af3654-e5cb-4448-ed4c-3a22a53e79d5",
                    "dictLabel": "叉砖车",
                    "deviceId": "TEST_BRICK_FORKLIFT_001",
                    "orderNum": 120,
                    "state": false,
                    "type": 1
                  }]
                }]
              }],
              "reserved": null
            }
            """.trimIndent(),
        )

        assertTrue(response.isSucceeded)
        assertTrue(response.data.containsDeviceType(BRICK_FORKLIFT_DICT_VALUE))
        val devices = response.data.findBrickForkliftDevices()
        assertEquals(1, devices.size)
        assertEquals("TEST_BRICK_FORKLIFT_001", devices.single().deviceId)
    }

    @Test
    fun `filter uses dict value and excludes invalid unrelated and duplicate devices`() {
        val duplicate = device("device-1", "forklift-1")
        val roots = listOf(
            typeNode(
                value = BRICK_FORKLIFT_DICT_VALUE,
                label = "名称可以变化",
                children = listOf(
                    duplicate,
                    duplicate.copy(id = "device-1-copy"),
                    device("", "blank-device"),
                    typeNode(
                        value = "nestedGroup",
                        children = listOf(device("device-2", "forklift-2")),
                    ),
                ),
            ),
            typeNode(
                value = "GrindRobot",
                children = listOf(device("grinder-1", "grinder")),
            ),
        )

        val devices = roots.findBrickForkliftDevices()

        assertEquals(listOf("device-1", "device-2"), devices.mapNotNull { it.deviceId })
        assertFalse(devices.any { it.id == "grinder" })
    }

    @Test
    fun `missing type returns empty list`() {
        val roots = listOf(typeNode(value = "other"))

        assertFalse(roots.containsDeviceType(BRICK_FORKLIFT_DICT_VALUE))
        assertTrue(roots.findBrickForkliftDevices().isEmpty())
    }

    private fun typeNode(
        value: String,
        label: String = value,
        children: List<DeviceTreeNode> = emptyList(),
    ) = DeviceTreeNode(
        id = "type-$value",
        dictType = "device_type",
        dictLabel = label,
        dictValue = value,
        type = 0,
        children = children,
    )

    private fun device(deviceId: String, id: String) = DeviceTreeNode(
        id = id,
        dictLabel = id,
        deviceId = deviceId,
        type = 1,
    )
}
