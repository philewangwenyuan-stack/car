package com.sinelynx.bricktransporter.feature.map.create

import org.junit.Assert.assertEquals
import org.junit.Test

class MapBitmapSamplingTest {
    @Test fun waitsForViewportAndKeepsSmallMapsAtFullSize() {
        assertEquals(0, mapBitmapSampleSize(4096, 3072, 0, 0))
        assertEquals(1, mapBitmapSampleSize(600, 400, 800, 600))
    }

    @Test fun usesStableSizeBucketsAndMoreDetailWhenZoomed() {
        assertEquals(4, mapBitmapSampleSize(4096, 3072, 800, 600))
        assertEquals(4, mapBitmapSampleSize(4096, 3072, 840, 630))
        assertEquals(2, mapBitmapSampleSize(4096, 3072, 800, 600, 2f))
    }

    @Test fun capsAllocationEvenAtHighZoomAndForNonDivisibleDimensions() {
        assertEquals(4, mapBitmapSampleSize(8192, 8192, 2160, 2160, 3f))
        assertEquals(8, mapBitmapSampleSize(8193, 8193, 2160, 2160, 3f))
    }
}
