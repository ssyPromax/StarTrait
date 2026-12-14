package com.starlens.ar.astronomy

import kotlin.math.*

data class SunState(
    val raHours: Double,
    val decDeg: Double,
    val eclipticLonDeg: Double,
    val distanceAu: Double,
    val angularDiameterDeg: Double,
    val enu: Vec3,
    val azimuthDeg: Double,
    val altitudeDeg: Double,
    val constellationNameZh: String
)

data class MoonState(
    val raHours: Double,
    val decDeg: Double,
    val distanceKm: Double,
    val angularDiameterDeg: Double,
    val illuminationFraction: Double,
    val phaseAngleDeg: Double,
    val elongationDeg: Double,
    val lunarAgeDays: Double,
    val isWaxing: Boolean,
    val phaseNameZh: String,
    val enu: Vec3,
    val azimuthDeg: Double,
    val altitudeDeg: Double,
    val constellationNameZh: String
)

data class ProjectedSun(
    val state: SunState,
    val screenX: Float,
    val screenY: Float
)

data class ProjectedMoon(
    val state: MoonState,
    val screenX: Float,
    val screenY: Float,
    val brightLimbScreenAngleRad: Float
)

/**
 * Offline Jean Meeus solar and lunar ephemeris (with topocentric lunar horizontal parallax correction).
 * Accuracy: Sun ~0.01 deg, Moon ~0.1 deg (including observer parallax up to ~1.0 deg).
 */
object SolarLunarEphemeris {

    private const val SYNODIC_MONTH_DAYS = 29.530588853
    private const val EARTH_RADIUS_KM = 6378.137

    private fun normDeg(deg: Double): Double {
        var x = deg % 360.0
        if (x < 0.0) x += 360.0
        return x
    }

    private fun meanObliquityDeg(t: Double): Double {
        return 23.4392911 - 0.013004167 * t - 1.63889e-7 * t * t + 5.03611e-7 * t * t * t
    }

    /**
     * Computes apparent geocentric equatorial coordinates & local ENU/AzAlt of the Sun (Meeus Ch. 25).
     */
    fun computeSun(epochMillis: Long, observer: ObserverLocation): SunState {
        val jd = AstronomyEngine.julianDate(epochMillis)
        val t = (jd - 2451545.0) / 36525.0

        val l0 = normDeg(280.46646 + 36000.76983 * t + 0.0003032 * t * t)
        val m = normDeg(357.52911 + 35999.05029 * t - 0.0001537 * t * t)
        val mRad = Math.toRadians(m)
        val e = 0.016708634 - 0.000042037 * t - 0.0000001267 * t * t

        val c = (1.914602 - 0.004817 * t - 0.000014 * t * t) * sin(mRad) +
            (0.019993 - 0.000101 * t) * sin(2.0 * mRad) +
            0.000289 * sin(3.0 * mRad)

        val trueLon = normDeg(l0 + c)
        val trueAnomRad = Math.toRadians(m + c)
        val distanceAu = (1.000001018 * (1.0 - e * e)) / (1.0 + e * cos(trueAnomRad))

        val omega = Math.toRadians(125.04 - 1934.136 * t)
        val appLon = normDeg(trueLon - 0.00569 - 0.00478 * sin(omega))
        val eps = meanObliquityDeg(t) + 0.00256 * cos(omega)

        val appLonRad = Math.toRadians(appLon)
        val epsRad = Math.toRadians(eps)

        val raRad = atan2(cos(epsRad) * sin(appLonRad), cos(appLonRad))
        val decRad = asin((sin(epsRad) * sin(appLonRad)).coerceIn(-1.0, 1.0))

        val raHours = normDeg(Math.toDegrees(raRad)) / 15.0
        val decDeg = Math.toDegrees(decRad)
        val angularDiameterDeg = 0.533128 / distanceAu

        val lstDeg = AstronomyEngine.localSiderealTimeDeg(epochMillis, observer.longitudeDeg)
        val enu = AstronomyEngine.raDecToEnu(raHours, decDeg, lstDeg, observer.latitudeDeg)
        val (az, alt) = AstronomyEngine.enuToAzAlt(enu)
        val constName = lookupConstellationNameZh(raHours, decDeg)

        return SunState(
            raHours = raHours,
            decDeg = decDeg,
            eclipticLonDeg = appLon,
            distanceAu = distanceAu,
            angularDiameterDeg = angularDiameterDeg,
            enu = enu,
            azimuthDeg = az,
            altitudeDeg = alt,
            constellationNameZh = constName
        )
    }

