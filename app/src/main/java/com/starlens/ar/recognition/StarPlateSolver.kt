package com.starlens.ar.recognition

import com.starlens.ar.astronomy.Constellation
import com.starlens.ar.astronomy.StarCatalog
import com.starlens.ar.astronomy.StarEntry
import com.starlens.ar.astronomy.Tycho2Catalog
import com.starlens.ar.astronomy.Vec3
import java.util.Locale
import kotlin.math.*

/**
 * User-selectable or EXIF-derived Field-of-View (horizontal FOV in degrees) constraint for plate solving.
 * Restricting [minFovDeg]..[maxFovDeg] eliminates cross-scale quad hash collisions and boosts accuracy on blurry/cropped photos!
 */
data class FovRangeOption(
    val id: String,
    val label: String,
    val subtitle: String,
    val minFovDeg: Double,
    val maxFovDeg: Double
) {
    companion object {
        const val CUSTOM_MIN_FOV_DEG = 0.0
        const val CUSTOM_MAX_FOV_DEG = 115.0
        private const val EXP_SLIDER_BASE = 1.5

        val AUTO = FovRangeOption("auto", "自动盲解", "全视场 0°~115°", 0.0, 115.0)
        val ULTRA_WIDE = FovRangeOption("ultrawide", "超广角", "80°~115° (12~16mm)", 78.0, 118.0)
        val PHONE_MAIN = FovRangeOption("phone_main", "手机主摄", "50°~78° (22~28mm)", 48.0, 80.0)
        val STANDARD = FovRangeOption("standard", "标准/人像", "26°~52° (35~70mm)", 25.0, 54.0)
        val TELEPHOTO = FovRangeOption("telephoto", "长焦深空", "5°~26° (85~350mm)", 5.0, 27.0)

        val presets: List<FovRangeOption> = listOf(AUTO, ULTRA_WIDE, PHONE_MAIN, STANDARD, TELEPHOTO)

        /**
         * Maps normalized slider position [fraction] in [0, 1] to FOV in [0°, 115°] on a shifted exponential axis:
         * fov(t) = base * ((maxFov / base + 1)^t - 1).
         * Values < 3° preserve 1 decimal place (0.1° step); values >= 3° snap to integers.
         */
        fun sliderPositionToFov(fraction: Float): Double {
            val t = fraction.toDouble().coerceIn(0.0, 1.0)
            val k = CUSTOM_MAX_FOV_DEG / EXP_SLIDER_BASE + 1.0
            val raw = EXP_SLIDER_BASE * (k.pow(t) - 1.0)
            return when {
                raw <= 0.05 -> 0.0
                raw < 3.0 -> ((raw * 10.0).roundToInt() / 10.0).coerceAtMost(2.9)
                else -> raw.roundToInt().toDouble().coerceIn(3.0, CUSTOM_MAX_FOV_DEG)
            }
        }

        /** Inverse of [sliderPositionToFov]: maps FOV in [0°, 115°] back to normalized slider position [0, 1]. */
        fun fovToSliderPosition(fovDeg: Double): Float {
            val clamped = fovDeg.coerceIn(CUSTOM_MIN_FOV_DEG, CUSTOM_MAX_FOV_DEG)
            val k = CUSTOM_MAX_FOV_DEG / EXP_SLIDER_BASE + 1.0
            return (ln(clamped / EXP_SLIDER_BASE + 1.0) / ln(k)).toFloat().coerceIn(0f, 1f)
        }

        /** Formats FOV degrees: `0°` at zero, 1 decimal place when < 3° (e.g. `1.5°`), integer when >= 3°. */
        fun formatFovDeg(fovDeg: Double): String {
            val v = fovDeg.coerceAtLeast(0.0)
            return when {
                v <= 0.0 -> "0°"
                v < 3.0 -> "%.1f°".format(Locale.US, v)
                else -> "${v.roundToInt()}°"
            }
        }

        fun custom(targetFovDeg: Double, toleranceRatio: Double = 0.18): FovRangeOption {
            val clamped = targetFovDeg.coerceIn(CUSTOM_MIN_FOV_DEG, CUSTOM_MAX_FOV_DEG)
            val effTol = if (clamped <= 8.0) max(toleranceRatio, 0.25) else toleranceRatio
            val minF = (clamped * (1.0 - effTol)).coerceIn(CUSTOM_MIN_FOV_DEG, CUSTOM_MAX_FOV_DEG)
            val maxF = if (clamped < 3.0) {
                (clamped * (1.0 + effTol)).coerceAtLeast(minF + 0.5).coerceAtMost(125.0)
            } else {
                (clamped * (1.0 + effTol)).coerceIn(minF + 2.0, 125.0)
            }
            return FovRangeOption(
                id = "custom",
                label = "自定义 ${formatFovDeg(clamped)}",
                subtitle = "${formatFovDeg(minF)}~${formatFovDeg(maxF)}",
                minFovDeg = minF,
                maxFovDeg = maxF
            )
        }
    }
}

data class IdentifiedPhotoStar(
    val star: StarEntry,
    val constellation: Constellation,
    val normX: Float,
    val normY: Float,
    val detectedBlob: DetectedStarBlob?,
    val pixelErrorPx: Float
)

data class FieldPhotoStar(
    val normX: Float,
    val normY: Float,
    val raHours: Double,
    val decDeg: Double,
    val constellation: Constellation,
    val flux: Float
)

data class PhotoConstellationOverlay(
    val constellation: Constellation,
    val segments: List<Pair<Pair<Float, Float>, Pair<Float, Float>>>,
    val labelNormX: Float,
    val labelNormY: Float,
    val matchedStarCount: Int
)

/** Resolve each visible stick-figure vertex once, in sky coordinates rather than image pixels. */
internal class PhotoLineAnchors(
    private val catalog: List<StarEntry>,
    identified: List<IdentifiedPhotoStar>
) {
    private val observedById = identified.associateBy { it.star.id }
    private val anchors = HashMap<Vec3, Pair<Float, Float>>()

    // The rounded Stellarium vertices differ from the bundled Tycho positions by up to 33.4 arcsec.
    private val minDot = cos(Math.toRadians(0.01))

    fun resolve(direction: Vec3, projected: Pair<Float, Float>): Pair<Float, Float> =
        anchors.getOrPut(direction) {
            // Search the full cone first so an undetected vertex doesn't snap to a nearby detection.
            var bestDot = minDot
            var closest: StarEntry? = null
            for (star in catalog) {
                val dot = star.j2000Vec.dot(direction)
                if (dot > bestDot) {
                    bestDot = dot
                    closest = star
                }
            }
            val match = closest?.let { observedById[it.id] }
            if (match != null) match.normX to match.normY else projected
        }
}

data class SolveProgress(
    val fraction: Float,
    val currentStageLabel: String,
    val completedRanges: List<String>,
    val estimatedRemainingSec: Double
)

data class PhotoSolveResult(
    val isSolved: Boolean,
    val imageWidth: Int,
    val imageHeight: Int,
    val statusMessage: String,
    val centerRaHours: Double,
    val centerDecDeg: Double,
    val horizontalFovDeg: Double,
    val catalogDepthMag: Float,
    val detectedBlobCount: Int,
    val identifiedStars: List<IdentifiedPhotoStar>,
    val fieldStars: List<FieldPhotoStar>,
    val constellationOverlays: List<PhotoConstellationOverlay>,
    val constellationsSummary: List<Pair<Constellation, Int>>
) {
    // Measured on the actual image used by the solver, which may be downsampled.
    val medianPixelErrorPx: Float? = identifiedStars.map { it.pixelErrorPx }.sorted().let { errors ->
        if (errors.isEmpty()) null else (errors[(errors.size - 1) / 2] + errors[errors.size / 2]) * 0.5f
    }
}

/**
 * Dual-Tier Astrometric Plate Solver v2.1 (Hipparcos Complete Bright Layer + Tycho-2 Deep-Sky Spatial Layer).
 *
 * Key Architectural Guarantees:
 * 1. Physical Index Isolation:
 *    - [wideQuadBuckets] uses ONLY ~335 pure bright stars (V <= 4.35) for FOV >= 22°, preventing 5th-mag hash collisions.
 *    - [teleQuadBuckets] is physically separate and ONLY queried when FOV < 26° (telephoto / narrow deep-sky).
 * 2. Explicit FOV Variable ([FovRangeOption]): narrows trial FOVs, tightens quad scale gates (`angleAB`), and rejects out-of-band focal lengths.
 * 3. Density-Calibrated Photometric Limiting-Magnitude Cap: matches at most `~1.65 * detectedBlobs` brightest in-frame stars,
 *    eliminating false 8th-magnitude Tycho-2 hijacking on smartphone photos while unlocking V<=10.0 on deep exposures!
 */
object StarPlateSolver {

    private data class CatalogQuad(
        val idxA: Int,
        val idxB: Int,
        val idxC: Int,
        val idxD: Int,
        val xC: Float,
        val yC: Float,
        val xD: Float,
        val yD: Float,
        val angleABDeg: Float
    )

    private data class CatalogTriangle(
        val idxA: Int,
        val idxB: Int,
        val idxC: Int,
        val ratioBC: Float,
        val ratioAC: Float,
        val signedOrientation: Int,
        val maxAngleDeg: Float
    )

    /** Pure bright index (~335 stars, V <= 4.35) for wide/standard camera photos (FOV >= 22°). Zero faint quad pollution! */
    private val wideIndexStars: List<StarEntry> by lazy {
        val all = StarCatalog.allStars
        val chosenIds = HashSet<String>(400)
        val result = ArrayList<StarEntry>(350)

        for (s in all) {
            if (result.size >= 260) break
            if (chosenIds.add(s.id)) result.add(s)
        }

        val sectorCounts = IntArray(32)
        for (s in result) {
            val raBin = ((s.raHours / 24.0) * 8.0).toInt().coerceIn(0, 7)
            val decBin = (((s.decDeg + 90.0) / 180.0) * 4.0).toInt().coerceIn(0, 3)
            sectorCounts[decBin * 8 + raBin]++
        }
        for (s in all) {
            if (s.magnitude > 4.45f) break
            val raBin = ((s.raHours / 24.0) * 8.0).toInt().coerceIn(0, 7)
            val decBin = (((s.decDeg + 90.0) / 180.0) * 4.0).toInt().coerceIn(0, 3)
            val sec = decBin * 8 + raBin
            if (sectorCounts[sec] < 10 && chosenIds.add(s.id)) {
                result.add(s)
                sectorCounts[sec]++
            }
        }
        result.sortedBy { it.magnitude }
    }

    /** Dedicated narrow-field index (~900 stars across 72 sky sectors down to V <= 5.3) ONLY for telephoto FOV < 26°! */
    private val teleIndexStars: List<StarEntry> by lazy {
        val all = StarCatalog.allStars
        val chosenIds = HashSet<String>(1024)
        val result = ArrayList<StarEntry>(940)

        for (s in all) {
            if (result.size >= 300) break
            if (chosenIds.add(s.id)) result.add(s)
        }

        val sectorCounts = IntArray(72)
        for (s in result) {
            val raBin = ((s.raHours / 24.0) * 12.0).toInt().coerceIn(0, 11)
            val decBin = (((s.decDeg + 90.0) / 180.0) * 6.0).toInt().coerceIn(0, 5)
            sectorCounts[decBin * 12 + raBin]++
        }
        for (s in all) {
            if (s.magnitude > 5.35f) break
            val raBin = ((s.raHours / 24.0) * 12.0).toInt().coerceIn(0, 11)
            val decBin = (((s.decDeg + 90.0) / 180.0) * 6.0).toInt().coerceIn(0, 5)
            val sec = decBin * 12 + raBin
            if (sectorCounts[sec] < 13 && chosenIds.add(s.id)) {
                result.add(s)
                sectorCounts[sec]++
            }
        }
        result.sortedBy { it.magnitude }
    }

    /** Clean verification catalog for wide/standard photos (V <= 4.90, ~1,500 complete Hipparcos stars). */
    private val wideVerifyStars: List<StarEntry> by lazy {
        StarCatalog.allStars.filter { it.magnitude <= 4.90f }
    }

    private const val HASH_BINS = 16

