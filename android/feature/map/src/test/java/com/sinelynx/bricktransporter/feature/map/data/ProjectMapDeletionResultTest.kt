package com.sinelynx.bricktransporter.feature.map.data

import com.sinelynx.bricktransporter.core.data.filedata.ProjectRemoteMapCleanupFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectMapDeletionResultTest {
    @Test
    fun toUserMessage_withoutWarnings_reportsSuccess() {
        val result = ProjectMapDeletionResult(
            mapId = "map_1",
            deletedRemoteFileCount = 3,
            remoteFailures = emptyList(),
            localWarnings = emptyList(),
        )

        assertEquals("删除成功", result.toUserMessage())
    }

    @Test
    fun warningMessages_showTwoItemsAndKeepCompleteLog() {
        val result = ProjectMapDeletionResult(
            mapId = "map_1",
            deletedRemoteFileCount = 2,
            remoteFailures = listOf(
                ProjectRemoteMapCleanupFailure("file-1", "map.pgm", "仍为有效状态"),
                ProjectRemoteMapCleanupFailure("", "raw_grid", "删除后目录仍存在"),
            ),
            localWarnings = listOf("C:/cache/bundle-old"),
        )

        val userMessage = result.toUserMessage()
        assertTrue(userMessage.contains("有 3 项清理警告"))
        assertTrue(userMessage.contains("map.pgm：仍为有效状态"))
        assertTrue(userMessage.contains("raw_grid：删除后目录仍存在"))
        assertTrue(userMessage.contains("其余 1 项请查看日志"))
        assertFalse(userMessage.contains("bundle-old"))

        val logMessage = result.toLogMessage()
        assertTrue(logMessage.contains("fileId=file-1"))
        assertTrue(logMessage.contains("bundle-old"))
    }
}
