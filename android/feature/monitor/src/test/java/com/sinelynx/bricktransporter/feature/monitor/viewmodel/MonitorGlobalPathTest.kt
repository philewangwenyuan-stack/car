package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.sinelynx.bricktransporter.core.model.state.DevicePosePayload
import com.sinelynx.bricktransporter.core.mqtt.client.GlobalPathPointData
import com.sinelynx.bricktransporter.core.mqtt.client.GlobalPathReplyData
import com.sinelynx.bricktransporter.feature.map.ui.bitmapPointToViewportPoint
import com.sinelynx.bricktransporter.feature.map.ui.robotPoseToBitmapPoint
import com.sinelynx.bricktransporter.feature.map.viewmodel.MapGeo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorGlobalPathTest {
    @Test
    fun classifiesGlobalPathRepliesByAvailabilityAndPoints() {
        assertEquals(GlobalPathReplyState.READY, reply().toGlobalPathReplyState())
        assertEquals(
            GlobalPathReplyState.EMPTY,
            reply(available = true, points = emptyList()).toGlobalPathReplyState(),
        )
        assertEquals(
            GlobalPathReplyState.NOT_AVAILABLE,
            reply(available = false, points = emptyList()).toGlobalPathReplyState(),
        )
        assertEquals(
            GlobalPathReplyState.INVALID,
            reply(available = false).toGlobalPathReplyState(),
        )
    }

    @Test
    fun convertsAvailableMapPathAndSortsPointsByIndex() {
        val path = reply(
            points = listOf(point(2, 3.0, 4.0), point(0, 1.0, 2.0)),
        ).toGlobalPathSegmentUiState(FLOOR_A)

        requireNotNull(path)
        assertEquals(FLOOR_A, path.floorId)
        assertEquals("stamp:1", path.pathVersion)
        assertEquals(listOf(1f, 3f), path.points.map(DevicePosePayload::x))
    }

    @Test
    fun keepsInvalidPointAsSegmentBreakWhenTwoOtherPointsAreValid() {
        val path = reply(
            points = listOf(
                point(0, 1.0, 2.0),
                point(1, Double.NaN, 3.0),
                point(2, 4.0, 5.0),
            ),
        ).toGlobalPathSegmentUiState(FLOOR_A)

        requireNotNull(path)
        assertEquals(3, path.points.size)
        assertFalse(path.points[1].x.isFinite())
    }

    @Test
    fun rejectsUnavailableWrongFrameAndTooShortPaths() {
        assertNull(reply(available = false).toGlobalPathSegmentUiState(FLOOR_A))
        assertNull(reply(points = emptyList()).toGlobalPathSegmentUiState(FLOOR_A))
        assertNull(reply(frameId = "odom").toGlobalPathSegmentUiState(FLOOR_A))
        assertNull(reply(points = listOf(point(0, 1.0, 2.0))).toGlobalPathSegmentUiState(FLOOR_A))
    }

    @Test
    fun convertsAvailablePathWithPointsEvenWhenResultIsFailed() {
        val path = reply(result = "failed").toGlobalPathSegmentUiState(FLOOR_A)

        requireNotNull(path)
        assertEquals(2, path.points.size)
    }

    @Test
    fun fallsBackToStableContentVersionWhenPathStampIsMissing() {
        val first = reply(pathStampNs = "").toGlobalPathSegmentUiState(FLOOR_A)
        val same = reply(pathStampNs = "").toGlobalPathSegmentUiState(FLOOR_A)
        val changed = reply(
            pathStampNs = "",
            points = listOf(point(0, 1.0, 2.0), point(1, 9.0, 3.0)),
        ).toGlobalPathSegmentUiState(FLOOR_A)

        requireNotNull(first)
        requireNotNull(same)
        requireNotNull(changed)
        assertEquals(first.pathVersion, same.pathVersion)
        assertTrue(first.pathVersion.startsWith("content:"))
        assertTrue(first.pathVersion != changed.pathVersion)
    }

    @Test
    fun appendsDifferentSegmentsForSameTaskAndIgnoresDuplicateVersion() {
        val first = segment("path-a", 1f)
        val second = segment("path-b", 2f)

        val afterStart = appendGlobalPathSegment(null, TASK_A, first)
        val afterContinue = appendGlobalPathSegment(afterStart, TASK_A, second)
        val afterDuplicate = appendGlobalPathSegment(afterContinue, TASK_A, second)

        assertEquals(listOf(first, second), afterContinue.segments)
        assertEquals(afterContinue, afterDuplicate)
    }

    @Test
    fun startsNewSegmentCollectionWhenTaskChanges() {
        val oldPath = DeviceGlobalPathUiState(TASK_A, listOf(segment("path-a", 1f)))
        val newSegment = segment("path-b", 2f)

        val newPath = appendGlobalPathSegment(oldPath, TASK_B, newSegment)

        assertEquals(TASK_B, newPath.taskId)
        assertEquals(listOf(newSegment), newPath.segments)
    }

    @Test
    fun detectsChangedTaskButDoesNotTreatMissingReportAsChange() {
        val paths = mapOf(
            DEVICE_A to DeviceGlobalPathUiState(TASK_A, listOf(segment("path-a", 1f))),
        )

        assertEquals(
            setOf(DEVICE_A),
            staleGlobalPathDeviceIds(
                previousTaskIds = mapOf(DEVICE_A to TASK_A),
                reportedTaskIds = mapOf(DEVICE_A to TASK_B),
                globalPaths = paths,
            ),
        )
        assertTrue(
            staleGlobalPathDeviceIds(
                previousTaskIds = mapOf(DEVICE_A to TASK_A),
                reportedTaskIds = emptyMap(),
                globalPaths = paths,
            ).isEmpty(),
        )
    }

    @Test
    fun onlyReturnsPathsForVisibleRobotsOnSelectedFloor() {
        val visible = visibleGlobalPaths(
            selectedFloorId = FLOOR_A,
            deviceFloorIds = mapOf(DEVICE_A to FLOOR_A, DEVICE_B to FLOOR_B, DEVICE_C to FLOOR_B),
            globalPaths = mapOf(
                DEVICE_A to DeviceGlobalPathUiState(TASK_A, listOf(segment("a", 1f, FLOOR_A))),
                DEVICE_B to DeviceGlobalPathUiState(TASK_A, listOf(segment("b", 2f, FLOOR_A))),
                DEVICE_C to DeviceGlobalPathUiState(TASK_A, listOf(segment("c", 3f, FLOOR_B))),
            ),
        )

        assertEquals(setOf(DEVICE_A), visible.keys)
        assertEquals(1, visible.getValue(DEVICE_A).size)
    }

    @Test
    fun pathWorldPointUsesOriginResolutionAndFlippedYAxis() {
        val point = robotPoseToBitmapPoint(
            pose = DevicePosePayload(x = 0f, y = 0f, headingDeg = 0f),
            geo = MapGeo(
                mapWidth = 351,
                mapHeight = 238,
                resolution = 0.05f,
                originX = -9.05,
                originY = -5.4,
            ),
            mapImageSize = 351 to 238,
            bitmapSize = 351 to 238,
        )

        requireNotNull(point)
        assertEquals(181f, point.x, 0.001f)
        assertEquals(130f, point.y, 0.001f)
    }

    @Test
    fun pathViewportPointMatchesCenteredContentScaleFit() {
        val point = bitmapPointToViewportPoint(
            bitmapPoint = Offset(100f, 50f),
            viewportSize = IntSize(400, 400),
            bitmapSize = 200 to 100,
        )

        requireNotNull(point)
        assertEquals(200f, point.x, 0.001f)
        assertEquals(200f, point.y, 0.001f)
    }

    private fun reply(
        available: Boolean = true,
        result: String = if (available) "success" else "failed",
        frameId: String = "map",
        pathStampNs: String = "1",
        points: List<GlobalPathPointData> = listOf(point(0, 1.0, 2.0), point(1, 2.0, 3.0)),
    ) = GlobalPathReplyData(
        result = result,
        message = if (available) "global_path_ready" else "global_path_not_available",
        topic = "/move_base/GlobalPlanner/plan",
        available = available,
        frameId = frameId,
        pathStampNs = pathStampNs,
        receivedAtNs = "2",
        totalPointCount = points.size,
        returnedPointCount = points.size,
        truncated = false,
        points = points,
        timestamp = "3",
    )

    private fun point(index: Int, x: Double, y: Double) = GlobalPathPointData(
        index = index,
        x = x,
        y = y,
        z = 0.0,
        headingDeg = 0.0,
    )

    private fun segment(
        version: String,
        x: Float,
        floorId: String = FLOOR_A,
    ) = GlobalPathSegmentUiState(
        floorId = floorId,
        pathVersion = version,
        points = listOf(DevicePosePayload(x, x, 0f), DevicePosePayload(x + 1f, x + 1f, 0f)),
    )

    private companion object {
        const val FLOOR_A = "floor_a"
        const val FLOOR_B = "floor_b"
        const val DEVICE_A = "device_a"
        const val DEVICE_B = "device_b"
        const val DEVICE_C = "device_c"
        const val TASK_A = "task_a"
        const val TASK_B = "task_b"
    }
}
