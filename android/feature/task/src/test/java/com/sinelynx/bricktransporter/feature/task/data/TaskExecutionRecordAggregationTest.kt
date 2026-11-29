package com.sinelynx.bricktransporter.feature.task.data

import com.sinelynx.bricktransporter.core.mqtt.client.TaskExecutionRecordDto
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskExecutionRecordAggregationTest {

    @Test
    fun aggregatesStartTimeToEarliest() {
        val records = listOf(
            TaskExecutionRecordDto(taskId = "task_01", startTime = 1000L, endTime = 2000L, finalStatus = "completed"),
            TaskExecutionRecordDto(taskId = "task_01", startTime = 800L, endTime = 1800L, finalStatus = "completed"),
        )
        val validStartTimes = records.map { it.startTime }.filter { it > 0L }
        val aggregatedStartTime = validStartTimes.minOrNull()!!

        assertEquals(800L, aggregatedStartTime)
    }

    @Test
    fun aggregatesStatusToUnfinishedIfAnyRecordNonCompleted() {
        val records = listOf(
            TaskExecutionRecordDto(taskId = "task_01", startTime = 1000L, endTime = 2000L, finalStatus = "completed"),
            TaskExecutionRecordDto(taskId = "task_01", startTime = 1000L, endTime = 2500L, finalStatus = "failed"),
        )
        val recordStatuses = records.map { it.finalStatus.ifBlank { it.taskState } }
        val isCompleted = recordStatuses.all { it == "completed" }

        val (aggregatedStatus, aggregatedEndTime) = if (isCompleted) {
            val maxEndTime = records.map { it.endTime }.filter { it > 0L }.maxOrNull() ?: 0L
            Pair("已完成", maxEndTime)
        } else {
            Pair("未完成", 0L)
        }

        assertEquals("未完成", aggregatedStatus)
        assertEquals(0L, aggregatedEndTime)
    }

    @Test
    fun aggregatesStatusToCompletedIfAllRecordsCompleted() {
        val records = listOf(
            TaskExecutionRecordDto(taskId = "task_01", startTime = 1000L, endTime = 2000L, finalStatus = "completed"),
            TaskExecutionRecordDto(taskId = "task_01", startTime = 1050L, endTime = 2100L, finalStatus = "completed"),
        )
        val recordStatuses = records.map { it.finalStatus.ifBlank { it.taskState } }
        val isCompleted = recordStatuses.all { it == "completed" }

        val (aggregatedStatus, aggregatedEndTime) = if (isCompleted) {
            val maxEndTime = records.map { it.endTime }.filter { it > 0L }.maxOrNull() ?: 0L
            Pair("已完成", maxEndTime)
        } else {
            Pair("未完成", 0L)
        }

        assertEquals("已完成", aggregatedStatus)
        assertEquals(2100L, aggregatedEndTime)
    }

    @Test
    fun keepsUnfinishedIfAnyRecordOngoing() {
        val records = listOf(
            TaskExecutionRecordDto(taskId = "task_01", startTime = 1000L, endTime = 2000L, finalStatus = "completed"),
            TaskExecutionRecordDto(taskId = "task_01", startTime = 1050L, endTime = 0L, finalStatus = "running"),
        )
        val recordStatuses = records.map { it.finalStatus.ifBlank { it.taskState } }
        val isCompleted = recordStatuses.all { it == "completed" }

        val (aggregatedStatus, aggregatedEndTime) = if (isCompleted) {
            val maxEndTime = records.map { it.endTime }.filter { it > 0L }.maxOrNull() ?: 0L
            Pair("已完成", maxEndTime)
        } else {
            Pair("未完成", 0L)
        }

        assertEquals("未完成", aggregatedStatus)
        assertEquals(0L, aggregatedEndTime)
    }
}
