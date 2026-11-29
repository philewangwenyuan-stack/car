package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.mqtt.client.DeviceBatchException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceBatchExecutionTest {
    @Test
    fun executesEveryDeviceAndReportsExactFailures() = runBlocking {
        val invoked = ConcurrentHashMap.newKeySet<String>()

        val result = executeDeviceBatch(setOf("DEVICE_A", "DEVICE_B", "DEVICE_C")) { deviceId ->
            invoked += deviceId
            if (deviceId == "DEVICE_B") error("offline")
        }

        assertEquals(setOf("DEVICE_A", "DEVICE_B", "DEVICE_C"), invoked)
        val error = result.exceptionOrNull()
        assertTrue(error is DeviceBatchException)
        assertEquals(setOf("DEVICE_B"), (error as DeviceBatchException).failures.keys)
    }

    @Test
    fun rejectsEmptyDeviceSet() = runBlocking {
        val result = executeDeviceBatch(emptySet()) { }

        assertTrue(result.isFailure)
    }

    @Test
    fun passesEachDeviceItsAssignedFloorAndReportsExactFailures() = runBlocking {
        val invoked = ConcurrentHashMap<String, Pair<String, String>>()
        val assignments = mapOf(
            "DEVICE_A" to "FLOOR_1",
            "DEVICE_B" to "FLOOR_2",
        )

        val result = executeDeviceFloorAssignments(assignments) { deviceId, mapId, floorId ->
            invoked[deviceId] = mapId to floorId
            if (deviceId == "DEVICE_B") error("offline")
        }

        assertEquals(
            assignments.mapValues { (_, floorId) -> "" to floorId },
            invoked,
        )
        val error = result.exceptionOrNull()
        assertTrue(error is DeviceBatchException)
        assertEquals(setOf("DEVICE_B"), (error as DeviceBatchException).failures.keys)
    }
}
