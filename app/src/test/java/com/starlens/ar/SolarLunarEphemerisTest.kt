package com.starlens.ar

import com.starlens.ar.astronomy.ObserverLocation
import com.starlens.ar.astronomy.SolarLunarEphemeris
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SolarLunarEphemerisTest {

    private val beijing = ObserverLocation(39.9042, 116.4074, "北京")

    @Test
    fun sunMatchesEquinoxesAndSolstices() {
        // 2026 Vernal Equinox: 2026-03-20T14:46:00Z -> RA ~0h (or 24h), Dec ~0 deg
        val vernal = SolarLunarEphemeris.computeSun(Instant.parse("2026-03-20T14:46:00Z").toEpochMilli(), beijing)
        assertTrue("Vernal Dec=${vernal.decDeg}", kotlin.math.abs(vernal.decDeg) < 0.2)
        val vernalRaDist = minOf(vernal.raHours, 24.0 - vernal.raHours)
        assertTrue("Vernal RA=${vernal.raHours}", vernalRaDist < 0.05)

        // 2026 Summer Solstice: 2026-06-21T08:24:00Z -> RA ~6h, Dec ~+23.44 deg
        val summer = SolarLunarEphemeris.computeSun(Instant.parse("2026-06-21T08:24:00Z").toEpochMilli(), beijing)
        assertEquals(6.0, summer.raHours, 0.05)
        assertEquals(23.44, summer.decDeg, 0.1)

        // 2026 Winter Solstice: 2026-12-21T20:50:00Z -> RA ~18h, Dec ~-23.44 deg
        val winter = SolarLunarEphemeris.computeSun(Instant.parse("2026-12-21T20:50:00Z").toEpochMilli(), beijing)
        assertEquals(18.0, winter.raHours, 0.05)
        assertEquals(-23.44, winter.decDeg, 0.1)
    }

    @Test
    fun moonMatchesKnownFullAndNewMoons() {
        // Known Full Moon: 2026-01-03T10:03:00Z
        val full = SolarLunarEphemeris.computeMoon(Instant.parse("2026-01-03T10:03:00Z").toEpochMilli(), beijing)
        assertTrue("Full moon illum=${full.illuminationFraction}", full.illuminationFraction > 0.98)
        assertEquals("满月", full.phaseNameZh)
        assertTrue("Distance=${full.distanceKm}", full.distanceKm in 350_000.0..415_000.0)
        assertTrue("AngularDia=${full.angularDiameterDeg}", full.angularDiameterDeg in 0.47..0.58)

        // Known New Moon: 2026-01-18T19:52:00Z
        val newMoon = SolarLunarEphemeris.computeMoon(Instant.parse("2026-01-18T19:52:00Z").toEpochMilli(), beijing)
        assertTrue("New moon illum=${newMoon.illuminationFraction}", newMoon.illuminationFraction < 0.025)
        assertEquals("新月", newMoon.phaseNameZh)
    }
}