    /**
     * Computes topocentric Moon position (Meeus Ch. 47 periodic terms + horizontal parallax)
     * and lunar phase metrics relative to [sun].
     */
    fun computeMoon(epochMillis: Long, observer: ObserverLocation, sun: SunState = computeSun(epochMillis, observer)): MoonState {
        val jd = AstronomyEngine.julianDate(epochMillis)
        val t = (jd - 2451545.0) / 36525.0
        val t2 = t * t
        val t3 = t2 * t
        val t4 = t3 * t

        // Fundamental arguments (degrees)
        val lp = normDeg(218.3164477 + 481267.88123421 * t - 0.0015786 * t2 + t3 / 538841.0 - t4 / 65194000.0)
        val d = normDeg(297.8501921 + 445267.1114034 * t - 0.0018819 * t2 + t3 / 545868.0 - t4 / 113065000.0)
        val m = normDeg(357.5291092 + 35999.0502909 * t - 0.0001536 * t2 + t3 / 24490000.0)
        val mp = normDeg(134.9633964 + 477198.8675055 * t + 0.0087414 * t2 + t3 / 69699.0 - t4 / 14712000.0)
        val f = normDeg(93.2720950 + 483202.0175233 * t - 0.0036539 * t2 - t3 / 3526000.0 + t4 / 863310000.0)

        val dR = Math.toRadians(d)
        val mR = Math.toRadians(m)
        val mpR = Math.toRadians(mp)
        val fR = Math.toRadians(f)
        val e = 1.0 - 0.002516 * t - 0.0000074 * t2

        // Principal longitude terms (degrees)
        val sumL =
            6.288774 * sin(mpR) +
            1.274027 * sin(2.0 * dR - mpR) +
            0.658314 * sin(2.0 * dR) +
            0.213618 * sin(2.0 * mpR) -
            0.185116 * e * sin(mR) -
            0.114332 * sin(2.0 * fR) +
            0.058793 * sin(2.0 * dR - 2.0 * mpR) +
            0.057066 * e * sin(2.0 * dR - mR - mpR) +
            0.053322 * sin(2.0 * dR + mpR) +
            0.045758 * e * sin(2.0 * dR - mR) -
            0.040923 * e * sin(mR - mpR) -
            0.034720 * sin(dR) -
            0.030383 * e * sin(mR + mpR) +
            0.015327 * sin(2.0 * dR - 2.0 * fR) -
            0.012528 * sin(mpR + 2.0 * fR) +
            0.010980 * sin(mpR - 2.0 * fR) +
            0.010675 * sin(4.0 * dR - mpR) +
            0.010034 * sin(3.0 * mpR)

        // Principal latitude terms (degrees)
        val sumB =
            5.128122 * sin(fR) +
            0.280602 * sin(mpR + fR) +
            0.277693 * sin(mpR - fR) +
            0.173237 * sin(2.0 * dR - fR) +
            0.055413 * sin(2.0 * dR - mpR + fR) +
            0.046271 * sin(2.0 * dR - mpR - fR) +
            0.032573 * sin(2.0 * dR + fR) +
            0.017198 * sin(2.0 * mpR + fR) +
            0.009267 * sin(2.0 * dR + mpR - fR) +
            0.008823 * sin(2.0 * mpR - fR)

        // Principal distance terms (km)
        val sumR =
            -20905.355 * cos(mpR) -
            3699.111 * cos(2.0 * dR - mpR) -
            2955.968 * cos(2.0 * dR) -
            569.925 * cos(2.0 * mpR) +
            48.888 * e * cos(mR) -
            3.149 * cos(2.0 * fR) +
            246.158 * cos(2.0 * dR - 2.0 * mpR) -
            152.138 * e * cos(2.0 * dR - mR - mpR) -
            170.733 * cos(2.0 * dR + mpR) -
            204.586 * e * cos(2.0 * dR - mR)

        val lonDeg = normDeg(lp + sumL)
        val latDeg = sumB
        val distanceKm = 385000.56 + sumR

        val lonRad = Math.toRadians(lonDeg)
        val latRad = Math.toRadians(latDeg)
        val epsRad = Math.toRadians(meanObliquityDeg(t))

        // Geocentric equatorial unit vector
        val xEq = cos(latRad) * cos(lonRad)
        val yEq = cos(latRad) * sin(lonRad) * cos(epsRad) - sin(latRad) * sin(epsRad)
        val zEq = cos(latRad) * sin(lonRad) * sin(epsRad) + sin(latRad) * cos(epsRad)

        val geoRaDeg = normDeg(Math.toDegrees(atan2(yEq, xEq)))
        val geoDecDeg = Math.toDegrees(asin(zEq.coerceIn(-1.0, 1.0)))

        // Topocentric parallax correction (shifts Moon up to ~1 deg depending on altitude)
        val lstDeg = AstronomyEngine.localSiderealTimeDeg(epochMillis, observer.longitudeDeg)
        val geoEnu = AstronomyEngine.raDecToEnu(geoRaDeg / 15.0, geoDecDeg, lstDeg, observer.latitudeDeg)
        val moonVecKm = geoEnu * distanceKm
        // Observer is at +EARTH_RADIUS_KM along local Up (+Z in ENU)
        val topoVecKm = Vec3(moonVecKm.x, moonVecKm.y, moonVecKm.z - EARTH_RADIUS_KM)
        val topoDistanceKm = topoVecKm.norm()
        val topoEnu = topoVecKm.normalized()
        val (az, alt) = AstronomyEngine.enuToAzAlt(topoEnu)

        // Convert topocentric ENU back to topocentric RA/Dec for display
        val (topoRaHours, topoDecDeg) = enuToRaDec(topoEnu, lstDeg, observer.latitudeDeg)

        // Illumination and phase relative to Sun
        val moonJ2000 = Vec3.fromRaDec(topoRaHours, topoDecDeg)
        val sunJ2000 = Vec3.fromRaDec(sun.raHours, sun.decDeg)
        val cosPsi = moonJ2000.dot(sunJ2000).coerceIn(-1.0, 1.0)
        val psiRad = acos(cosPsi)
        val sunDistKm = sun.distanceAu * 149_597_870.7
        val phaseAngleRad = atan2(sunDistKm * sin(psiRad), topoDistanceKm - sunDistKm * cosPsi)
        val illumination = ((1.0 + cos(phaseAngleRad)) * 0.5).coerceIn(0.0, 1.0)

        val eclElong = normDeg(lonDeg - sun.eclipticLonDeg)
        val isWaxing = eclElong < 180.0
        val lunarAgeDays = (eclElong / 360.0) * SYNODIC_MONTH_DAYS
        val phaseNameZh = classifyPhaseZh(eclElong, illumination)
        val angularDiameterDeg = Math.toDegrees(2.0 * asin((1737.4 / topoDistanceKm).coerceIn(0.0, 1.0)))
        val constName = lookupConstellationNameZh(topoRaHours, topoDecDeg)

        return MoonState(
            raHours = topoRaHours,
            decDeg = topoDecDeg,
            distanceKm = topoDistanceKm,
            angularDiameterDeg = angularDiameterDeg,
            illuminationFraction = illumination,
            phaseAngleDeg = Math.toDegrees(phaseAngleRad),
            elongationDeg = eclElong,
            lunarAgeDays = lunarAgeDays,
            isWaxing = isWaxing,
            phaseNameZh = phaseNameZh,
            enu = topoEnu,
            azimuthDeg = az,
            altitudeDeg = alt,
            constellationNameZh = constName
        )
    }

