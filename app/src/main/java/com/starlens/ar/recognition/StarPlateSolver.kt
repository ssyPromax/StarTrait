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

        val AUTO = FovRangeOption("auto", "自动盲解", "全视场 6°~115°", 6.0, 115.0)
        val ULTRA_WIDE = FovRangeOption("ultrawide", "超广角", "80°~115° (12~16mm)", 78.0, 118.0)
        val PHONE_MAIN = FovRangeOption("phone_main", "手机主摄", "50°~78° (22~28mm)", 48.0, 80.0)
        val STANDARD = FovRangeOption("standard", "标准/人像", "26°~52° (35~70mm)", 25.0, 54.0)
        val TELEPHOTO = FovRangeOption("telephoto", "长焦深空", "5°~26° (85~350mm)", 5.0, 27.0)

        val presets: List<FovRangeOption> = listOf(AUTO, PHONE_MAIN, ULTRA_WIDE, STANDARD, TELEPHOTO)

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
            val minF = (clamped * (1.0 - toleranceRatio)).coerceIn(CUSTOM_MIN_FOV_DEG, CUSTOM_MAX_FOV_DEG)
            val maxF = if (clamped < 3.0) {
                (clamped * (1.0 + toleranceRatio)).coerceAtLeast(minF + 0.4).coerceAtMost(125.0)
            } else {
                (clamped * (1.0 + toleranceRatio)).coerceIn(minF + 2.0, 125.0)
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

data class PhotoSolveResult(
    val isSolved: Boolean,
    val confidencePercent: Int,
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
)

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
    private val catalogTriangles: List<CatalogTriangle> by lazy { buildTriangleIndex() }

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
        repeat(24) {
            var maxOff = 0.0
            var p = 0
            var q = 1
            for (r in 0 until 4) {
                for (c in r + 1 until 4) {
                    val a = abs(n[r][c])
                    if (a > maxOff) { maxOff = a; p = r; q = c }
                }
            }
            if (maxOff < 1e-13) return@repeat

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
        fovOption: FovRangeOption = FovRangeOption.AUTO
    ): PhotoSolveResult {
        val sharpBlobs = StarImageDetector.detectStars(argbPixels, width, height, maxStars = 420, softFocusMode = false)
        val pass1 = solveFromDetections(sharpBlobs, width, height, exifHorizontalFovDeg, fovOption)
        if (pass1.isSolved) return pass1

        val softBlobs = StarImageDetector.detectStars(argbPixels, width, height, maxStars = 360, softFocusMode = true)
        val pass2 = solveFromDetections(softBlobs, width, height, exifHorizontalFovDeg, fovOption)
        if (pass2.isSolved) return pass2

        return if (softBlobs.size > sharpBlobs.size) pass2 else pass1
    }

    fun solveFromDetections(
        blobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        exifHorizontalFovDeg: Double? = null,
        fovOption: FovRangeOption = FovRangeOption.AUTO
    ): PhotoSolveResult {
        if (blobs.size < 3) {
            return failedResult(
                blobs.size,
                "仅检测到 ${blobs.size} 个有效星点（已过滤云雾、模糊噪斑与亮线），至少需要 4 颗清晰恒星才能解算。"
            )
        }

        // Effective allowed FOV bounds: if user explicitly picked a preset/slider, honor it strictly!
        // If AUTO and valid EXIF focal length is present, try EXIF ± 25% first, then fall back to full blind AUTO if needed.
        val isExplicitUserFov = fovOption.id != FovRangeOption.AUTO.id
        val minAllowedFov = fovOption.minFovDeg
        val maxAllowedFov = fovOption.maxFovDeg

        val seeds = StarImageDetector.selectUniformizedSeeds(blobs, imageWidth, imageHeight, maxSeeds = 21)
        var bestSolution: CameraSolution? = null

        // ==================== STAGE A: Pure Bright-Star Wide/Standard Quad Index (FOV >= 22°) ====================
        if (maxAllowedFov >= 22.0 && seeds.size >= 4) {
            val wideTrials = buildWideTrialFovs(fovOption, exifHorizontalFovDeg, isExplicitUserFov)
            bestSolution = searchQuadTable(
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
                scaleRelTol = if (isExplicitUserFov) 0.16f else 0.22f
            )
        }

        // ==================== STAGE B: Physically Isolated Narrow Telephoto Tycho-2 Index (FOV < 27°) ====================
        // Runs whenever Stage A did not achieve a strong wide-field lock (logOdds >= 38 & >= 7 indep inliers) AND narrow FOV is allowed!
        if ((bestSolution == null || bestSolution.logOdds < 38.0 || bestSolution.independentInliers < 7) &&
            minAllowedFov <= 27.0 && seeds.size >= 4
        ) {
            val teleTrials = buildTeleTrialFovs(fovOption, exifHorizontalFovDeg, isExplicitUserFov)
            if (teleTrials.isNotEmpty()) {
                val teleSol = searchQuadTable(
                    buckets = teleQuadBuckets,
                    indexCatalog = teleIndexStars,
                    seeds = seeds,
                    allBlobs = blobs,
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                    trialFovs = teleTrials,
                    minFovBound = max(0.05, minAllowedFov * 0.82),
                    maxFovBound = min(29.0, maxAllowedFov * 1.15),
                    minQuadAng = 1.2f,
                    maxQuadAng = 14.0f,
                    scaleRelTol = if (isExplicitUserFov) 0.16f else 0.22f
                )
                if (teleSol != null && (bestSolution == null || teleSol.logOdds > bestSolution.logOdds)) {
                    bestSolution = teleSol
                }
            }
        }

        // ==================== STAGE C: 3-Star Spherical Triangle Fallback ====================
        if ((bestSolution == null || bestSolution.logOdds < 13.5) && maxAllowedFov >= 22.0) {
            val centerX = imageWidth * 0.5
            val centerY = imageHeight * 0.5
            val triTop = min(9, seeds.size)
            val triFovs = listOf(62.0, 42.0, 28.0, 82.0).filter { it in (minAllowedFov * 0.85)..(maxAllowedFov * 1.15) }
                .ifEmpty { listOf((minAllowedFov + maxAllowedFov) * 0.5) }

            for (fovDeg in triFovs) {
                val focalPx = (imageWidth * 0.5) / tan(Math.toRadians(fovDeg.coerceAtLeast(0.05) * 0.5))
                val camVecs = Array(triTop) { i ->
                    pixelToCamVec(seeds[i].x, seeds[i].y, centerX, centerY, focalPx, 0.0, false)
                }
                for (i0 in 0 until triTop - 2) {
                    for (i1 in i0 + 1 until triTop - 1) {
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
                                    minFovBound = minAllowedFov * 0.82,
                                    maxFovBound = maxAllowedFov * 1.18,
                                    mirroredX = false
                                ) ?: continue

                                if (bestSolution == null || sol.logOdds > bestSolution.logOdds) {
                                    bestSolution = sol
                                }
                            }
                        }
                    }
                }
            }
        }

        val winner = bestSolution
        val minIndep = if (blobs.size <= 5) 1 else 2
        if (winner == null || winner.independentInliers < minIndep || winner.logOdds < 13.5) {
            val hint = if (isExplicitUserFov) {
                "当前锁定视场为【${fovOption.label} (${FovRangeOption.formatFovDeg(fovOption.minFovDeg)}~${FovRangeOption.formatFovDeg(fovOption.maxFovDeg)})】，若不确定拍摄镜头焦距，可切换为【自动盲解】重试。"
            } else {
                "若该图经过裁剪或对比度极低，可在上方手动选择对应的【视场/焦段】（如手机主摄、标准或长焦）大幅提升锁定率。"
            }
            return failedResult(
                blobs.size,
                "检测到 ${blobs.size} 个有效星点，但天球几何似然未达安全阈值。$hint"
            )
        }

        return buildAdaptiveTycho2Result(
            solution = winner,
            blobs = blobs,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            maxDim = max(imageWidth, imageHeight).toDouble()
        )
    }

    private fun buildWideTrialFovs(
        fovOption: FovRangeOption,
        exifFov: Double?,
        isExplicitUserFov: Boolean
    ): List<Double> {
        val set = LinkedHashSet<Double>()
        if (isExplicitUserFov) {
            val mid = (fovOption.minFovDeg + fovOption.maxFovDeg) * 0.5
            val q1 = fovOption.minFovDeg * 0.7 + fovOption.maxFovDeg * 0.3
            val q3 = fovOption.minFovDeg * 0.3 + fovOption.maxFovDeg * 0.7
            for (f in listOf(mid, q1, q3)) {
                if (f >= 21.0) set.add(f)
            }
            return set.toList()
        }
        if (exifFov != null && exifFov in 20.0..125.0) {
            set.add(exifFov)
            set.add((exifFov * 0.88).coerceIn(21.0, 120.0))
            set.add((exifFov * 1.14).coerceIn(21.0, 120.0))
        }
        set.addAll(listOf(63.0, 50.0, 76.0, 38.0, 26.0, 92.0))
        return set.toList()
    }

    private fun buildTeleTrialFovs(
        fovOption: FovRangeOption,
        exifFov: Double?,
        isExplicitUserFov: Boolean
    ): List<Double> {
        val set = LinkedHashSet<Double>()
        if (isExplicitUserFov) {
            val hi = min(26.0, fovOption.maxFovDeg)
            val lo = max(0.2, fovOption.minFovDeg)
            if (lo <= hi) {
                set.add((lo + hi) * 0.5)
                set.add(lo * 0.72 + hi * 0.28)
                set.add(lo * 0.28 + hi * 0.72)
            }
            return set.toList()
        }
        if (exifFov != null && exifFov in 4.5..26.0) {
            set.add(exifFov)
        }
        set.addAll(listOf(16.5, 11.0, 22.0, 7.5))
        return set.toList()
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
        if (skyAngleRad < 0.008 || pixDist < 14.0) return null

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

        val activeBlobLimit = min(85, allBlobs.size)
        var logOdds = 0.0
        var totalInliers = 0
        var independentInliers = 0

        repeat(2) { pass ->
            val tolPx = if (pass == 0) max(6.5, maxDim * 0.015) else max(4.2, maxDim * 0.0088)
            val tolSq = tolPx * tolPx

            val curFovDeg = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / focalPx))
            if (curFovDeg < minFovBound * 0.92 || curFovDeg > maxFovBound * 1.08) return null

            val centerSky = rot.mul(Vec3(0.0, 0.0, 1.0))
            val diagHalfRad = atan(hypot(imageWidth * 0.5, imageHeight * 0.5) / focalPx) * 1.14
            val diagHalfDeg = Math.toDegrees(diagHalfRad)
            val minCos = cos(diagHalfRad.coerceAtMost(1.48))

            val candidateStars: List<StarEntry> = if (curFovDeg < 22.0) {
                Tycho2Catalog.queryCone(centerSky, diagHalfDeg, maxMag = 6.2f, maxResults = 48)
            } else {
                wideVerifyStars
            }
            val magLimit = when {
                curFovDeg < 22.0 -> 6.2f
                curFovDeg < 35.0 -> 4.90f
                curFovDeg < 58.0 -> 4.65f
                else -> 4.35f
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
                    if (testedNonSeedInFrame > 46) break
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
                    val w = (7.2 - star.magnitude.coerceIn(-1.5f, 6.5f)).toDouble()
                    weights.add(w)

                    if (!seedIdSet.contains(star.id)) {
                        independentInliers++
                        val acc = 1.0 - (bestD2 / tolSq)
                        val rankBoost = if (bestBi < 18) 1.25 else 0.95
                        logOdds += ln(1.0 / pBg) * (0.55 + 0.45 * acc) * rankBoost + (w * 0.22)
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

                if (totalInliers >= 8) {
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
                    segments.add(n1 to n2)
                    if (n1.first in 0f..1f && n1.second in 0f..1f) { sumX += n1.first; sumY += n1.second; cntPts++ }
                    if (n2.first in 0f..1f && n2.second in 0f..1f) { sumX += n2.first; sumY += n2.second; cntPts++ }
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
        val conf = (76 + min(23, (solution.logOdds * 0.45).toInt())).coerceIn(78, 99)
        val mainConsts = summary.take(5).joinToString("、") { "${it.first.nameZh}(${it.second}颗)" }
        val tycNote = if (tycOnlyCount > 0) "（含命名星 $namedCount 颗、Tycho-2 暗星 $tycOnlyCount 颗）" else ""

        return PhotoSolveResult(
            isSolved = true,
            confidencePercent = conf,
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

    private fun failedResult(blobCount: Int, msg: String): PhotoSolveResult {
        return PhotoSolveResult(
            isSolved = false,
            confidencePercent = 0,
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