    private val wideQuadBuckets: Array<MutableList<CatalogQuad>?> by lazy { buildWideQuadIndex() }
    private val teleQuadBuckets: Array<MutableList<CatalogQuad>?> by lazy { buildTeleQuadIndex() }
    @Volatile
    private var deepNarrowReady: Boolean = false
    private val deepNarrowIndex: DeepNarrowQuadIndex by lazy {
        buildDeepNarrowQuadIndex().also { deepNarrowReady = true }
    }
    private val catalogTriangles: List<CatalogTriangle> by lazy { buildTriangleIndex() }

    /**
     * Compact CSR primitive-array quad hash index over ~37k uniformly distributed Tycho-2 stars (V <= 8.5)
     * with scale-matched neighbor radius (0.35°..2.4°), enabling fast offline blind solving for 0.5°..9° telescope/eyepiece FOVs.
     */
    private class DeepNarrowQuadIndex(
        val stars: List<StarEntry>,
        val qA: IntArray,
        val qB: IntArray,
        val qC: IntArray,
        val qD: IntArray,
        val qXC: FloatArray,
        val qYC: FloatArray,
        val qXD: FloatArray,
        val qYD: FloatArray,
        val qAng: FloatArray,
        val bucketOffsets: IntArray,
        val bucketOrder: IntArray
    )

    private fun hashBin(v: Float, minVal: Float, maxVal: Float): Int {
        val norm = (v - minVal) / (maxVal - minVal)
        return (norm * HASH_BINS).toInt().coerceIn(0, HASH_BINS - 1)
    }

    private fun bucketKey(b0: Int, b1: Int, b2: Int, b3: Int): Int {
        return (((b0 * HASH_BINS + b1) * HASH_BINS + b2) * HASH_BINS) + b3
    }

    private data class ComputedQuad(
        val posA: Int,
        val posB: Int,
        val posC: Int,
        val posD: Int,
        val xC: Float,
        val yC: Float,
        val xD: Float,
        val yD: Float,
        val angleABDeg: Float
    )

    private fun computeCanonicalQuad(
        vecs: Array<Vec3>,
        i0: Int,
        i1: Int,
        i2: Int,
        i3: Int,
        minAngleDeg: Float = 3.8f,
        maxAngleDeg: Float = 62.0f
    ): ComputedQuad? {
        val ids = intArrayOf(i0, i1, i2, i3)
        var minDot = 2.0
        var pA = 0
        var pB = 1
        for (a in 0 until 4) {
            for (b in a + 1 until 4) {
                val d = vecs[ids[a]].dot(vecs[ids[b]])
                if (d < minDot) {
                    minDot = d
                    pA = a
                    pB = b
                }
            }
        }
        val angleDeg = Math.toDegrees(acos(minDot.coerceIn(-1.0, 1.0))).toFloat()
        if (angleDeg < minAngleDeg || angleDeg > maxAngleDeg) return null

        var o0 = -1
        var o1 = -1
        for (idx in 0 until 4) {
            if (idx != pA && idx != pB) {
                if (o0 < 0) o0 = idx else o1 = idx
            }
        }

        var idA = ids[pA]
        var idB = ids[pB]
        var idC = ids[o0]
        var idD = ids[o1]

        val vA = vecs[idA]
        val vB = vecs[idB]
        val mid = (vA + vB).normalized()

        val dA = vA.dot(mid)
        val dB = vB.dot(mid)
        val dC = vecs[idC].dot(mid)
        val dD = vecs[idD].dot(mid)
        if (dA <= 0.3 || dB <= 0.3 || dC <= 0.3 || dD <= 0.3) return null

        val tA = vA * (1.0 / dA) - mid
        val tB = vB * (1.0 / dB) - mid
        val tC = vecs[idC] * (1.0 / dC) - mid
        val tD = vecs[idD] * (1.0 / dD) - mid

        val u = tB - tA
        val uNormSq = u.dot(u)
        if (uNormSq < 1e-8) return null
        val v = mid.cross(u)

        var xC = (tC - tA).dot(u) / uNormSq
        var yC = (tC - tA).dot(v) / uNormSq
        var xD = (tD - tA).dot(u) / uNormSq
        var yD = (tD - tA).dot(v) / uNormSq

        val dcSq = (xC - 0.5) * (xC - 0.5) + yC * yC
        val ddSq = (xD - 0.5) * (xD - 0.5) + yD * yD
        if (dcSq > 0.30 || ddSq > 0.30) return null

        if (xC + xD > 1.0) {
            val tmpAB = idA; idA = idB; idB = tmpAB
            xC = 1.0 - xC; yC = -yC
            xD = 1.0 - xD; yD = -yD
        }

        if (xC > xD) {
            val tmpCD = idC; idC = idD; idD = tmpCD
            val tx = xC; xC = xD; xD = tx
            val ty = yC; yC = yD; yD = ty
        }

        return ComputedQuad(
            posA = idA, posB = idB, posC = idC, posD = idD,
            xC = xC.toFloat(), yC = yC.toFloat(), xD = xD.toFloat(), yD = yD.toFloat(),
            angleABDeg = angleDeg
        )
    }

    private fun buildWideQuadIndex(): Array<MutableList<CatalogQuad>?> {
        val buckets = arrayOfNulls<MutableList<CatalogQuad>>(HASH_BINS * HASH_BINS * HASH_BINS * HASH_BINS)
        val n = wideIndexStars.size
        val vecs = Array(n) { wideIndexStars[it].j2000Vec }
        val seenKeys = HashSet<Long>(36_000)

        for (anchor in 0 until n) {
            val fineNbrs = ArrayList<Int>(7)
            val medNbrs = ArrayList<Int>(8)
            val wideNbrs = ArrayList<Int>(7)

            for (j in 0 until n) {
                if (j == anchor) continue
                val ang = vecs[anchor].angularSeparationDeg(vecs[j])
                if (ang in 4.0..16.5 && fineNbrs.size < 7) fineNbrs.add(j)
                if (ang in 12.0..33.0 && medNbrs.size < 8) medNbrs.add(j)
                if (ang in 24.0..58.0 && wideNbrs.size < 7) wideNbrs.add(j)
            }

            for (neighbors in listOf(fineNbrs, medNbrs, wideNbrs)) {
                insertNeighborQuads(buckets, vecs, anchor, neighbors, seenKeys, minAng = 3.8f, maxAng = 62.0f)
            }
        }
        return buckets
    }

    private fun buildTeleQuadIndex(): Array<MutableList<CatalogQuad>?> {
        val buckets = arrayOfNulls<MutableList<CatalogQuad>>(HASH_BINS * HASH_BINS * HASH_BINS * HASH_BINS)
        val n = teleIndexStars.size
        val vecs = Array(n) { teleIndexStars[it].j2000Vec }
        val seenKeys = HashSet<Long>(36_000)

        for (anchor in 0 until n) {
            val teleNbrs = ArrayList<Int>(8)
            for (j in 0 until n) {
                if (j == anchor) continue
                val ang = vecs[anchor].angularSeparationDeg(vecs[j])
                if (ang in 1.2..11.5 && teleNbrs.size < 8) teleNbrs.add(j)
            }
            insertNeighborQuads(buckets, vecs, anchor, teleNbrs, seenKeys, minAng = 1.2f, maxAng = 14.0f)
        }
        return buckets
    }

    private fun buildDeepNarrowQuadIndex(): DeepNarrowQuadIndex {
        val allDeep = Tycho2Catalog.extractAllSkyBrightStars(8.5f)
        val raCells = 180
        val decCells = 90
        val cellCnt = IntArray(raCells * decCells)
        val idxStars = ArrayList<StarEntry>(38_000)
        val grid = Array(72 * 36) { ArrayList<Int>(16) }

        for (s in allDeep) {
            val raDeg = s.raHours * 15.0
            val decDeg = s.decDeg
            val rc = (raDeg / 2.0).toInt().coerceIn(0, raCells - 1)
            val dc = ((decDeg + 90.0) / 2.0).toInt().coerceIn(0, decCells - 1)
            val cid = dc * raCells + rc
            if (cellCnt[cid] >= 3) continue
            cellCnt[cid]++
            val id = idxStars.size
            idxStars.add(s)
            val gRa = (raDeg / 5.0).toInt().coerceIn(0, 71)
            val gDec = ((decDeg + 90.0) / 5.0).toInt().coerceIn(0, 35)
            grid[gDec * 72 + gRa].add(id)
        }

        val n = idxStars.size
        val vx = DoubleArray(n)
        val vy = DoubleArray(n)
        val vz = DoubleArray(n)
        for (i in 0 until n) {
            val v = idxStars[i].j2000Vec
            vx[i] = v.x
            vy[i] = v.y
            vz[i] = v.z
        }

        var cap = 420_000
        var qA = IntArray(cap)
        var qB = IntArray(cap)
        var qC = IntArray(cap)
        var qD = IntArray(cap)
        var qXC = FloatArray(cap)
        var qYC = FloatArray(cap)
        var qXD = FloatArray(cap)
        var qYD = FloatArray(cap)
        var qAng = FloatArray(cap)
        var qBucket = IntArray(cap)
        var qCount = 0

        val seen = HashSet<Long>(420_000)
        val minCos = cos(Math.toRadians(2.45))
        val maxCos = cos(Math.toRadians(0.32))
        val cand = ArrayList<Int>(32)
        val ids = IntArray(4)
        val s4 = IntArray(4)

        for (a in 0 until n) {
            val sa = idxStars[a]
            val gRa = ((sa.raHours * 15.0) / 5.0).toInt().coerceIn(0, 71)
            val gDec = ((sa.decDeg + 90.0) / 5.0).toInt().coerceIn(0, 35)
            val raSpan = when {
                abs(sa.decDeg) > 75.0 -> 36
                abs(sa.decDeg) > 55.0 -> 2
                else -> 1
            }

            cand.clear()
            for (dd in -1..1) {
                val nd = gDec + dd
                if (nd !in 0 until 36) continue
                for (dr in -raSpan..raSpan) {
                    val nr = (gRa + dr + 72) % 72
                    val cellList = grid[nd * 72 + nr]
                    for (idx in cellList.indices) {
                        val j = cellList[idx]
                        if (j == a) continue
                        val dot = vx[a] * vx[j] + vy[a] * vy[j] + vz[a] * vz[j]
                        if (dot in minCos..maxCos) cand.add(j)
                    }
                }
            }
            if (cand.size < 3) continue
            cand.sort()
            val m = min(7, cand.size)

            for (i in 0 until m - 2) {
                for (j in i + 1 until m - 1) {
                    for (k in j + 1 until m) {
                        ids[0] = a
                        ids[1] = cand[i]
                        ids[2] = cand[j]
                        ids[3] = cand[k]
                        s4[0] = ids[0]; s4[1] = ids[1]; s4[2] = ids[2]; s4[3] = ids[3]
                        s4.sort()
                        val key = (s4[0].toLong() shl 48) or (s4[1].toLong() shl 32) or (s4[2].toLong() shl 16) or s4[3].toLong()
                        if (!seen.add(key)) continue

                        var minD = 2.0
                        var pA = 0
                        var pB = 1
                        for (u in 0 until 4) {
                            for (w in u + 1 until 4) {
                                val d = vx[ids[u]] * vx[ids[w]] + vy[ids[u]] * vy[ids[w]] + vz[ids[u]] * vz[ids[w]]
                                if (d < minD) {
                                    minD = d
                                    pA = u
                                    pB = w
                                }
                            }
                        }
                        val angDeg = Math.toDegrees(acos(minD.coerceIn(-1.0, 1.0))).toFloat()
                        if (angDeg < 0.35f || angDeg > 3.6f) continue

                        var o0 = -1
                        var o1 = -1
                        for (u in 0 until 4) {
                            if (u != pA && u != pB) {
                                if (o0 < 0) o0 = u else o1 = u
                            }
                        }
                        var idA = ids[pA]
                        var idB = ids[pB]
                        var idC = ids[o0]
                        var idD = ids[o1]

                        var mx = vx[idA] + vx[idB]
                        var my = vy[idA] + vy[idB]
                        var mz = vz[idA] + vz[idB]
                        val ml = sqrt(mx * mx + my * my + mz * mz)
                        if (ml < 1e-12) continue
                        mx /= ml; my /= ml; mz /= ml

                        val dA = vx[idA] * mx + vy[idA] * my + vz[idA] * mz
                        val dB = vx[idB] * mx + vy[idB] * my + vz[idB] * mz
                        val dC = vx[idC] * mx + vy[idC] * my + vz[idC] * mz
                        val dD = vx[idD] * mx + vy[idD] * my + vz[idD] * mz
                        if (dA <= 0.3 || dB <= 0.3 || dC <= 0.3 || dD <= 0.3) continue

                        val tAx = vx[idA] / dA - mx; val tAy = vy[idA] / dA - my; val tAz = vz[idA] / dA - mz
                        val tBx = vx[idB] / dB - mx; val tBy = vy[idB] / dB - my; val tBz = vz[idB] / dB - mz
                        val tCx = vx[idC] / dC - mx; val tCy = vy[idC] / dC - my; val tCz = vz[idC] / dC - mz
                        val tDx = vx[idD] / dD - mx; val tDy = vy[idD] / dD - my; val tDz = vz[idD] / dD - mz

                        val ux = tBx - tAx; val uy = tBy - tAy; val uz = tBz - tAz
                        val u2 = ux * ux + uy * uy + uz * uz
                        if (u2 < 1e-10) continue
                        val pvx = my * uz - mz * uy
                        val pvy = mz * ux - mx * uz
                        val pvz = mx * uy - my * ux

                        var xC = ((tCx - tAx) * ux + (tCy - tAy) * uy + (tCz - tAz) * uz) / u2
                        var yC = ((tCx - tAx) * pvx + (tCy - tAy) * pvy + (tCz - tAz) * pvz) / u2
                        var xD = ((tDx - tAx) * ux + (tDy - tAy) * uy + (tDz - tAz) * uz) / u2
                        var yD = ((tDx - tAx) * pvx + (tDy - tAy) * pvy + (tDz - tAz) * pvz) / u2

                        if ((xC - 0.5) * (xC - 0.5) + yC * yC > 0.30 || (xD - 0.5) * (xD - 0.5) + yD * yD > 0.30) continue
                        if (xC + xD > 1.0) {
                            val tmp = idA; idA = idB; idB = tmp
                            xC = 1.0 - xC; yC = -yC
                            xD = 1.0 - xD; yD = -yD
                        }
                        if (xC > xD) {
                            val tmp = idC; idC = idD; idD = tmp
                            val tx = xC; xC = xD; xD = tx
                            val ty = yC; yC = yD; yD = ty
                        }

                        if (qCount >= cap) {
                            cap *= 2
                            qA = qA.copyOf(cap); qB = qB.copyOf(cap); qC = qC.copyOf(cap); qD = qD.copyOf(cap)
                            qXC = qXC.copyOf(cap); qYC = qYC.copyOf(cap); qXD = qXD.copyOf(cap); qYD = qYD.copyOf(cap)
                            qAng = qAng.copyOf(cap); qBucket = qBucket.copyOf(cap)
                        }
                        val fxC = xC.toFloat(); val fyC = yC.toFloat()
                        val fxD = xD.toFloat(); val fyD = yD.toFloat()
                        qA[qCount] = idA; qB[qCount] = idB; qC[qCount] = idC; qD[qCount] = idD
                        qXC[qCount] = fxC; qYC[qCount] = fyC; qXD[qCount] = fxD; qYD[qCount] = fyD
                        qAng[qCount] = angDeg
                        qBucket[qCount] = bucketKey(
                            hashBin(fxC, -0.05f, 1.05f),
                            hashBin(fyC, -0.56f, 0.56f),
                            hashBin(fxD, -0.05f, 1.05f),
                            hashBin(fyD, -0.56f, 0.56f)
                        )
                        qCount++
                    }
                }
            }
        }

        val numBuckets = HASH_BINS * HASH_BINS * HASH_BINS * HASH_BINS
        val counts = IntArray(numBuckets)
        for (i in 0 until qCount) counts[qBucket[i]]++
        val offsets = IntArray(numBuckets + 1)
        for (i in 0 until numBuckets) offsets[i + 1] = offsets[i] + counts[i]
        val order = IntArray(qCount)
        val cursor = offsets.copyOf()
        for (i in 0 until qCount) {
            order[cursor[qBucket[i]]++] = i
        }

        return DeepNarrowQuadIndex(
            stars = idxStars,
            qA = qA.copyOf(qCount),
            qB = qB.copyOf(qCount),
            qC = qC.copyOf(qCount),
            qD = qD.copyOf(qCount),
            qXC = qXC.copyOf(qCount),
            qYC = qYC.copyOf(qCount),
            qXD = qXD.copyOf(qCount),
            qYD = qYD.copyOf(qCount),
            qAng = qAng.copyOf(qCount),
            bucketOffsets = offsets,
            bucketOrder = order
        )
    }

