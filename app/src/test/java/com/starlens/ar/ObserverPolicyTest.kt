package com.starlens.ar

import com.starlens.ar.astronomy.AstronomyEngine
import com.starlens.ar.astronomy.ObserverLocation
import com.starlens.ar.sensor.ObserverPolicy
import com.starlens.ar.sensor.TrueNorth
import org.junit.Assert.*
import org.junit.Test

class ObserverPolicyTest {
    @Test fun declinationRotatesWholeFrameAcrossNorth() {
        val magnetic = AstronomyEngine.attitudeFromAzAlt(355.0, 48.0)
        val result = TrueNorth(11.0).correct(magnetic)
        val expected = AstronomyEngine.attitudeFromAzAlt(6.0, 48.0)
        assertEquals(6.0, result.azimuthDeg, 1e-8)
        assertEquals(48.0, result.altitudeDeg, 1e-8)
        assertEquals(1.0, result.forward.dot(expected.forward), 1e-8)
        assertEquals(1.0, result.right.dot(expected.right), 1e-8)
        assertEquals(1.0, result.up.dot(expected.up), 1e-8)
        assertEquals(355.0, TrueNorth(-11.0).correct(result).azimuthDeg, 1e-8)
    }

    @Test fun storedCityRetainsPrecisionAndRejectsInvalidCoordinates() {
        val city = ObserverLocation(-33.8688, 151.2093, "悉尼")
        assertEquals(city, ObserverPolicy.storedCity("-33.8688", "151.2093", city.label))
        assertNull(ObserverPolicy.storedCity(null, null, null))
        assertNull(ObserverPolicy.storedCity("91", "10", city.label))
        assertNull(ObserverPolicy.storedCity("12", "NaN", city.label))
        assertNull(ObserverPolicy.storedCity("12", "181", city.label))
    }

    @Test fun lateOrStaleFixCannotReplaceChosenCity() {
        val max = ObserverPolicy.MAX_AGE_MS
        assertTrue(ObserverPolicy.acceptsFix(false, 2, 2, max))
        assertFalse(ObserverPolicy.acceptsFix(false, 2, 2, max + 1))
        assertFalse(ObserverPolicy.acceptsFix(false, 2, 2, -1))
        assertFalse(ObserverPolicy.acceptsFix(true, 2, 2, 1))
        assertFalse(ObserverPolicy.acceptsFix(false, 1, 2, 1))
    }
}
