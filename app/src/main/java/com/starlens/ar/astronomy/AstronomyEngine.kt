package com.starlens.ar.astronomy

import kotlin.math.*

/**
 * Astronomical Coordinate & Camera Projection Engine.
 */
object AstronomyEngine {

    fun julianDate(epochMillis: Long): Double {
        return epochMillis / 86_400_000.0 + 2440587.5
    }

    fun localSiderealTimeDeg(epochMillis: Long, longitudeDeg: Double): Double {
        val jd = julianDate(epochMillis)
        val d = jd - 2451545.0
        val t = d / 36525.0
        val gmst = 280.46061837 + 360.98564736629 * d + 0.000387933 * t * t - (t * t * t) / 38710000.0
        var lst = (gmst + longitudeDeg) % 360.0
        if (lst < 0.0) lst += 360.0
        return lst
    }

    fun raDecToEnu(
        raHours: Double,
        decDeg: Double,
        lstDeg: Double,
        latitudeDeg: Double
    ): Vec3 {
        val raDeg = raHours * 15.0
        val hourAngleRad = Math.toRadians(lstDeg - raDeg)
        val decRad = Math.toRadians(decDeg)
        val latRad = Math.toRadians(latitudeDeg)

        val sinDec = sin(decRad)
        val cosDec = cos(decRad)
        val sinLat = sin(latRad)
        val cosLat = cos(latRad)
        val sinH = sin(hourAngleRad)
        val cosH = cos(hourAngleRad)

        val east = -cosDec * sinH
        val north = sinDec * cosLat - cosDec * sinLat * cosH
        val up = sinDec * sinLat + cosDec * cosLat * cosH
        return Vec3(east, north, up).normalized()
    }

    fun enuToAzAlt(enu: Vec3): Pair<Double, Double> {
        val u = enu.normalized()
        val altDeg = Math.toDegrees(asin(u.z.coerceIn(-1.0, 1.0)))
        var azDeg = Math.toDegrees(atan2(u.x, u.y))
        if (azDeg < 0.0) azDeg += 360.0
        return Pair(azDeg, altDeg)
    }

    fun attitudeFromAzAlt(azimuthDeg: Double, altitudeDeg: Double): CameraAttitude {
        val azRad = Math.toRadians(azimuthDeg)
        val altRad = Math.toRadians(altitudeDeg.coerceIn(-89.0, 89.0))
        val cosAlt = cos(altRad)
        val forward = Vec3(
            x = cosAlt * sin(azRad),
            y = cosAlt * cos(azRad),
            z = sin(altRad)
        ).normalized()

        val worldUp = Vec3(0.0, 0.0, 1.0)
        val right = forward.cross(worldUp).normalized()
        val up = right.cross(forward).normalized()
        return CameraAttitude(
            forward = forward,
            right = right,
            up = up,
            azimuthDeg = ((azimuthDeg % 360.0) + 360.0) % 360.0,
            altitudeDeg = altitudeDeg.coerceIn(-89.0, 89.0)
        )
    }

    fun attitudeFromSensorMatrix(r: FloatArray): CameraAttitude {
        val right = Vec3(r[0].toDouble(), r[3].toDouble(), r[6].toDouble()).normalized()
        val up = Vec3(r[1].toDouble(), r[4].toDouble(), r[7].toDouble()).normalized()
        val forward = Vec3(-r[2].toDouble(), -r[5].toDouble(), -r[8].toDouble()).normalized()
        val (az, alt) = enuToAzAlt(forward)
        return CameraAttitude(
            forward = forward,
            right = right,
            up = up,
            azimuthDeg = az,
            altitudeDeg = alt
        )
    }

    fun projectEnuToScreen(
        targetEnu: Vec3,
        attitude: CameraAttitude,
        screenWidth: Float,
        screenHeight: Float,
        horizontalFovDeg: Float,
        marginFactor: Float = 0.35f
    ): Pair<Float, Float>? {
        if (screenWidth <= 1f || screenHeight <= 1f) return null
        val cz = targetEnu.dot(attitude.forward)
        if (cz <= 0.08) return null

        val cx = targetEnu.dot(attitude.right)
        val cy = targetEnu.dot(attitude.up)

        val halfFovRad = Math.toRadians((horizontalFovDeg * 0.5f).toDouble())
        val focalPx = (screenWidth * 0.5f) / tan(halfFovRad).toFloat()

        val sx = screenWidth * 0.5f + (cx / cz).toFloat() * focalPx
        val sy = screenHeight * 0.5f - (cy / cz).toFloat() * focalPx

        val mx = screenWidth * marginFactor
        val my = screenHeight * marginFactor
        if (sx < -mx || sx > screenWidth + mx || sy < -my || sy > screenHeight + my) {
            return null
        }
        return Pair(sx, sy)
    }

