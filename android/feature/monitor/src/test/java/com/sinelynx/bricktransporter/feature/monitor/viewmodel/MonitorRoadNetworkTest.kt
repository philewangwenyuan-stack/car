package com.sinelynx.bricktransporter.feature.monitor.viewmodel

import com.sinelynx.bricktransporter.core.model.local.ProjectCoordinate
import com.sinelynx.bricktransporter.core.model.local.ProjectRoadNetworkDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorRoadNetworkTest {
    @Test
    fun convertsRoadNetworkForCurrentMap() {
        val roadNetwork = roadNetwork(
            mapId = MAP_A,
            closed = true,
            points = listOf(point(1.0, 2.0), point(3.0, 4.0), point(5.0, 6.0)),
        ).toMonitorRoadNetworkUiState(MAP_A)

        requireNotNull(roadNetwork)
        assertTrue(roadNetwork.closed)
        assertEquals(listOf(1f, 3f, 5f), roadNetwork.points.map { it.x })
        assertEquals(listOf(2f, 4f, 6f), roadNetwork.points.map { it.y })
    }

    @Test
    fun preservesOpenRoadNetworkForPolylineRendering() {
        val roadNetwork = roadNetwork(
            mapId = MAP_A,
            closed = false,
            points = listOf(point(1.0, 2.0), point(3.0, 4.0)),
        ).toMonitorRoadNetworkUiState(MAP_A)

        requireNotNull(roadNetwork)
        assertFalse(roadNetwork.closed)
        assertEquals(2, roadNetwork.points.size)
    }

    @Test
    fun rejectsRoadNetworkFromDifferentMap() {
        assertNull(roadNetwork(mapId = MAP_B).toMonitorRoadNetworkUiState(MAP_A))
    }

    @Test
    fun rejectsMissingTooShortAndNonFiniteRoadNetworks() {
        assertNull(null.toMonitorRoadNetworkUiState(MAP_A))
        assertNull(
            roadNetwork(points = listOf(point(1.0, 2.0)))
                .toMonitorRoadNetworkUiState(MAP_A),
        )
        assertNull(
            roadNetwork(points = listOf(point(1.0, 2.0), point(Double.NaN, 4.0)))
                .toMonitorRoadNetworkUiState(MAP_A),
        )
    }

    private fun roadNetwork(
        mapId: String = MAP_A,
        closed: Boolean = true,
        points: List<ProjectCoordinate> = listOf(
            point(1.0, 2.0),
            point(3.0, 4.0),
            point(5.0, 6.0),
        ),
    ) = ProjectRoadNetworkDefinition(
        mapId = mapId,
        version = 1,
        updatedAt = 1L,
        closed = closed,
        points = points,
    )

    private fun point(x: Double, y: Double) = ProjectCoordinate(x = x, y = y)

    private companion object {
        const val MAP_A = "map_a"
        const val MAP_B = "map_b"
    }
}
