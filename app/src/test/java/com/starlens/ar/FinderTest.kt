package com.starlens.ar

import com.starlens.ar.astronomy.AstronomyEngine
import com.starlens.ar.astronomy.AstronomyEngine.FinderStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class FinderTest {
    private val north = AstronomyEngine.attitudeFromAzAlt(0.0, 0.0)

    private fun status(az: Double, alt: Double = 0.0, fov: Float = 24f) =
        AstronomyEngine.finderStatus(
            AstronomyEngine.attitudeFromAzAlt(az, alt).forward,
            north, 1080f, 1920f, fov, 72f
        )

    @Test fun narrowFieldDoesNotLockOutsideFrame() {
        assertEquals(FinderStatus.OUT_OF_VIEW, status(15.0))
        assertEquals(FinderStatus.IN_VIEW, status(15.0, fov = 60f))
        assertEquals(FinderStatus.OUT_OF_VIEW, status(180.0))
    }

    @Test fun lockUsesCircularReticleAndActualZoom() {
        assertEquals(FinderStatus.LOCKED, status(359.0))
        assertEquals(FinderStatus.LOCKED, status(0.0, 1.5))
        assertEquals(FinderStatus.IN_VIEW, status(1.5, 1.5))
        assertEquals(FinderStatus.IN_VIEW, status(3.0))
        assertEquals(FinderStatus.LOCKED, status(3.0, fov = 60f))
    }

    @Test fun belowHorizonCannotLockEvenAtCenter() {
        assertEquals(FinderStatus.BELOW_HORIZON, status(0.0, -0.01))
        assertEquals(FinderStatus.LOCKED, status(0.0))
    }
}