    enum class FinderStatus { BELOW_HORIZON, OUT_OF_VIEW, IN_VIEW, LOCKED }

    fun finderStatus(
        target: Vec3, attitude: CameraAttitude, width: Float, height: Float,
        horizontalFovDeg: Float, reticleRadiusPx: Float
    ): FinderStatus {
        if (target.z < 0.0) return FinderStatus.BELOW_HORIZON
        val (x, y) = projectEnuToScreen(target, attitude, width, height, horizontalFovDeg, 0f)
            ?: return FinderStatus.OUT_OF_VIEW
        return if (hypot(x - width / 2, y - height / 2) <= reticleRadiusPx) {
            FinderStatus.LOCKED
        } else FinderStatus.IN_VIEW
    }

    data class SkyScene(
        val projectedStars: List<ProjectedStar>,
        val projectedConstellations: List<ProjectedConstellation>,
        val cardinalMarks: List<Triple<String, Float, Float>>,
        val horizonLinePoints: List<Pair<Float, Float>>,
        val centeredConstellation: Constellation?,
        val centeredStar: ProjectedStar?,
        val sunState: SunState,
        val moonState: MoonState,
        val projectedSun: ProjectedSun?,
        val projectedMoon: ProjectedMoon?,
        val isSunCentered: Boolean,
        val isMoonCentered: Boolean
    )