    private fun enuToRaDec(enu: Vec3, lstDeg: Double, latitudeDeg: Double): Pair<Double, Double> {
        val u = enu.normalized()
        val latRad = Math.toRadians(latitudeDeg)
        val sinLat = sin(latRad)
        val cosLat = cos(latRad)

        val sinDec = (u.z * sinLat + u.y * cosLat).coerceIn(-1.0, 1.0)
        val decRad = asin(sinDec)
        val hourAngleRad = atan2(-u.x, u.z * cosLat - u.y * sinLat)
        val raDeg = normDeg(lstDeg - Math.toDegrees(hourAngleRad))
        return Pair(raDeg / 15.0, Math.toDegrees(decRad))
    }

    private fun classifyPhaseZh(elongDeg: Double, illumination: Double): String {
        return when {
            illumination < 0.025 -> "新月"
            illumination > 0.975 -> "满月"
            elongDeg < 82.0 -> "蛾眉月"
            elongDeg < 98.0 -> "上弦月"
            elongDeg < 180.0 -> "盈凸月"
            elongDeg < 262.0 -> "亏凸月"
            elongDeg < 278.0 -> "下弦月"
            else -> "残月"
        }
    }

    private fun lookupConstellationNameZh(raHours: Double, decDeg: Double): String {
        val code = runCatching { Tycho2Catalog.constellationCodeAt(Vec3.fromRaDec(raHours, decDeg)) }.getOrNull()
        if (!code.isNullOrBlank()) {
            return StarCatalog.constellationById[code]?.nameZh ?: code
        }
        return ""
    }
}
