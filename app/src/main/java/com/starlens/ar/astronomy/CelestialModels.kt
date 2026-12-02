package com.starlens.ar.astronomy

import androidx.compose.ui.graphics.Color
import kotlin.math.*

/**
 * 3D Vector in right-handed Cartesian space (J2000 equatorial unit sphere & ENU local horizon).
 */
data class Vec3(
    val x: Double,
    val y: Double,
    val z: Double
) {
    fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    fun cross(other: Vec3): Vec3 = Vec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x
    )

    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scalar: Double): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)

    fun norm(): Double = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 {
        val n = norm()
        return if (n < 1e-12) Vec3(0.0, 0.0, 1.0) else Vec3(x / n, y / n, z / n)
    }

    /** Angular separation in degrees between two vectors. */
    fun angularSeparationDeg(other: Vec3): Double {
        val c = (this.normalized().dot(other.normalized())).coerceIn(-1.0, 1.0)
        return Math.toDegrees(acos(c))
    }

    companion object {
        fun fromRaDec(raHours: Double, decDeg: Double): Vec3 {
            val raRad = Math.toRadians(raHours * 15.0)
            val decRad = Math.toRadians(decDeg)
            val cosDec = cos(decRad)
            return Vec3(
                x = cosDec * cos(raRad),
                y = cosDec * sin(raRad),
                z = sin(decRad)
            )
        }

        fun toRaDec(v: Vec3): Pair<Double, Double> {
            val u = v.normalized()
            val decDeg = Math.toDegrees(asin(u.z.coerceIn(-1.0, 1.0)))
            var raDeg = Math.toDegrees(atan2(u.y, u.x))
            if (raDeg < 0.0) raDeg += 360.0
            return Pair(raDeg / 15.0, decDeg)
        }
    }
}

/**
 * Hipparcos catalog star entry (down to Vmag 6.0 across all 88 IAU constellations).
 */
data class StarEntry(
    val id: String,
    val hipId: Int,
    val nameZh: String,
    val nameEn: String,
    val bayer: String,
    val constellationId: String,
    val raHours: Double,
    val decDeg: Double,
    val magnitude: Float,
    val bvColorIndex: Float = 0.1f
) {
    val j2000Vec: Vec3 = Vec3.fromRaDec(raHours, decDeg)

    /** True if this star has a traditional Chinese star-official name or proper/Bayer designation rather than generic HIP. */
    val isNamedBrightStar: Boolean
        get() = !nameZh.contains("HIP") || magnitude <= 4.5f

    val displayColor: Color
        get() = bvToColor(bvColorIndex)

    val spectralLabel: String
        get() = when {
            bvColorIndex < -0.15f -> "O/B型 蓝白恒星"
            bvColorIndex < 0.15f -> "A型 白色恒星"
            bvColorIndex < 0.45f -> "F型 黄白恒星"
            bvColorIndex < 0.85f -> "G型 黄色恒星"
            bvColorIndex < 1.35f -> "K型 橙色恒星"
            else -> "M型 红巨星/超巨星"
        }

    companion object {
        fun bvToColor(bv: Float): Color {
            return when {
                bv < -0.15f -> Color(0xFFAECBFF)
                bv < 0.15f -> Color(0xFFEAF2FF)
                bv < 0.50f -> Color(0xFFFFF9E6)
                bv < 0.90f -> Color(0xFFFFEEB3)
                bv < 1.40f -> Color(0xFFFFCC80)
                else -> Color(0xFFFF9E7A)
            }
        }
    }
}

/**
 * Official IAU Constellation (all 88 constellations supported) with celestial line segments in J2000.
 */
data class Constellation(
    val id: String,
    val nameZh: String,
    val nameLatin: String,
    val rank: Int,
    val centerRaHours: Double,
    val centerDecDeg: Double,
    val season: String,
    val description: String,
    val lineSegmentsRadec: List<DoubleArray> // Each entry: [ra1Hours, dec1Deg, ra2Hours, dec2Deg]
) {
    val centerJ2000: Vec3 = Vec3.fromRaDec(centerRaHours, centerDecDeg)

    val lineSegmentsJ2000: List<Pair<Vec3, Vec3>> by lazy {
        lineSegmentsRadec.map { seg ->
            Vec3.fromRaDec(seg[0], seg[1]) to Vec3.fromRaDec(seg[2], seg[3])
        }
    }
}

data class ObserverLocation(
    val latitudeDeg: Double,
    val longitudeDeg: Double,
    val label: String = "北京 (默认观测点)"
)

data class CameraAttitude(
    val forward: Vec3,
    val right: Vec3,
    val up: Vec3,
    val azimuthDeg: Double,
    val altitudeDeg: Double
)

data class ProjectedStar(
    val star: StarEntry,
    val constellationNameZh: String,
    val screenX: Float,
    val screenY: Float,
    val altitudeDeg: Double,
    val azimuthDeg: Double
)

data class ProjectedConstellation(
    val constellation: Constellation,
    val segments: List<Pair<Pair<Float, Float>, Pair<Float, Float>>>,
    val labelX: Float?,
    val labelY: Float?,
    val isCentered: Boolean
)
