package com.starlens.ar

import com.starlens.ar.ui.PreviewOptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewOpticsTest {
    // A 4:3 sensor and a lens with a 90° horizontal field before rotation or cropping.
    private val optics = PreviewOptics(8f, 6f, 4f)

    @Test
    fun sensorRotationSwapsTheHorizontalAxis() {
        for (rotation in listOf(0, 180)) {
            assertEquals(90f, optics.horizontalFovDeg(1600, 1200, rotation, 1f), 0.001f)
        }
        for (rotation in listOf(90, 270)) {
            assertEquals(73.7398f, optics.horizontalFovDeg(1200, 1600, rotation, 1f), 0.001f)
        }
    }

    @Test
    fun tallScreenCropsBothSidesOfPortraitPreview() {
        val fromFullSensor = optics.horizontalFovDeg(1080, 2160, 90, 1f, 1600, 1200)
        val fromWideStream = optics.horizontalFovDeg(1080, 2160, 90, 1f, 1920, 1080)
        assertEquals(53.1301f, fromFullSensor, 0.001f)
        assertEquals(fromFullSensor, fromWideStream, 0.001f)
    }

    @Test
    fun streamAndViewportCropsAreAppliedBeforeViewScaling() {
        val croppedStream = optics.horizontalFovDeg(1000, 1000, 90, 1f, 1600, 900)
        val viewport = optics.horizontalFovDeg(1000, 1000, 90, 1f, 1600, 1200, 1600, 800)
        assertEquals(58.7155f, croppedStream, 0.001f)
        assertEquals(53.1301f, viewport, 0.001f)
    }

    @Test
    fun zoomScalesTheFocalLengthAndSupportsUltraWideRatios() {
        assertEquals(53.1301f, optics.horizontalFovDeg(1600, 1200, 0, 2f), 0.001f)
        assertEquals(126.8699f, optics.horizontalFovDeg(1600, 1200, 0, 0.5f), 0.001f)
    }

    @Test
    fun fallbackKeepsAUsableProjectionWhenMetadataIsUnavailable() {
        val fallback = PreviewOptics.fallback
        val initial = fallback.horizontalFovDeg(0, 0, 90, Float.NaN)
        val portrait = fallback.horizontalFovDeg(1080, 1920, 90, 1f)
        assertTrue(initial in 50f..65f)
        assertTrue(portrait in 40f..50f)
        assertTrue(fallback.horizontalFovDeg(1080, 1920, 90, 2f) < portrait)
    }
}