    private fun insertNeighborQuads(
        buckets: Array<MutableList<CatalogQuad>?>,
        vecs: Array<Vec3>,
        anchor: Int,
        neighbors: List<Int>,
        seenKeys: HashSet<Long>,
        minAng: Float,
        maxAng: Float
    ) {
        val m = neighbors.size
        if (m < 3) return
        for (a in 0 until m - 2) {
            for (b in a + 1 until m - 1) {
                for (c in b + 1 until m) {
                    val s0 = anchor
                    val s1 = neighbors[a]
                    val s2 = neighbors[b]
                    val s3 = neighbors[c]
                    val sorted4 = intArrayOf(s0, s1, s2, s3).apply { sort() }
                    val setKey = (sorted4[0].toLong() shl 45) or
                        (sorted4[1].toLong() shl 30) or
                        (sorted4[2].toLong() shl 15) or
                        sorted4[3].toLong()
                    if (!seenKeys.add(setKey)) continue

                    val cq = computeCanonicalQuad(vecs, s0, s1, s2, s3, minAng, maxAng) ?: continue
                    val b0 = hashBin(cq.xC, -0.05f, 1.05f)
                    val b1 = hashBin(cq.yC, -0.56f, 0.56f)
                    val b2 = hashBin(cq.xD, -0.05f, 1.05f)
                    val b3 = hashBin(cq.yD, -0.56f, 0.56f)
                    val bk = bucketKey(b0, b1, b2, b3)
                    val list = buckets[bk] ?: ArrayList<CatalogQuad>(4).also { buckets[bk] = it }
                    list.add(
                        CatalogQuad(
                            idxA = cq.posA, idxB = cq.posB, idxC = cq.posC, idxD = cq.posD,
                            xC = cq.xC, yC = cq.yC, xD = cq.xD, yD = cq.yD,
                            angleABDeg = cq.angleABDeg
                        )
                    )
                }
            }
        }
    }

    private fun buildTriangleIndex(): List<CatalogTriangle> {
        val topCount = min(150, wideIndexStars.size)
        val vecs = Array(topCount) { wideIndexStars[it].j2000Vec }
        val tris = ArrayList<CatalogTriangle>(10_000)
        val seen = HashSet<Int>(14_000)

        for (i in 0 until topCount) {
            val nbrs = ArrayList<Int>()
            for (j in 0 until topCount) {
                if (j == i) continue
                val ang = vecs[i].angularSeparationDeg(vecs[j])
                if (ang in 3.5..48.0) {
                    nbrs.add(j)
                    if (nbrs.size >= 9) break
                }
            }
            for (a in 0 until nbrs.size - 1) {
                for (b in a + 1 until nbrs.size) {
                    val s = intArrayOf(i, nbrs[a], nbrs[b]).apply { sort() }
                    val key = (s[0] shl 16) or (s[1] shl 8) or s[2]
                    if (!seen.add(key)) continue
                    val ct = makeTriangle(vecs, s[0], s[1], s[2]) ?: continue
                    tris.add(ct)
                }
            }
        }
        return tris
    }

    private fun makeTriangle(vecs: Array<Vec3>, i0: Int, i1: Int, i2: Int): CatalogTriangle? {
        val d01 = vecs[i0].angularSeparationDeg(vecs[i1])
        val d12 = vecs[i1].angularSeparationDeg(vecs[i2])
        val d20 = vecs[i2].angularSeparationDeg(vecs[i0])

        data class SideOpp(val len: Double, val oppIdx: Int)
        val sides = listOf(SideOpp(d01, i2), SideOpp(d12, i0), SideOpp(d20, i1)).sortedByDescending { it.len }

        val maxLen = sides[0].len
        val midLen = sides[1].len
        val minLen = sides[2].len
        if (maxLen < 3.5 || maxLen > 52.0 || minLen < 1.0) return null

        val idxC = sides[0].oppIdx
        val idxA = sides[1].oppIdx
        val idxB = sides[2].oppIdx

        val sign = if (vecs[idxA].cross(vecs[idxB]).dot(vecs[idxC]) >= 0.0) 1 else -1
        return CatalogTriangle(
            idxA = idxA, idxB = idxB, idxC = idxC,
            ratioBC = (midLen / maxLen).toFloat(),
            ratioAC = (minLen / maxLen).toFloat(),
            signedOrientation = sign,
            maxAngleDeg = maxLen.toFloat()
        )
    }

    private class Mat3(val m: DoubleArray) {
        fun mul(v: Vec3): Vec3 = Vec3(
            m[0] * v.x + m[1] * v.y + m[2] * v.z,
            m[3] * v.x + m[4] * v.y + m[5] * v.z,
            m[6] * v.x + m[7] * v.y + m[8] * v.z
        )

        fun mulTranspose(v: Vec3): Vec3 = Vec3(
            m[0] * v.x + m[3] * v.y + m[6] * v.z,
            m[1] * v.x + m[4] * v.y + m[7] * v.z,
            m[2] * v.x + m[5] * v.y + m[8] * v.z
        )
    }

    private fun solveRotationHorn(
        camVecs: List<Vec3>,
        skyVecs: List<Vec3>,
        weights: DoubleArray? = null
    ): Mat3 {
        var sxx = 0.0; var sxy = 0.0; var sxz = 0.0
        var syx = 0.0; var syy = 0.0; var syz = 0.0
        var szx = 0.0; var szy = 0.0; var szz = 0.0

        for (i in camVecs.indices) {
            val w = weights?.get(i) ?: 1.0
            val c = camVecs[i]
            val s = skyVecs[i]
            sxx += w * c.x * s.x; sxy += w * c.x * s.y; sxz += w * c.x * s.z
            syx += w * c.y * s.x; syy += w * c.y * s.y; syz += w * c.y * s.z
            szx += w * c.z * s.x; szy += w * c.z * s.y; szz += w * c.z * s.z
        }

        val n = Array(4) { DoubleArray(4) }
        n[0][0] = sxx + syy + szz
        n[0][1] = syz - szy; n[0][2] = szx - sxz; n[0][3] = sxy - syx
        n[1][0] = n[0][1]; n[1][1] = sxx - syy - szz; n[1][2] = sxy + syx; n[1][3] = szx + sxz
        n[2][0] = n[0][2]; n[2][1] = n[1][2]; n[2][2] = -sxx + syy - szz; n[2][3] = syz + szy
        n[3][0] = n[0][3]; n[3][1] = n[1][3]; n[3][2] = n[2][3]; n[3][3] = -sxx - syy + szz

        val v = Array(4) { r -> DoubleArray(4) { c -> if (r == c) 1.0 else 0.0 } }
        for (iteration in 0 until 24) {
            var maxOff = 0.0
            var p = 0
            var q = 1
            for (r in 0 until 4) {
                for (c in r + 1 until 4) {
                    val a = abs(n[r][c])
                    if (a > maxOff) { maxOff = a; p = r; q = c }
                }
            }
            if (maxOff < 1e-13) break

            val diff = n[q][q] - n[p][p]
            val t = if (abs(diff) < 1e-15) {
                if (n[p][q] >= 0.0) 1.0 else -1.0
            } else {
                val tau = diff / (2.0 * n[p][q])
                val signTau = if (tau >= 0.0) 1.0 else -1.0
                signTau / (abs(tau) + sqrt(1.0 + tau * tau))
            }
            val cosG = 1.0 / sqrt(1.0 + t * t)
            val sinG = t * cosG

            val npp = n[p][p]; val nqq = n[q][q]; val npq = n[p][q]
            n[p][p] = cosG * cosG * npp - 2.0 * sinG * cosG * npq + sinG * sinG * nqq
            n[q][q] = sinG * sinG * npp + 2.0 * sinG * cosG * npq + cosG * cosG * nqq
            n[p][q] = 0.0; n[q][p] = 0.0

            for (k in 0 until 4) {
                if (k != p && k != q) {
                    val nkp = n[k][p]; val nkq = n[k][q]
                    n[k][p] = cosG * nkp - sinG * nkq; n[p][k] = n[k][p]
                    n[k][q] = sinG * nkp + cosG * nkq; n[q][k] = n[k][q]
                }
                val vkp = v[k][p]; val vkq = v[k][q]
                v[k][p] = cosG * vkp - sinG * vkq
                v[k][q] = sinG * vkp + cosG * vkq
            }
        }

        var bestCol = 0
        var bestEig = n[0][0]
        for (c in 1 until 4) {
            if (n[c][c] > bestEig) { bestEig = n[c][c]; bestCol = c }
        }

        val qw = v[0][bestCol]; val qx = v[1][bestCol]; val qy = v[2][bestCol]; val qz = v[3][bestCol]
        return Mat3(
            doubleArrayOf(
                1.0 - 2.0 * (qy * qy + qz * qz), 2.0 * (qx * qy - qz * qw),       2.0 * (qx * qz + qy * qw),
                2.0 * (qx * qy + qz * qw),       1.0 - 2.0 * (qx * qx + qz * qz), 2.0 * (qy * qz - qx * qw),
                2.0 * (qx * qz - qy * qw),       2.0 * (qy * qz + qx * qw),       1.0 - 2.0 * (qx * qx + qy * qy)
            )
        )
    }

