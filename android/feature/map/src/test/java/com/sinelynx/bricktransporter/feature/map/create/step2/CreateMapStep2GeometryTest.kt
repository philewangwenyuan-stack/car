package com.sinelynx.bricktransporter.feature.map.create.step2

import org.junit.Assert.assertEquals
import org.junit.Test

class CreateMapStep2GeometryTest {
    @Test
    fun resizeEnd_tinyMapUsesAvailableExtent() {
        assertEquals(4f, coerceResizeEnd(pointer = 2f, start = 0f, mapExtent = 4f, minimumSize = 24f))
    }

    @Test
    fun resizeEnd_normalMapPreservesMinimumSizeAndPointer() {
        assertEquals(34f, coerceResizeEnd(pointer = 20f, start = 10f, mapExtent = 100f, minimumSize = 24f))
        assertEquals(60f, coerceResizeEnd(pointer = 60f, start = 10f, mapExtent = 100f, minimumSize = 24f))
    }

    @Test
    fun resizeEnd_nearMapEdgeFallsBackToMapBoundary() {
        assertEquals(100f, coerceResizeEnd(pointer = 95f, start = 90f, mapExtent = 100f, minimumSize = 24f))
    }

    @Test
    fun moveStart_oversizedAreaDoesNotCreateEmptyRange() {
        assertEquals(0f, coerceMoveStart(proposedStart = 2f, mapExtent = 4f, areaSize = 24f))
        assertEquals(0f, coerceMoveStart(proposedStart = 2f, mapExtent = 24f, areaSize = 40f))
    }

    @Test
    fun moveStart_normalAreaStaysInsideMap() {
        assertEquals(60f, coerceMoveStart(proposedStart = 80f, mapExtent = 100f, areaSize = 40f))
        assertEquals(25f, coerceMoveStart(proposedStart = 25f, mapExtent = 100f, areaSize = 40f))
    }
}
