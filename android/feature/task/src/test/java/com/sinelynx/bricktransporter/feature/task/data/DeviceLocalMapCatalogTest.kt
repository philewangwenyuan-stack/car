package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.mqtt.client.LocalMapListReplyData
import com.sinelynx.bricktransporter.core.mqtt.client.LocalMapMetadataData
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceLocalMapCatalogTest {

    @Test
    fun `catalog mapping trims filters and deduplicates map ids`() {
        val reply = LocalMapListReplyData(
            maps = listOf(
                LocalMapMetadataData(mapId = " map_1 "),
                LocalMapMetadataData(mapId = ""),
                LocalMapMetadataData(mapId = "map_1"),
                LocalMapMetadataData(mapId = "map_2"),
            ),
        )

        assertEquals(setOf("map_1", "map_2"), reply.toDeviceLocalMapIds())
    }
}