    fun computeSkyScene(
        epochMillis: Long,
        observer: ObserverLocation,
        attitude: CameraAttitude,
        screenWidth: Float,
        screenHeight: Float,
        horizontalFovDeg: Float,
        reticleRadiusPx: Float = min(screenWidth, screenHeight) * 0.09f
    ): SkyScene {
        val lstDeg = localSiderealTimeDeg(epochMillis, observer.longitudeDeg)

        // Adaptive magnitude limit based on zoom FOV so zooming in reveals deeper stars smoothly!
        val magCutoff = when {
            horizontalFovDeg < 35f -> 4.75f
            horizontalFovDeg < 55f -> 4.35f
            else -> 3.95f
        }

        val projectedStars = ArrayList<ProjectedStar>(256)
        var bestCenterStar: ProjectedStar? = null
        var bestCenterDistSq = Float.MAX_VALUE
        val centerX = screenWidth * 0.5f
        val centerY = screenHeight * 0.5f
        val reticleRadiusSq = reticleRadiusPx * reticleRadiusPx

        for (star in StarCatalog.arStars) {
            if (star.magnitude > magCutoff) break // arStars is sorted by magnitude ascending!
            val enu = raDecToEnu(star.raHours, star.decDeg, lstDeg, observer.latitudeDeg)
            val pt = projectEnuToScreen(enu, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.15f) ?: continue
            val (az, alt) = enuToAzAlt(enu)
            val constName = StarCatalog.constellationById[star.constellationId]?.nameZh ?: star.constellationId
            val ps = ProjectedStar(
                star = star,
                constellationNameZh = constName,
                screenX = pt.first,
                screenY = pt.second,
                altitudeDeg = alt,
                azimuthDeg = az
            )
            projectedStars.add(ps)

            val dx = pt.first - centerX
            val dy = pt.second - centerY
            val d2 = dx * dx + dy * dy
            if (enu.z >= 0 && d2 <= reticleRadiusSq && d2 < bestCenterDistSq) {
                bestCenterDistSq = d2
                bestCenterStar = ps
            }
        }

        // Project 88 constellations' stick-figure segments
        val projectedConstellations = ArrayList<ProjectedConstellation>(32)
        var centeredConstellation: Constellation? = null
        var bestConstellationDot = 0.0

        for (constellation in StarCatalog.constellations) {
            // Skip tiny rank-3 faint constellations when zoomed out wide unless aimed near them
            val cEnu = raDecToEnu(constellation.centerRaHours, constellation.centerDecDeg, lstDeg, observer.latitudeDeg)
            val dotCenter = cEnu.dot(attitude.forward)
            if (dotCenter < 0.15) continue
            if (constellation.rank == 3 && horizontalFovDeg > 65f && dotCenter < 0.90) continue

            if (dotCenter > bestConstellationDot &&
                finderStatus(cEnu, attitude, screenWidth, screenHeight, horizontalFovDeg, reticleRadiusPx) == FinderStatus.LOCKED
            ) {
                bestConstellationDot = dotCenter
                centeredConstellation = constellation
            }

            val segments = ArrayList<Pair<Pair<Float, Float>, Pair<Float, Float>>>()
            var sumX = 0f
            var sumY = 0f
            var cnt = 0
            for (seg in constellation.lineSegmentsRadec) {
                val e1 = raDecToEnu(seg[0], seg[1], lstDeg, observer.latitudeDeg)
                val e2 = raDecToEnu(seg[2], seg[3], lstDeg, observer.latitudeDeg)
                val p1 = projectEnuToScreen(e1, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.3f)
                val p2 = projectEnuToScreen(e2, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.3f)
                if (p1 != null && p2 != null) {
                    segments.add(p1 to p2)
                    sumX += p1.first + p2.first
                    sumY += p1.second + p2.second
                    cnt += 2
                }
            }

            if (segments.isNotEmpty()) {
                val cPt = projectEnuToScreen(cEnu, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.08f)
                val lx = cPt?.first ?: (sumX / cnt)
                val ly = cPt?.second ?: (sumY / cnt)
                projectedConstellations.add(
                    ProjectedConstellation(
                        constellation = constellation,
                        segments = segments,
                        labelX = lx,
                        labelY = ly,
                        isCentered = false
                    )
                )
            }
        }

        val finalConstellations = projectedConstellations.map { pc ->
            if (centeredConstellation != null && pc.constellation.id == centeredConstellation.id) {
                pc.copy(isCentered = true)
            } else {
                pc
            }
        }

        val cardinals = listOf(
            "北 N" to Vec3(0.0, 1.0, 0.0),
            "东北 NE" to Vec3(0.7071, 0.7071, 0.0),
            "东 E" to Vec3(1.0, 0.0, 0.0),
            "东南 SE" to Vec3(0.7071, -0.7071, 0.0),
            "南 S" to Vec3(0.0, -1.0, 0.0),
            "西南 SW" to Vec3(-0.7071, -0.7071, 0.0),
            "西 W" to Vec3(-1.0, 0.0, 0.0),
            "西北 NW" to Vec3(-0.7071, 0.7071, 0.0)
        )
        val cardinalMarks = cardinals.mapNotNull { (label, dir) ->
            projectEnuToScreen(dir, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.05f)?.let { (x, y) ->
                Triple(label, x, y)
            }
        }

        val horizonPts = ArrayList<Pair<Float, Float>>()
        for (deg in 0..360 step 5) {
            val rad = Math.toRadians(deg.toDouble())
            val dir = Vec3(sin(rad), cos(rad), 0.0)
            val pt = projectEnuToScreen(dir, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.25f)
            if (pt != null) horizonPts.add(pt)
        }

        val sunState = SolarLunarEphemeris.computeSun(epochMillis, observer)
        val moonState = SolarLunarEphemeris.computeMoon(epochMillis, observer, sunState)

        val projectedSun = projectEnuToScreen(sunState.enu, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.18f)?.let { (sx, sy) ->
            ProjectedSun(state = sunState, screenX = sx, screenY = sy)
        }
        val projectedMoon = projectEnuToScreen(moonState.enu, attitude, screenWidth, screenHeight, horizontalFovDeg, 0.18f)?.let { (mx, my) ->
            // Tangent direction from Moon toward Sun on the celestial sphere, projected into screen coordinates
            val m = moonState.enu
            val s = sunState.enu
            val tangent = (s - m * s.dot(m)).normalized()
            val dirX = tangent.dot(attitude.right)
            val dirY = -tangent.dot(attitude.up)
            val brightAngleRad = atan2(dirY, dirX).toFloat()
            ProjectedMoon(
                state = moonState,
                screenX = mx,
                screenY = my,
                brightLimbScreenAngleRad = brightAngleRad
            )
        }

        fun isCentered(enu: Vec3) =
            finderStatus(enu, attitude, screenWidth, screenHeight, horizontalFovDeg, reticleRadiusPx) == FinderStatus.LOCKED

        val isMoonCentered = isCentered(moonState.enu)
        val isSunCentered = !isMoonCentered && isCentered(sunState.enu)

        return SkyScene(
            projectedStars = projectedStars,
            projectedConstellations = finalConstellations,
            cardinalMarks = cardinalMarks,
            horizonLinePoints = horizonPts,
            centeredConstellation = bestCenterStar?.let { StarCatalog.constellationById[it.star.constellationId] }
                ?: centeredConstellation,
            centeredStar = bestCenterStar,
            sunState = sunState,
            moonState = moonState,
            projectedSun = projectedSun,
            projectedMoon = projectedMoon,
            isSunCentered = isSunCentered,
            isMoonCentered = isMoonCentered
        )
    }

    fun compassLabel(azDeg: Double): String {
        val dirs = arrayOf("正北", "东北", "正东", "东南", "正南", "西南", "正西", "西北")
        val idx = (((azDeg + 22.5) % 360.0) / 45.0).toInt().coerceIn(0, 7)
        return dirs[idx]
    }
}