    private data class CameraSolution(
        val rotCamToJ2000: Mat3,
        val focalPx: Double,
        val radialK1: Double,
        val mirroredX: Boolean,
        val logOdds: Double,
        val totalInliers: Int,
        val independentInliers: Int
    )

    private fun pixelToCamVec(
        px: Float,
        py: Float,
        centerX: Double,
        centerY: Double,
        focalPx: Double,
        radialK1: Double,
        mirroredX: Boolean
    ): Vec3 {
        var tx = if (mirroredX) (px - centerX) / focalPx else (centerX - px) / focalPx
        var ty = (centerY - py) / focalPx
        if (abs(radialK1) > 1e-6) {
            val rd2 = tx * tx + ty * ty
            var scale = 1.0 / (1.0 + radialK1 * rd2).coerceAtLeast(0.5)
            val rEst2 = rd2 * scale * scale
            scale = 1.0 / (1.0 + radialK1 * rEst2).coerceAtLeast(0.5)
            tx *= scale
            ty *= scale
        }
        return Vec3(tx, ty, 1.0).normalized()
    }

    private fun j2000ToPixel(
        skyVec: Vec3,
        rot: Mat3,
        centerX: Double,
        centerY: Double,
        focalPx: Double,
        radialK1: Double,
        mirroredX: Boolean
    ): Pair<Float, Float>? {
        val cam = rot.mulTranspose(skyVec)
        if (cam.z <= 0.12) return null
        val tx = cam.x / cam.z
        val ty = cam.y / cam.z
        val r2 = tx * tx + ty * ty
        val distFactor = (1.0 + radialK1 * r2).coerceIn(0.65, 1.35)
        val xEast = tx * focalPx * distFactor
        val yNorth = ty * focalPx * distFactor
        val px = if (mirroredX) (centerX + xEast) else (centerX - xEast)
        val py = centerY - yNorth
        return Pair(px.toFloat(), py.toFloat())
    }

    fun solvePixels(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        exifHorizontalFovDeg: Double? = null,
        fovOption: FovRangeOption = FovRangeOption.AUTO,
        checkActive: () -> Unit = {},
        onProgress: ((SolveProgress) -> Unit)? = null
    ): PhotoSolveResult {
        onProgress?.invoke(SolveProgress(0.02f, "正在提取画面星点...", emptyList(), 5.0))
        val sharpBlobs = StarImageDetector.detectStars(argbPixels, width, height, maxStars = 420, softFocusMode = false, checkActive = checkActive)
        val pass1 = solveFromDetections(sharpBlobs, width, height, exifHorizontalFovDeg, fovOption, checkActive, onProgress)
        if (pass1.isSolved) return pass1

        onProgress?.invoke(SolveProgress(0.06f, "常规未命中，启动低对比度二次恢复...", emptyList(), 6.0))
        val softBlobs = StarImageDetector.detectStars(argbPixels, width, height, maxStars = 360, softFocusMode = true, checkActive = checkActive)
        val pass2 = solveFromDetections(softBlobs, width, height, exifHorizontalFovDeg, fovOption, checkActive, onProgress)
        if (pass2.isSolved) return pass2

        return if (softBlobs.size > sharpBlobs.size) pass2 else pass1
    }

