package com.sinelynx.bricktransporter.feature.task.viewmodel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceFloorTaskSynchronizationTest {
    @Test
    fun startsTaskSynchronizationBeforeDispatchingFloors() = runBlocking {
        val assignments = mapOf(
            "DEVICE_A" to "FLOOR_1",
            "DEVICE_B" to "FLOOR_2",
        )
        val events = mutableListOf<String>()
        val floorDispatched = CompletableDeferred<Unit>()

        val result = synchronizeTaskAndDispatchDeviceFloors(
            assignments = assignments,
            taskId = "TASK_1",
            synchronizeTask = { deviceIds, taskId ->
                events += "task:$taskId:${deviceIds.sorted()}"
                floorDispatched.await()
                Result.success(Unit)
            },
            dispatchFloors = {
                events += "floors:${it.toSortedMap()}"
                floorDispatched.complete(Unit)
            },
        )

        assertTrue(result.isSuccess)
        assertEquals(
            listOf(
                "task:TASK_1:[DEVICE_A, DEVICE_B]",
                "floors:{DEVICE_A=FLOOR_1, DEVICE_B=FLOOR_2}",
            ),
            events,
        )
    }

    @Test
    fun returnsTaskSynchronizationFailureAfterDispatchingFloors() = runBlocking {
        val failure = IllegalStateException("task reply failed")
        var floorsDispatched = false

        val result = synchronizeTaskAndDispatchDeviceFloors(
            assignments = mapOf("DEVICE_A" to "FLOOR_1"),
            taskId = "TASK_1",
            synchronizeTask = { _, _ -> Result.failure(failure) },
            dispatchFloors = { floorsDispatched = true },
        )

        assertTrue(floorsDispatched)
        assertEquals(failure, result.exceptionOrNull())
    }
}
