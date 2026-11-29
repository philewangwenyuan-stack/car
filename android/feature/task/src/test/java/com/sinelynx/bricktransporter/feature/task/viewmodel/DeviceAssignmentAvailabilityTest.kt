package com.sinelynx.bricktransporter.feature.task.viewmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class DeviceAssignmentAvailabilityTest(
    private val taskState: String?,
    private val expectedAvailability: Boolean,
) {
    @Test
    fun deviceAvailabilityMatchesTaskState() {
        val device = DeviceInfo(id = "DEVICE_A", name = "Device A", taskState = taskState)

        if (expectedAvailability) {
            assertTrue(device.isAvailableForAssignment)
        } else {
            assertFalse(device.isAvailableForAssignment)
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "taskState={0}, expectedAvailability={1}")
        fun taskStates(): List<Array<Any?>> = listOf(
            arrayOf("idle", true),
            arrayOf("stopped", true),
            arrayOf("completed", true),
            arrayOf("error", true),
            arrayOf("running", false),
            arrayOf(null, false),
        )
    }
}