    fun solveFromDetections(
        blobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        exifHorizontalFovDeg: Double? = null,
        fovOption: FovRangeOption = FovRangeOption.AUTO,
        checkActive: () -> Unit = {},
        onProgress: ((SolveProgress) -> Unit)? = null
    ): PhotoSolveResult {
        checkActive()
        if (blobs.size < 4) {
            return failedResult(
                imageWidth, imageHeight, blobs.size,
                "仅检测到 ${blobs.size} 个有效星点（已过滤云雾、模糊噪斑与亮线），至少需要 4 颗清晰恒星才能解算。"
            )
        }

        // Effective allowed FOV bounds: if user explicitly picked a preset/slider, honor it strictly!
        // If AUTO and valid EXIF focal length is present, try EXIF ± 25% first, then fall back to full blind AUTO if needed.
        val isExplicitUserFov = fovOption.id != FovRangeOption.AUTO.id
        val minAllowedFov = fovOption.minFovDeg
        val maxAllowedFov = fovOption.maxFovDeg

        val seeds = StarImageDetector.selectUniformizedSeeds(blobs, imageWidth, imageHeight, maxSeeds = 21)
        val minIndep = if (blobs.size <= 5) 1 else 2
        val candidates = ArrayList<CameraSolution>(24)
        var traversedFovCount = 0

        val completedRanges = ArrayList<String>(4)
        var lastEmitMs = 0L

        val willWide = maxAllowedFov >= 22.0 && seeds.size >= 4
        val willTele = minAllowedFov <= 27.0 && maxAllowedFov > 6.0 && seeds.size >= 4
        val willDeep = blobs.size >= 4 && (!isExplicitUserFov || minAllowedFov <= 9.5)

        // Allocate realistic progress weights proportional to actual compute time
        val wWide = if (willWide) 0.18f else 0f
        val wTele = if (willTele) 0.18f else 0f
        val wDeep = if (willDeep) 0.56f else 0f
        val wTotal = (wWide + wTele + wDeep).coerceAtLeast(0.01f)
        val fracBase = 0.05f
        val fracSpan = 0.90f
        val wideStart = fracBase
        val wideEnd = wideStart + fracSpan * (wWide / wTotal)
        val teleStart = wideEnd
        val teleEnd = teleStart + fracSpan * (wTele / wTotal)
        val deepStart = teleEnd
        val deepEnd = deepStart + fracSpan * (wDeep / wTotal)

        val estWideSec = if (willWide) 1.5 else 0.0
        val estTeleSec = if (willTele) 1.8 else 0.0
        val estDeepSec = if (willDeep) (if (deepNarrowReady) 6.5 else 9.0) else 0.0

        fun emitProgress(frac: Float, label: String, etaSec: Double, force: Boolean = false) {
            checkActive()
            if (onProgress == null) return
            val now = System.currentTimeMillis()
            if (!force && now - lastEmitMs < 110L) return
            lastEmitMs = now
            onProgress(
                SolveProgress(
                    fraction = frac.coerceIn(0f, 1f),
                    currentStageLabel = label,
                    completedRanges = completedRanges.toList(),
                    estimatedRemainingSec = etaSec.coerceAtLeast(0.0)
                )
            )
        }

        fun hasStrongMatch(): Boolean {
            return candidates.any { it.independentInliers >= minIndep && it.logOdds >= EARLY_STOP_LOG_ODDS }
        }
        var stoppedEarly = false

        // ==================== STAGE A: Pure Bright-Star Wide/Standard Quad Index (FOV >= 22°, descending) ====================
        if (willWide) {
            val wideTrials = buildWideTrialFovs(fovOption, exifHorizontalFovDeg, isExplicitUserFov)
            traversedFovCount += wideTrials.size
            val wideTag = if (isExplicitUserFov) {
                "${FovRangeOption.formatFovDeg(max(22.0, minAllowedFov))}~${FovRangeOption.formatFovDeg(maxAllowedFov)}"
            } else {
                "22°~115°"
            }
            val tStart = System.currentTimeMillis()
            emitProgress(wideStart, "正在遍历广角/标准视场 $wideTag", estWideSec + estTeleSec + estDeepSec, force = true)
            val wideCandidates = searchQuadTableAllTrials(
                buckets = wideQuadBuckets,
                indexCatalog = wideIndexStars,
                seeds = seeds,
                allBlobs = blobs,
                imageWidth = imageWidth,
                imageHeight = imageHeight,
                trialFovs = wideTrials,
                minFovBound = max(20.0, minAllowedFov * 0.85),
                maxFovBound = min(130.0, maxAllowedFov * 1.15),
                minQuadAng = 3.8f,
                maxQuadAng = 62.0f,
                scaleRelTol = if (isExplicitUserFov) 0.16f else 0.22f,
                checkActive = checkActive,
                onTrialProgress = { idx, total, curFov ->
                    val stFrac = idx.toFloat() / max(1, total).toFloat()
                    val elapsed = (System.currentTimeMillis() - tStart) / 1000.0
                    val remThis = if (stFrac > 0.08f) elapsed * (1.0 - stFrac) / stFrac else estWideSec * (1.0 - stFrac)
                    emitProgress(
                        wideStart + (wideEnd - wideStart) * stFrac,
                        "正在遍历 $wideTag（当前 ${FovRangeOption.formatFovDeg(curFov)}）",
                        remThis + estTeleSec + estDeepSec
                    )
                }
            )
            candidates.addAll(wideCandidates)
            completedRanges.add("广角 $wideTag")
            if (hasStrongMatch()) {
                stoppedEarly = true
                emitProgress(0.95f, "星点匹配通过，提前结束搜索", 0.2, force = true)
            } else {
                emitProgress(wideEnd, "已完成广角视场 $wideTag", estTeleSec + estDeepSec, force = true)
            }
        }

        // ==================== STAGE B: Narrow Telephoto Index (6°..27°, descending) ====================
        if (willTele && !stoppedEarly) {
            val teleTrials = buildTeleTrialFovs(fovOption, exifHorizontalFovDeg, isExplicitUserFov)
            if (teleTrials.isNotEmpty()) {
                traversedFovCount += teleTrials.size
                val teleTag = if (isExplicitUserFov) {
                    "${FovRangeOption.formatFovDeg(max(6.0, minAllowedFov))}~${FovRangeOption.formatFovDeg(min(27.0, maxAllowedFov))}"
                } else {
                    "6°~27°"
                }
                val tStart = System.currentTimeMillis()
                emitProgress(teleStart, "正在遍历中长焦视场 $teleTag", estTeleSec + estDeepSec, force = true)
                val teleCandidates = searchQuadTableAllTrials(
                    buckets = teleQuadBuckets,
                    indexCatalog = teleIndexStars,
                    seeds = seeds,
                    allBlobs = blobs,
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                    trialFovs = teleTrials,
                    minFovBound = if (isExplicitUserFov) max(0.05, minAllowedFov * 0.82) else 6.0,
                    maxFovBound = min(29.0, maxAllowedFov * 1.15),
                    minQuadAng = 1.2f,
                    maxQuadAng = 14.0f,
                    scaleRelTol = if (isExplicitUserFov) 0.16f else 0.22f,
                    checkActive = checkActive,
                    onTrialProgress = { idx, total, curFov ->
                        val stFrac = idx.toFloat() / max(1, total).toFloat()
                        val elapsed = (System.currentTimeMillis() - tStart) / 1000.0
                        val remThis = if (stFrac > 0.08f) elapsed * (1.0 - stFrac) / stFrac else estTeleSec * (1.0 - stFrac)
                        emitProgress(
                            teleStart + (teleEnd - teleStart) * stFrac,
                            "正在遍历 $teleTag（当前 ${FovRangeOption.formatFovDeg(curFov)}）",
                            remThis + estDeepSec
                        )
                    }
                )
                candidates.addAll(teleCandidates)
                completedRanges.add("中长焦 $teleTag")
                if (hasStrongMatch()) {
                    stoppedEarly = true
                    emitProgress(0.95f, "星点匹配通过，提前结束搜索", 0.2, force = true)
                } else {
                    emitProgress(teleEnd, "已完成中长焦视场 $teleTag", estDeepSec, force = true)
                }
            }
        }

        // Confirm a plausible long-lens solution against detections held out of
        // the initial fit before spending time on the much larger deep index.
        val preliminary = if (!stoppedEarly && willDeep) evaluateMostProbableSolution(candidates, minIndep) else null
        val confirmed = preliminary != null && preliminary.independentInliers >= 9 &&
            preliminary.logOdds >= 32.0 && preliminary.focalPx > imageWidth * 1.7 &&
            hasHeldOutSupport(preliminary, blobs, seeds, imageWidth, imageHeight)
        // ==================== STAGE B2: Deep Narrow-Field Tycho-2 Index (0°..9.5°, descending) ====================
        if (willDeep && !stoppedEarly && !confirmed) {
            val deepTag = if (!isExplicitUserFov) {
                "0°~6°"
            } else {
                "${FovRangeOption.formatFovDeg(minAllowedFov)}~${FovRangeOption.formatFovDeg(min(9.5, maxAllowedFov))}"
            }
            if (!deepNarrowReady) {
                emitProgress(deepStart, "正在加载 Tycho-2 深空窄视场索引 ($deepTag)...", estDeepSec, force = true)
            }
            checkActive()
            val idx = deepNarrowIndex
            checkActive()
            val deepSeeds = StarImageDetector.selectUniformizedSeeds(blobs, imageWidth, imageHeight, maxSeeds = 24)
            val deepTrials: List<Double>
            val deepMinBound: Double
            val deepMaxBound: Double
            if (!isExplicitUserFov) {
                deepTrials = listOf(5.5, 3.6, 2.0, 1.0)
                deepMinBound = 0.25
                deepMaxBound = 6.8
            } else {
                val hi = min(9.5, maxAllowedFov)
                val lo = max(0.4, minAllowedFov)
                deepTrials = sampleDescendingFovs(lo, hi, steps = if (hi - lo > 2.5) 4 else 2)
                deepMinBound = max(0.25, minAllowedFov * 0.65)
                deepMaxBound = min(11.5, max(maxAllowedFov * 1.35, hi * 1.35))
            }

            traversedFovCount += deepTrials.size
            val tStart = System.currentTimeMillis()
            val totalDeep = deepTrials.size
            for ((ti, trialFov) in deepTrials.withIndex()) {
                val tFrac0 = deepStart + (deepEnd - deepStart) * (ti.toFloat() / totalDeep)
                val tFrac1 = deepStart + (deepEnd - deepStart) * ((ti + 1).toFloat() / totalDeep)
                val label = "正在遍历深空 $deepTag（当前 ${FovRangeOption.formatFovDeg(trialFov)}）"
                emitProgress(tFrac0, label, max(0.8, (totalDeep - ti) * 1.8), force = true)
                val deepSol = searchDeepNarrowTable(
                    index = idx,
                    seeds = deepSeeds,
                    allBlobs = blobs,
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                    trialFovDeg = trialFov,
                    minFovBound = deepMinBound,
                    maxFovBound = deepMaxBound,
                    checkActive = checkActive,
                    onStageProgress = { stFrac ->
                        val overall = (ti + stFrac) / totalDeep.toFloat()
                        val elapsed = (System.currentTimeMillis() - tStart) / 1000.0
                        val rem = if (overall > 0.06f) elapsed * (1.0 - overall) / overall else (totalDeep - ti) * 1.8 * (1.0 - stFrac)
                        emitProgress(tFrac0 + (tFrac1 - tFrac0) * stFrac, label, rem)
                    }
                )
                if (deepSol != null) {
                    candidates.add(deepSol)
                    if (hasStrongMatch()) {
                        stoppedEarly = true
                        emitProgress(0.95f, "星点匹配通过，提前结束搜索", 0.2, force = true)
                        break
                    }
                }
            }
            completedRanges.add("深空 $deepTag")
            if (!stoppedEarly) {
                emitProgress(deepEnd, "已完成深空视场 $deepTag", 0.3, force = true)
            }
        }

        // ==================== STAGE C: 3-Star Spherical Triangle Fallback (> 22°, descending) ====================
        val prelimBest = evaluateMostProbableSolution(candidates, minIndep)
        if (!stoppedEarly && (prelimBest == null || prelimBest.logOdds < 18.0) && maxAllowedFov >= 22.0) {
            val centerX = imageWidth * 0.5
            val centerY = imageHeight * 0.5
            val triTop = min(9, seeds.size)
            val triFovs = listOf(82.0, 62.0, 42.0, 28.0)
                .filter { it in (minAllowedFov * 0.85)..(maxAllowedFov * 1.15) }
                .ifEmpty { listOf((minAllowedFov + maxAllowedFov) * 0.5) }

            for (fovDeg in triFovs) {
                val focalPx = (imageWidth * 0.5) / tan(Math.toRadians(fovDeg.coerceAtLeast(0.05) * 0.5))
                val camVecs = Array(triTop) { i ->
                    pixelToCamVec(seeds[i].x, seeds[i].y, centerX, centerY, focalPx, 0.0, false)
                }
                var triBest: CameraSolution? = null
                for (i0 in 0 until triTop - 2) {
                    for (i1 in i0 + 1 until triTop - 1) {
                        checkActive()
                        for (i2 in i1 + 1 until triTop) {
                            val pt = makeTriangle(camVecs, i0, i1, i2) ?: continue
                            for (ct in catalogTriangles) {
                                if (ct.signedOrientation != pt.signedOrientation) continue
                                if (abs(ct.maxAngleDeg - pt.maxAngleDeg) > max(4.0f, ct.maxAngleDeg * 0.22f)) continue
                                if (abs(ct.ratioBC - pt.ratioBC) > 0.024f || abs(ct.ratioAC - pt.ratioAC) > 0.024f) continue

                                val sol = verifyAndRefineBayesian(
                                    seedBlobs = arrayOf(seeds[pt.idxA], seeds[pt.idxB], seeds[pt.idxC]),
                                    catStars = arrayOf(wideIndexStars[ct.idxA], wideIndexStars[ct.idxB], wideIndexStars[ct.idxC]),
                                    allBlobs = blobs,
                                    imageWidth = imageWidth,
                                    imageHeight = imageHeight,
                                    initialFocalPx = focalPx,
                                    minFovBound = if (isExplicitUserFov) minAllowedFov * 0.82 else 6.0,
                                    maxFovBound = maxAllowedFov * 1.18,
                                    mirroredX = false
                                ) ?: continue

                                if (triBest == null || scoreSolutionProbability(sol) > scoreSolutionProbability(triBest)) {
                                    triBest = sol
                                }
                            }
                        }
                    }
                }
                if (triBest != null) candidates.add(triBest)
            }
        }

        // ==================== Final Evaluation Across All Traversed FOV Candidates ====================
        val validCandidates = candidates.filter { it.independentInliers >= minIndep && it.logOdds >= 13.5 }
        val winner = evaluateMostProbableSolution(validCandidates, minIndep)
        if (winner == null) {
            val hint = if (isExplicitUserFov) {
                "已遍历【${fovOption.label} (${FovRangeOption.formatFovDeg(fovOption.minFovDeg)}~${FovRangeOption.formatFovDeg(fovOption.maxFovDeg)})】共 $traversedFovCount 个视场取值，若不确定拍摄镜头焦距，可切换为【自动盲解】重试。"
            } else {
                "盲测已遍历全视场共 $traversedFovCount 个取值，但未达到安全置信阈值。若照片经过裁剪或对比度极低，可尝试手动指定焦段。"
            }
            return failedResult(
                imageWidth, imageHeight, blobs.size,
                "检测到 ${blobs.size} 个有效星点，天球几何似然未达安全阈值。$hint"
            )
        }

        emitProgress(0.97f, "正在匹配全图 Tycho-2 亮暗恒星...", 0.2, force = true)
        val result = buildAdaptiveTycho2Result(
            solution = refineWinner(winner, blobs, imageWidth, imageHeight),
            blobs = blobs,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            maxDim = max(imageWidth, imageHeight).toDouble()
        )
        emitProgress(1.0f, "识别完成", 0.0, force = true)
        val evalPrefix = when {
            stoppedEarly -> "星点匹配通过，提前结束搜索（视场 ${"%.1f°".format(result.horizontalFovDeg)}）· "
            confirmed -> "独立星点复核通过，提前结束遍历 · "
            !isExplicitUserFov -> "盲测已遍历全视场（$traversedFovCount 档，评估 ${validCandidates.size} 个候选后择优，最可能视场 ${"%.1f°".format(result.horizontalFovDeg)}）· "
            else -> "已遍历【${fovOption.label}】全部 $traversedFovCount 档视场取值 · "
        }
        return result.copy(statusMessage = evalPrefix + result.statusMessage)
    }

    private fun hasHeldOutSupport(sol: CameraSolution, blobs: List<DetectedStarBlob>, seeds: List<DetectedStarBlob>, w: Int, h: Int): Boolean {
        // The widest verification pass can consume up to 180 detections.
        val limit = 180
        if (blobs.size < limit + 12) return false
        val matches = buildAdaptiveTycho2Result(sol, blobs, w, h, max(w, h).toDouble()).identifiedStars
        val heldOut = blobs.drop(limit).toHashSet()
        heldOut.removeAll(seeds.toSet())
        val tight = matches.filter { it.detectedBlob in heldOut && it.pixelErrorPx < max(w, h) * 0.0025 }
        return tight.size >= 12 && tight.map { (it.normX >= 0.5f) to (it.normY >= 0.5f) }.distinct().size >= 3
    }

    // Refit only the winning hypothesis. Use progressively smaller residual
    // weights so chance matches at the edge of the gate have little leverage.
    private fun refineWinner(sol: CameraSolution, blobs: List<DetectedStarBlob>, w: Int, h: Int): CameraSolution {
        val size = max(w, h).toDouble()
        val stars = buildAdaptiveTycho2Result(sol, blobs, w, h, size).identifiedStars
        if (stars.size < 12) return sol
        val cx = w * 0.5
        val cy = h * 0.5
        val sky = stars.map { it.star.j2000Vec }
        val weights = DoubleArray(stars.size)
        var current = sol
        for (step in 0 until 8) {
            val radius = max(1.0, size * 0.006 * 0.72.pow(step))
            var a = 0.0; var b = 0.0; var c = 0.0
            var d = 0.0; var e = 0.0
            var support = 0
            for (i in stars.indices) {
                val point = stars[i].detectedBlob ?: return sol
                val v = current.rotCamToJ2000.mulTranspose(sky[i])
                if (v.z <= 0.12) return sol
                val x = v.x / v.z
                val y = v.y / v.z
                val r2 = x*x + y*y
                val px = if (sol.mirroredX) point.x - cx else cx - point.x
                val py = cy - point.y
                val scale = current.focalPx * (1.0 + current.radialK1 * r2)
                val error = hypot(px - x*scale, py - y*scale)
                val weight = 1.0 / (1.0 + (error/radius).pow(2))
                weights[i] = weight
                if (error < radius) support++
                val dot = weight * (x*px + y*py)
                a += weight*r2
                b += weight*r2*r2
                c += weight*r2*r2*r2
                d += dot
                e += dot*r2
            }
            if (support < 10 || a < 1e-8) break
            val det = a*c - b*b
            val fitDistortion = det > 1e-8 && support >= 20 && sol.focalPx < w * 2.8
            val f = if (fitDistortion) (d*c - e*b)/det else d/(a + b*current.radialK1)
            val k = if (fitDistortion) (a*e - b*d)/det/f else current.radialK1
            if (f !in sol.focalPx*0.95..sol.focalPx*1.05 || k !in -0.20..0.14) break
            val rays = stars.map {
                val p = it.detectedBlob!!
                pixelToCamVec(p.x, p.y, cx, cy, f, k, sol.mirroredX)
            }
            current = sol.copy(rotCamToJ2000 = solveRotationHorn(rays, sky, weights), focalPx = f, radialK1 = k)
        }
        fun medianError(model: CameraSolution): Double = stars.map {
            val p = it.detectedBlob!!
            val q = j2000ToPixel(it.star.j2000Vec, model.rotCamToJ2000, cx, cy,
                model.focalPx, model.radialK1, model.mirroredX)
            if (q == null) Double.POSITIVE_INFINITY else hypot((p.x - q.first).toDouble(), (p.y - q.second).toDouble())
        }.sorted()[stars.size / 2]
        return if (medianError(current) < medianError(sol)) current else sol
    }

