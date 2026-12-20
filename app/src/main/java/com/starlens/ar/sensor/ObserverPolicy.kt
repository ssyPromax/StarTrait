package com.starlens.ar.sensor

import com.starlens.ar.astronomy.AstronomyEngine
import com.starlens.ar.astronomy.CameraAttitude
import com.starlens.ar.astronomy.ObserverLocation
import com.starlens.ar.astronomy.Vec3
import kotlin.math.cos
import kotlin.math.sin

/** Android's declination is positive when magnetic north is east of true north. */
internal class TrueNorth(declinationDeg: Double) {
    private val angle = Math.toRadians(declinationDeg)
    private val c = cos(angle)
    private val s = sin(angle)
    private fun rotate(v: Vec3) = Vec3(v.x * c + v.y * s, v.y * c - v.x * s, v.z)

    fun correct(magnetic: CameraAttitude): CameraAttitude {
        val forward = rotate(magnetic.forward)
        val (az, alt) = AstronomyEngine.enuToAzAlt(forward)
        return CameraAttitude(forward, rotate(magnetic.right), rotate(magnetic.up), az, alt)
    }
}

internal object ObserverPolicy {
    const val MAX_AGE_MS = 15 * 60 * 1000L

    fun storedCity(lat: String?, lon: String?, name: String?): ObserverLocation? {
        val latitude = lat?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        val longitude = lon?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        if (name.isNullOrBlank()) return null
        return ObserverLocation(latitude, longitude, name)
    }

    fun acceptsFix(manual: Boolean, request: Long, active: Long, ageMs: Long) =
        !manual && request == active && ageMs in 0..MAX_AGE_MS
}