    private fun scoreSolutionProbability(sol: CameraSolution): Double {
        return sol.logOdds + sol.independentInliers * 1.35 + min(sol.totalInliers, 40) * 0.25
    }

    private fun evaluateMostProbableSolution(
        candidates: List<CameraSolution>,
        minIndep: Int
    ): CameraSolution? {
        return candidates
            .filter { it.independentInliers >= minIndep && it.logOdds >= 13.5 }
            .maxByOrNull { scoreSolutionProbability(it) }
    }

    private fun sampleDescendingFovs(minFov: Double, maxFov: Double, steps: Int): List<Double> {
        val lo = min(minFov, maxFov)
        val hi = max(minFov, maxFov)
        if (steps <= 1 || hi - lo < 0.2) return listOf((lo + hi) * 0.5)
        val list = ArrayList<Double>(steps)
        for (i in 0 until steps) {
            val frac = i.toDouble() / (steps - 1).toDouble()
            val v = hi - (hi - lo) * frac
            list.add((v * 10.0).roundToInt() / 10.0)
        }
        return list.distinct()
    }

    private fun buildWideTrialFovs(
        fovOption: FovRangeOption,
        exifFov: Double?,
        isExplicitUserFov: Boolean
    ): List<Double> {
        if (isExplicitUserFov) {
            val lo = max(21.0, fovOption.minFovDeg)
            val hi = min(122.0, fovOption.maxFovDeg)
            if (lo > hi) return emptyList()
            val span = hi - lo
            val steps = when {
                span >= 28.0 -> 5
                span >= 14.0 -> 4
                else -> 3
            }
            return sampleDescendingFovs(lo, hi, steps)
        }
        val set = LinkedHashSet<Double>()
        if (exifFov != null && exifFov in 20.0..125.0) {
            set.add(exifFov)
            set.add((exifFov * 1.12).coerceIn(21.0, 120.0))
            set.add((exifFov * 0.88).coerceIn(21.0, 120.0))
        }
        // Prioritize metadata and common phone lenses, retaining the full fallback.
        set.addAll(listOf(56.0, 45.0, 68.0, 35.0, 80.0, 26.0, 94.0, 108.0))
        return set.toList()
    }

    private fun buildTeleTrialFovs(
        fovOption: FovRangeOption,
        exifFov: Double?,
        isExplicitUserFov: Boolean
    ): List<Double> {
        if (isExplicitUserFov) {
            val hi = min(26.5, fovOption.maxFovDeg)
            val lo = max(6.0, fovOption.minFovDeg)
            if (lo > hi) return emptyList()
            val steps = if (hi - lo >= 12.0) 5 else 3
            return sampleDescendingFovs(lo, hi, steps)
        }
        val set = LinkedHashSet<Double>()
        if (exifFov != null && exifFov in 6.0..26.5) {
            set.add(exifFov)
        }
        // Full descending sweep across telephoto band
        set.addAll(listOf(22.0, 16.5, 12.0, 8.5))
        return set.toList()
    }

    private fun searchQuadTableAllTrials(
        buckets: Array<MutableList<CatalogQuad>?>,
        indexCatalog: List<StarEntry>,
        seeds: List<DetectedStarBlob>,
        allBlobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        trialFovs: List<Double>,
        minFovBound: Double,
        maxFovBound: Double,
        minQuadAng: Float,
        maxQuadAng: Float,
        scaleRelTol: Float,
        checkActive: () -> Unit,
        onTrialProgress: ((Int, Int, Double) -> Unit)? = null
    ): List<CameraSolution> {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val topN = seeds.size
        val results = ArrayList<CameraSolution>(trialFovs.size)

        // Traverse EVERY trial FOV in the band without breaking early across FOVs!
        for ((trialIdx, fovDeg) in trialFovs.withIndex()) {
            onTrialProgress?.invoke(trialIdx, trialFovs.size, fovDeg)
            var bestForFov: CameraSolution? = null
            val focalPx = (imageWidth * 0.5) / tan(Math.toRadians(fovDeg.coerceAtLeast(0.05) * 0.5))

            for (mirrored in listOf(false, true)) {
                if (mirrored && bestForFov != null && bestForFov.logOdds >= 22.0) break

                val camVecs = Array(topN) { i ->
                    pixelToCamVec(seeds[i].x, seeds[i].y, centerX, centerY, focalPx, 0.0, mirrored)
                }

                for (i0 in 0 until topN - 3) {
                    for (i1 in i0 + 1 until topN - 2) {
                        checkActive()
                        for (i2 in i1 + 1 until topN - 1) {
                            for (i3 in i2 + 1 until topN) {
                                val pq = computeCanonicalQuad(camVecs, i0, i1, i2, i3, minQuadAng, maxQuadAng) ?: continue

                                val tolHash = 0.038f
                                val b0Min = hashBin(pq.xC - tolHash, -0.05f, 1.05f)
                                val b0Max = hashBin(pq.xC + tolHash, -0.05f, 1.05f)
                                val b1Min = hashBin(pq.yC - tolHash, -0.56f, 0.56f)
                                val b1Max = hashBin(pq.yC + tolHash, -0.56f, 0.56f)
                                val b2Min = hashBin(pq.xD - tolHash, -0.05f, 1.05f)
                                val b2Max = hashBin(pq.xD + tolHash, -0.05f, 1.05f)
                                val b3Min = hashBin(pq.yD - tolHash, -0.56f, 0.56f)
                                val b3Max = hashBin(pq.yD + tolHash, -0.56f, 0.56f)

                                for (b0 in b0Min..b0Max) {
                                    for (b1 in b1Min..b1Max) {
                                        for (b2 in b2Min..b2Max) {
                                            for (b3 in b3Min..b3Max) {
                                                val list = buckets[bucketKey(b0, b1, b2, b3)] ?: continue
                                                for (cq in list) {
                                                    val maxAngDiff = max(2.2f, cq.angleABDeg * scaleRelTol)
                                                    if (abs(cq.angleABDeg - pq.angleABDeg) > maxAngDiff) continue
                                                    val dxC = cq.xC - pq.xC
                                                    val dyC = cq.yC - pq.yC
                                                    val dxD = cq.xD - pq.xD
                                                    val dyD = cq.yD - pq.yD
                                                    if (dxC * dxC + dyC * dyC + dxD * dxD + dyD * dyD > 0.0016f) continue

                                                    val sol = verifyAndRefineBayesian(
                                                        seedBlobs = arrayOf(seeds[pq.posA], seeds[pq.posB], seeds[pq.posC], seeds[pq.posD]),
                                                        catStars = arrayOf(
                                                            indexCatalog[cq.idxA],
                                                            indexCatalog[cq.idxB],
                                                            indexCatalog[cq.idxC],
                                                            indexCatalog[cq.idxD]
                                                        ),
                                                        allBlobs = allBlobs,
                                                        imageWidth = imageWidth,
                                                        imageHeight = imageHeight,
                                                        initialFocalPx = focalPx,
                                                        minFovBound = minFovBound,
                                                        maxFovBound = maxFovBound,
                                                        mirroredX = mirrored
                                                    ) ?: continue

                                                    if (bestForFov == null || scoreSolutionProbability(sol) > scoreSolutionProbability(bestForFov)) {
                                                        bestForFov = sol
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (bestForFov != null && bestForFov.logOdds >= EARLY_STOP_LOG_ODDS && bestForFov.independentInliers >= 2) break
                            }
                            if (bestForFov != null && bestForFov.logOdds >= EARLY_STOP_LOG_ODDS && bestForFov.independentInliers >= 2) break
                        }
                        if (bestForFov != null && bestForFov.logOdds >= EARLY_STOP_LOG_ODDS && bestForFov.independentInliers >= 2) break
                    }
                    if (bestForFov != null && bestForFov.logOdds >= EARLY_STOP_LOG_ODDS && bestForFov.independentInliers >= 2) break
                }
            }

            if (bestForFov != null) {
                results.add(bestForFov)
                if (bestForFov.logOdds >= EARLY_STOP_LOG_ODDS && bestForFov.independentInliers >= 2) {
                    return results
                }
            }
        }
        return results
    }

    private fun searchQuadTable(
        buckets: Array<MutableList<CatalogQuad>?>,
        indexCatalog: List<StarEntry>,
        seeds: List<DetectedStarBlob>,
        allBlobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        trialFovs: List<Double>,
        minFovBound: Double,
        maxFovBound: Double,
        minQuadAng: Float,
        maxQuadAng: Float,
        scaleRelTol: Float
    ): CameraSolution? {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val topN = seeds.size
        var best: CameraSolution? = null

        for (mirrored in listOf(false, true)) {
            if (mirrored && best != null && best.logOdds >= 22.0) break

            for (fovDeg in trialFovs) {
                val focalPx = (imageWidth * 0.5) / tan(Math.toRadians(fovDeg.coerceAtLeast(0.05) * 0.5))
                val camVecs = Array(topN) { i ->
                    pixelToCamVec(seeds[i].x, seeds[i].y, centerX, centerY, focalPx, 0.0, mirrored)
                }

                for (i0 in 0 until topN - 3) {
                    for (i1 in i0 + 1 until topN - 2) {
                        for (i2 in i1 + 1 until topN - 1) {
                            for (i3 in i2 + 1 until topN) {
                                val pq = computeCanonicalQuad(camVecs, i0, i1, i2, i3, minQuadAng, maxQuadAng) ?: continue

                                val tolHash = 0.038f
                                val b0Min = hashBin(pq.xC - tolHash, -0.05f, 1.05f)
                                val b0Max = hashBin(pq.xC + tolHash, -0.05f, 1.05f)
                                val b1Min = hashBin(pq.yC - tolHash, -0.56f, 0.56f)
                                val b1Max = hashBin(pq.yC + tolHash, -0.56f, 0.56f)
                                val b2Min = hashBin(pq.xD - tolHash, -0.05f, 1.05f)
                                val b2Max = hashBin(pq.xD + tolHash, -0.05f, 1.05f)
                                val b3Min = hashBin(pq.yD - tolHash, -0.56f, 0.56f)
                                val b3Max = hashBin(pq.yD + tolHash, -0.56f, 0.56f)

                                for (b0 in b0Min..b0Max) {
                                    for (b1 in b1Min..b1Max) {
                                        for (b2 in b2Min..b2Max) {
                                            for (b3 in b3Min..b3Max) {
                                                val list = buckets[bucketKey(b0, b1, b2, b3)] ?: continue
                                                for (cq in list) {
                                                    val maxAngDiff = max(2.2f, cq.angleABDeg * scaleRelTol)
                                                    if (abs(cq.angleABDeg - pq.angleABDeg) > maxAngDiff) continue
                                                    val dxC = cq.xC - pq.xC
                                                    val dyC = cq.yC - pq.yC
                                                    val dxD = cq.xD - pq.xD
                                                    val dyD = cq.yD - pq.yD
                                                    if (dxC * dxC + dyC * dyC + dxD * dxD + dyD * dyD > 0.0016f) continue

                                                    val sol = verifyAndRefineBayesian(
                                                        seedBlobs = arrayOf(seeds[pq.posA], seeds[pq.posB], seeds[pq.posC], seeds[pq.posD]),
                                                        catStars = arrayOf(
                                                            indexCatalog[cq.idxA],
                                                            indexCatalog[cq.idxB],
                                                            indexCatalog[cq.idxC],
                                                            indexCatalog[cq.idxD]
                                                        ),
                                                        allBlobs = allBlobs,
                                                        imageWidth = imageWidth,
                                                        imageHeight = imageHeight,
                                                        initialFocalPx = focalPx,
                                                        minFovBound = minFovBound,
                                                        maxFovBound = maxFovBound,
                                                        mirroredX = mirrored
                                                    ) ?: continue

                                                    if (best == null || sol.logOdds > best.logOdds) {
                                                        best = sol
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (best != null && best.logOdds >= 55.0 && best.independentInliers >= 10) break
                            }
                            if (best != null && best.logOdds >= 55.0 && best.independentInliers >= 10) break
                        }
                        if (best != null && best.logOdds >= 55.0 && best.independentInliers >= 10) break
                    }
                    if (best != null && best.logOdds >= 55.0 && best.independentInliers >= 10) break
                }
                if (best != null && best.logOdds >= 45.0 && best.independentInliers >= 8) break
            }
        }
        return best
    }

    private fun searchDeepNarrowTable(
        index: DeepNarrowQuadIndex,
        seeds: List<DetectedStarBlob>,
        allBlobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        trialFovDeg: Double,
        minFovBound: Double,
        maxFovBound: Double,
        checkActive: () -> Unit,
        onStageProgress: ((Float) -> Unit)? = null
    ): CameraSolution? {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val topN = seeds.size
        if (topN < 4) return null

        var best: CameraSolution? = null
        val focalPx = (imageWidth * 0.5) / tan(Math.toRadians(trialFovDeg.coerceAtLeast(0.2) * 0.5))

        val totalQuadsOnePass = (topN.toLong() * (topN - 1) * (topN - 2) * (topN - 3) / 24L).coerceAtLeast(1L)
        for ((mIdx, mirrored) in listOf(false, true).withIndex()) {
            if (mirrored && best != null && best.logOdds >= EARLY_STOP_LOG_ODDS && best.independentInliers >= 2) break

            val camVecs = Array(topN) { i ->
                pixelToCamVec(seeds[i].x, seeds[i].y, centerX, centerY, focalPx, 0.0, mirrored)
            }

            var doneQuads = 0L
            for (i0 in 0 until topN - 3) {
                val remN = (topN - 1 - i0).toLong()
                val i0Quads = (remN * (remN - 1) * (remN - 2) / 6L).coerceAtLeast(1L)
                val passFrac = doneQuads.toFloat() / totalQuadsOnePass.toFloat()
                onStageProgress?.invoke(((mIdx + passFrac) * 0.5f).coerceIn(0f, 0.99f))
                doneQuads += i0Quads
                for (i1 in i0 + 1 until topN - 2) {
                    checkActive()
                    for (i2 in i1 + 1 until topN - 1) {
                        for (i3 in i2 + 1 until topN) {
                            val pq = computeCanonicalQuad(camVecs, i0, i1, i2, i3, minAngleDeg = 0.28f, maxAngleDeg = 4.2f) ?: continue

                            val tolHash = 0.022f
                            val b0Min = hashBin(pq.xC - tolHash, -0.05f, 1.05f)
                            val b0Max = hashBin(pq.xC + tolHash, -0.05f, 1.05f)
                            val b1Min = hashBin(pq.yC - tolHash, -0.56f, 0.56f)
                            val b1Max = hashBin(pq.yC + tolHash, -0.56f, 0.56f)
                            val b2Min = hashBin(pq.xD - tolHash, -0.05f, 1.05f)
                            val b2Max = hashBin(pq.xD + tolHash, -0.05f, 1.05f)
                            val b3Min = hashBin(pq.yD - tolHash, -0.56f, 0.56f)
                            val b3Max = hashBin(pq.yD + tolHash, -0.56f, 0.56f)

                            val minScaleAng = pq.angleABDeg * 0.65f
                            val maxScaleAng = pq.angleABDeg * 1.42f

                            for (b0 in b0Min..b0Max) {
                                for (b1 in b1Min..b1Max) {
                                    for (b2 in b2Min..b2Max) {
                                        for (b3 in b3Min..b3Max) {
                                            val bk = bucketKey(b0, b1, b2, b3)
                                            val start = index.bucketOffsets[bk]
                                            val end = index.bucketOffsets[bk + 1]
                                            for (ptr in start until end) {
                                                val qi = index.bucketOrder[ptr]
                                                val cAng = index.qAng[qi]
                                                if (cAng < minScaleAng || cAng > maxScaleAng) continue
                                                val dxC = index.qXC[qi] - pq.xC
                                                val dyC = index.qYC[qi] - pq.yC
                                                val dxD = index.qXD[qi] - pq.xD
                                                val dyD = index.qYD[qi] - pq.yD
                                                if (dxC * dxC + dyC * dyC + dxD * dxD + dyD * dyD > 0.00065f) continue

                                                val sol = verifyAndRefineBayesian(
                                                    seedBlobs = arrayOf(seeds[pq.posA], seeds[pq.posB], seeds[pq.posC], seeds[pq.posD]),
                                                    catStars = arrayOf(
                                                        index.stars[index.qA[qi]],
                                                        index.stars[index.qB[qi]],
                                                        index.stars[index.qC[qi]],
                                                        index.stars[index.qD[qi]]
                                                    ),
                                                    allBlobs = allBlobs,
                                                    imageWidth = imageWidth,
                                                    imageHeight = imageHeight,
                                                    initialFocalPx = focalPx,
                                                    minFovBound = minFovBound,
                                                    maxFovBound = maxFovBound,
                                                    mirroredX = mirrored
                                                ) ?: continue

                                                if (best == null || sol.logOdds > best.logOdds) {
                                                    best = sol
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (best != null && best.logOdds >= EARLY_STOP_LOG_ODDS && best.independentInliers >= 2) break
                        }
                        if (best != null && best.logOdds >= EARLY_STOP_LOG_ODDS && best.independentInliers >= 2) break
                    }
                    if (best != null && best.logOdds >= EARLY_STOP_LOG_ODDS && best.independentInliers >= 2) break
                }
                if (best != null && best.logOdds >= EARLY_STOP_LOG_ODDS && best.independentInliers >= 2) break
            }
        }
        return best
    }

    private fun verifyAndRefineBayesian(
        seedBlobs: Array<DetectedStarBlob>,
        catStars: Array<StarEntry>,
        allBlobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        initialFocalPx: Double,
        minFovBound: Double,
        maxFovBound: Double,
        mirroredX: Boolean
    ): CameraSolution? {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val maxDim = max(imageWidth, imageHeight).toDouble()
        val imgArea = (imageWidth * imageHeight).toDouble()

        val skyAngleRad = Math.toRadians(catStars[0].j2000Vec.angularSeparationDeg(catStars[1].j2000Vec))
        val pixDist = hypot((seedBlobs[0].x - seedBlobs[1].x).toDouble(), (seedBlobs[0].y - seedBlobs[1].y).toDouble())
        if (skyAngleRad < 0.002 || pixDist < 12.0) return null

        var focalPx = ((pixDist * 0.5) / tan(skyAngleRad * 0.5)) * 0.68 + initialFocalPx * 0.32
        var radialK1 = 0.0

        val impliedFov = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / focalPx))
        if (impliedFov < minFovBound || impliedFov > maxFovBound) return null

        val seedCam = seedBlobs.map { b -> pixelToCamVec(b.x, b.y, centerX, centerY, focalPx, 0.0, mirroredX) }
        val seedSky = catStars.map { it.j2000Vec }
        var rot = solveRotationHorn(seedCam, seedSky)

        val seedGateSq = (maxDim * 0.032).let { it * it }
        for (k in seedBlobs.indices) {
            val proj = j2000ToPixel(seedSky[k], rot, centerX, centerY, focalPx, 0.0, mirroredX) ?: return null
            val dx = proj.first - seedBlobs[k].x
            val dy = proj.second - seedBlobs[k].y
            if (dx * dx + dy * dy > seedGateSq) return null
        }

        val seedIdSet = HashSet<String>(6)
        for (cs in catStars) seedIdSet.add(cs.id)

        val isDeepNarrow = impliedFov < 10.0
        val activeBlobLimit = min(if (isDeepNarrow) 180 else 85, allBlobs.size)
        var logOdds = 0.0
        var totalInliers = 0
        var independentInliers = 0

        repeat(2) { pass ->
            val tolPx = if (pass == 0) {
                if (isDeepNarrow) max(6.0, maxDim * 0.009) else max(6.5, maxDim * 0.015)
            } else {
                if (isDeepNarrow) max(4.5, maxDim * 0.0065) else max(4.2, maxDim * 0.0088)
            }
            val tolSq = tolPx * tolPx

            val curFovDeg = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / focalPx))
            if (curFovDeg < minFovBound * 0.92 || curFovDeg > maxFovBound * 1.08) return null

            val centerSky = rot.mul(Vec3(0.0, 0.0, 1.0))
            val diagHalfRad = atan(hypot(imageWidth * 0.5, imageHeight * 0.5) / focalPx) * 1.14
            val diagHalfDeg = Math.toDegrees(diagHalfRad)
            val minCos = cos(diagHalfRad.coerceAtMost(1.48))

            val magLimit = when {
                curFovDeg < 6.5 -> 9.8f
                curFovDeg < 10.5 -> 8.6f
                curFovDeg < 22.0 -> 6.2f
                curFovDeg < 35.0 -> 4.90f
                curFovDeg < 58.0 -> 4.65f
                else -> 4.35f
            }
            val candidateStars: List<StarEntry> = if (curFovDeg < 22.0) {
                val maxRes = if (curFovDeg < 10.5) 140 else 48
                Tycho2Catalog.queryCone(centerSky, diagHalfDeg, maxMag = magLimit, maxResults = maxRes)
            } else {
                wideVerifyStars
            }

            val matchedBlobPts = ArrayList<DetectedStarBlob>(36)
            val matchedSky = ArrayList<Vec3>(36)
            val weights = ArrayList<Double>(36)
            val usedBlobs = BooleanArray(activeBlobLimit)

            logOdds = 0.0
            independentInliers = 0
            var expectedInteriorBright = 0
            var matchedInteriorBright = 0
            var testedNonSeedInFrame = 0

            val pBg = ((activeBlobLimit * PI * tolSq) / imgArea).coerceIn(1e-4, 0.35)

            for (star in candidateStars) {
                if (star.magnitude > magLimit) break
                if (star.j2000Vec.dot(centerSky) < minCos) continue

                val proj = j2000ToPixel(star.j2000Vec, rot, centerX, centerY, focalPx, radialK1, mirroredX) ?: continue
                if (proj.first < 0f || proj.first >= imageWidth || proj.second < 0f || proj.second >= imageHeight) continue

                // Cap in-frame verification catalog tests to ~45 brightest stars so ultra-dense Milky Way regions
                // cannot accumulate random coincidences!
                if (!seedIdSet.contains(star.id)) {
                    testedNonSeedInFrame++
                    val maxTest = if (isDeepNarrow) 120 else 46
                    if (testedNonSeedInFrame > maxTest) break
                }

                val isVeryBrightInterior = star.magnitude <= 2.3f &&
                    proj.first in (imageWidth * 0.08f)..(imageWidth * 0.92f) &&
                    proj.second in (imageHeight * 0.08f)..(imageHeight * 0.92f)
                if (isVeryBrightInterior) expectedInteriorBright++

                var bestBi = -1
                var bestD2 = tolSq
                for (bi in 0 until activeBlobLimit) {
                    if (usedBlobs[bi]) continue
                    val dx = (proj.first - allBlobs[bi].x).toDouble()
                    val dy = (proj.second - allBlobs[bi].y).toDouble()
                    val d2 = dx * dx + dy * dy
                    if (d2 < bestD2) {
                        bestD2 = d2
                        bestBi = bi
                    }
                }

                if (bestBi >= 0) {
                    usedBlobs[bestBi] = true
                    if (isVeryBrightInterior) matchedInteriorBright++

                    val b = allBlobs[bestBi]
                    matchedBlobPts.add(b)
                    matchedSky.add(star.j2000Vec)
                    val acc = 1.0 - (bestD2 / tolSq)
                    // Purely geometric accuracy weight (no relative image brightness / flat-field assumption!)
                    val w = 0.65 + 0.35 * acc
                    weights.add(w)

                    if (!seedIdSet.contains(star.id)) {
                        independentInliers++
                        logOdds += ln(1.0 / pBg) * (0.55 + 0.45 * acc)
                    }
                } else if (!seedIdSet.contains(star.id)) {
                    // Calibrated Bayesian miss penalty (bright stars penalized strongly; faint stars pay expected random-rate cost)
                    val inInterior = proj.first in (imageWidth * 0.1f)..(imageWidth * 0.9f) &&
                        proj.second in (imageHeight * 0.1f)..(imageHeight * 0.9f)
                    if (inInterior && star.magnitude <= 3.1f && allBlobs.size >= 12) {
                        logOdds -= (3.4 - star.magnitude) * 1.5
                    } else {
                        logOdds -= pBg * 2.2
                    }
                }
            }

            if (expectedInteriorBright >= 2 && matchedInteriorBright == 0 && allBlobs.size >= 10) {
                return null
            }

            totalInliers = matchedSky.size
            if (totalInliers < 4 || (pass == 0 && independentInliers < 1)) return null

            if (pass == 0 && totalInliers >= 5) {
                var a11 = 0.0; var a12 = 0.0; var a22 = 0.0
                var rhs1 = 0.0; var rhs2 = 0.0

                for (i in matchedSky.indices) {
                    val cam = rot.mulTranspose(matchedSky[i])
                    if (cam.z <= 0.2) continue
                    val tx = cam.x / cam.z
                    val ty = cam.y / cam.z
                    val r2 = tx * tx + ty * ty
                    val b = matchedBlobPts[i]
                    val pxEast = if (mirroredX) (b.x - centerX) else (centerX - b.x)
                    val pyNorth = centerY - b.y
                    val w = weights[i]

                    val dotTP = tx * pxEast + ty * pyNorth
                    a11 += w * r2
                    a12 += w * r2 * r2
                    a22 += w * r2 * r2 * r2
                    rhs1 += w * dotTP
                    rhs2 += w * r2 * dotTP
                }

                if (totalInliers >= 8 && !isDeepNarrow) {
                    val det = a11 * a22 - a12 * a12
                    if (det > 1e-9) {
                        val alpha = (a22 * rhs1 - a12 * rhs2) / det
                        val beta = (-a12 * rhs1 + a11 * rhs2) / det
                        val newFov = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / alpha))
                        if (alpha > 50.0 && newFov in (minFovBound * 0.9)..(maxFovBound * 1.1)) {
                            focalPx = alpha
                            radialK1 = (beta / alpha).coerceIn(-0.20, 0.14)
                        }
                    }
                } else if (a11 > 1e-6 && rhs1 > 0.0) {
                    val alpha = rhs1 / a11
                    val newFov = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / alpha))
                    if (newFov in (minFovBound * 0.9)..(maxFovBound * 1.1)) focalPx = alpha
                }

                val refinedCam = matchedBlobPts.map { b ->
                    pixelToCamVec(b.x, b.y, centerX, centerY, focalPx, radialK1, mirroredX)
                }
                rot = solveRotationHorn(refinedCam, matchedSky, weights.toDoubleArray())
            }
        }

        return CameraSolution(
            rotCamToJ2000 = rot,
            focalPx = focalPx,
            radialK1 = radialK1,
            mirroredX = mirroredX,
            logOdds = logOdds,
            totalInliers = totalInliers,
            independentInliers = independentInliers
        )
    }

    /**
     * Adaptive Photometric Limiting-Magnitude Matching against the unified Hipparcos + Tycho-2 catalog:
     * Tests at most `~1.75 * detectedBlobs` brightest in-frame catalog stars so smartphone photos NEVER
     * over-match invisible 8th-magnitude stars, while deep exposures / telephoto photos unlock V <= 10.0 automatically!
     */
    private fun buildAdaptiveTycho2Result(
        solution: CameraSolution,
        blobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        maxDim: Double
    ): PhotoSolveResult {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val rot = solution.rotCamToJ2000
        val focalPx = solution.focalPx
        val k1 = solution.radialK1
        val mirrored = solution.mirroredX

        val centerSky = rot.mul(Vec3(0.0, 0.0, 1.0))
        val (centerRa, centerDec) = Vec3.toRaDec(centerSky)
        val fovDeg = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / focalPx))

        val diagHalfRad = atan(hypot(imageWidth * 0.5, imageHeight * 0.5) / focalPx) * 1.14
        val diagHalfDeg = Math.toDegrees(diagHalfRad).coerceAtMost(90.0)

        // Upper ceiling by lens FOV; actual cutoff adapts dynamically to [blobs.size] below!
        val ceilingMag = when {
            fovDeg < 18.0 -> 10.0f
            fovDeg < 34.0 -> 8.8f
            fovDeg < 55.0 -> 7.4f
            else -> 6.8f
        }

        val coneStars = Tycho2Catalog.queryCone(
            centerJ2000 = centerSky,
            radiusDeg = diagHalfDeg,
            maxMag = ceilingMag,
            maxResults = 4500
        )

        // Dynamic in-frame star budget proportional to actual detected stars in the photo!
        // Prevents testing thousands of invisible 8th-mag stars on a 30-star low-exposure smartphone shot.
        val maxInFrameCatalogBudget = max(55, (blobs.size * 2.25).toInt() + 25)

        val brightTolSq = (max(5.5, maxDim * 0.0112)).let { it * it }
        val mediumTolSq = (max(4.4, maxDim * 0.0080)).let { it * it }
        val deepTolSq = (max(3.3, maxDim * 0.0055)).let { it * it }

        val usedBlobs = BooleanArray(blobs.size)
        val identified = ArrayList<IdentifiedPhotoStar>(min(blobs.size, 320))
        var inFrameTested = 0
        var effectiveMaxMag = 4.0f

        for (star in coneStars) {
            val proj = j2000ToPixel(star.j2000Vec, rot, centerX, centerY, focalPx, k1, mirrored) ?: continue
            if (proj.first < 0f || proj.first >= imageWidth || proj.second < 0f || proj.second >= imageHeight) continue

            inFrameTested++
            if (inFrameTested > maxInFrameCatalogBudget && star.magnitude > 5.0f) {
                break // Reached the true photometric limiting magnitude of this photo!
            }
            effectiveMaxMag = max(effectiveMaxMag, star.magnitude)

            val starTolSq = when {
                star.magnitude <= 5.0f -> brightTolSq
                star.magnitude <= 6.5f -> mediumTolSq
                else -> deepTolSq
            }

            var bestIdx = -1
            var bestD2 = starTolSq
            for (bi in blobs.indices) {
                if (usedBlobs[bi]) continue
                val dx = (proj.first - blobs[bi].x).toDouble()
                val dy = (proj.second - blobs[bi].y).toDouble()
                val d2 = dx * dx + dy * dy
                if (d2 < bestD2) {
                    bestD2 = d2
                    bestIdx = bi
                }
            }

            if (bestIdx >= 0) {
                usedBlobs[bestIdx] = true
                val b = blobs[bestIdx]
                val constObj = StarCatalog.constellationById[star.constellationId]
                    ?: StarCatalog.estimateConstellationAt(star.j2000Vec)
                identified.add(
                    IdentifiedPhotoStar(
                        star = star,
                        constellation = constObj,
                        normX = b.normX,
                        normY = b.normY,
                        detectedBlob = b,
                        pixelErrorPx = sqrt(bestD2).toFloat()
                    )
                )
            }
        }

        val fieldStars = ArrayList<FieldPhotoStar>()
        for (bi in blobs.indices) {
            if (usedBlobs[bi]) continue
            val b = blobs[bi]
            val camVec = pixelToCamVec(b.x, b.y, centerX, centerY, focalPx, k1, mirrored)
            val skyVec = rot.mul(camVec)
            val (ra, dec) = Vec3.toRaDec(skyVec)
            val constObj = StarCatalog.estimateConstellationAt(skyVec)
            fieldStars.add(
                FieldPhotoStar(
                    normX = b.normX,
                    normY = b.normY,
                    raHours = ra,
                    decDeg = dec,
                    constellation = constObj,
                    flux = b.flux
                )
            )
            if (fieldStars.size >= 150) break
        }

        val matchedCountByConst = identified.groupingBy { it.constellation.id }.eachCount()
        val overlays = ArrayList<PhotoConstellationOverlay>()
        val anchors = PhotoLineAnchors(coneStars, identified)

        for (constellation in StarCatalog.constellations) {
            val matchedCnt = matchedCountByConst[constellation.id] ?: 0
            if (matchedCnt == 0 && constellation.rank == 3) continue

            val segments = ArrayList<Pair<Pair<Float, Float>, Pair<Float, Float>>>()
            var sumX = 0f
            var sumY = 0f
            var cntPts = 0

            for ((v1, v2) in constellation.lineSegmentsJ2000) {
                val p1 = j2000ToPixel(v1, rot, centerX, centerY, focalPx, k1, mirrored) ?: continue
                val p2 = j2000ToPixel(v2, rot, centerX, centerY, focalPx, k1, mirrored) ?: continue
                val n1 = Pair(p1.first / imageWidth, p1.second / imageHeight)
                val n2 = Pair(p2.first / imageWidth, p2.second / imageHeight)

                val p1Inside = n1.first in -0.02f..1.02f && n1.second in -0.02f..1.02f
                val p2Inside = n2.first in -0.02f..1.02f && n2.second in -0.02f..1.02f
                val bothReasonable = n1.first in -0.35f..1.35f && n1.second in -0.35f..1.35f &&
                    n2.first in -0.35f..1.35f && n2.second in -0.35f..1.35f

                if ((p1Inside || p2Inside) && bothReasonable) {
                    val a = if (p1Inside) anchors.resolve(v1, n1) else n1
                    val b = if (p2Inside) anchors.resolve(v2, n2) else n2
                    segments.add(a to b)
                    if (a.first in 0f..1f && a.second in 0f..1f) { sumX += a.first; sumY += a.second; cntPts++ }
                    if (b.first in 0f..1f && b.second in 0f..1f) { sumX += b.first; sumY += b.second; cntPts++ }
                }
            }

            if (matchedCnt > 0) {
                val lx: Float
                val ly: Float
                if (cntPts > 0) {
                    lx = (sumX / cntPts).coerceIn(0.08f, 0.92f)
                    ly = (sumY / cntPts).coerceIn(0.06f, 0.94f)
                } else {
                    val members = identified.filter { it.constellation.id == constellation.id }
                    lx = (members.map { it.normX }.average().toFloat()).coerceIn(0.08f, 0.92f)
                    ly = (members.map { it.normY }.average().toFloat()).coerceIn(0.06f, 0.94f)
                }
                overlays.add(
                    PhotoConstellationOverlay(
                        constellation = constellation,
                        segments = segments,
                        labelNormX = lx,
                        labelNormY = ly,
                        matchedStarCount = matchedCnt
                    )
                )
            }
        }

        val summary = identified
            .groupBy { it.constellation }
            .map { (c, list) -> c to list.size }
            .sortedByDescending { it.second }

        val namedCount = identified.count { it.star.hasTraditionalChineseName }
        val tycOnlyCount = identified.size - namedCount
        val mainConsts = summary.take(5).joinToString("、") { "${it.first.nameZh}(${it.second}颗)" }
        val tycNote = if (tycOnlyCount > 0) "（含命名星 $namedCount 颗、Tycho-2 暗星 $tycOnlyCount 颗）" else ""

        return PhotoSolveResult(
            isSolved = true,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            statusMessage = "共识别出 ${identified.size} 颗恒星$tycNote，分布在 ${summary.size} 个星座：$mainConsts",
            centerRaHours = centerRa,
            centerDecDeg = centerDec,
            horizontalFovDeg = fovDeg,
            catalogDepthMag = effectiveMaxMag,
            detectedBlobCount = blobs.size,
            identifiedStars = identified.sortedBy { it.star.magnitude },
            fieldStars = fieldStars,
            constellationOverlays = overlays.sortedByDescending { it.matchedStarCount },
            constellationsSummary = summary
        )
    }

    // Internal search cutoff, independent of the residuals reported to the user.
    private const val EARLY_STOP_LOG_ODDS = 23.0 / 0.45

    private fun failedResult(imageWidth: Int, imageHeight: Int, blobCount: Int, msg: String): PhotoSolveResult {
        return PhotoSolveResult(
            isSolved = false,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            statusMessage = msg,
            centerRaHours = 0.0,
            centerDecDeg = 0.0,
            horizontalFovDeg = 0.0,
            catalogDepthMag = 0f,
            detectedBlobCount = blobCount,
            identifiedStars = emptyList(),
            fieldStars = emptyList(),
            constellationOverlays = emptyList(),
            constellationsSummary = emptyList()
        )
    }
}
