package com.starlens.ar.recognition

import com.starlens.ar.astronomy.Constellation
import com.starlens.ar.astronomy.StarCatalog
import com.starlens.ar.astronomy.StarEntry
import com.starlens.ar.astronomy.Vec3
import kotlin.math.*

/**
 * A Hipparcos catalog star matched to a detected star in the uploaded starry sky photo.
 */
data class IdentifiedPhotoStar(
    val star: StarEntry,
    val constellation: Constellation,
    val normX: Float,
    val normY: Float,
    val detectedBlob: DetectedStarBlob?,
    val pixelErrorPx: Float
)

/**
 * A detected fainter star (> Vmag 6.0) localized to exact (RA, Dec) and IAU 88 constellation via solved WCS.
 */
data class FieldPhotoStar(
    val normX: Float,
    val normY: Float,
    val raHours: Double,
    val decDeg: Double,
    val constellation: Constellation,
    val flux: Float
)

/**
 * Constellation line segments & label projected onto the uploaded photo's [0..1] coordinate space.
 */
data class PhotoConstellationOverlay(
    val constellation: Constellation,
    val segments: List<Pair<Pair<Float, Float>, Pair<Float, Float>>>,
    val labelNormX: Float,
    val labelNormY: Float,
    val matchedStarCount: Int
)

/**
 * Complete result of blind astrometric plate-solving on an uploaded starry sky image.
 */
data class PhotoSolveResult(
    val isSolved: Boolean,
    val confidencePercent: Int,
    val statusMessage: String,
    val centerRaHours: Double,
    val centerDecDeg: Double,
    val horizontalFovDeg: Double,
    val detectedBlobCount: Int,
    val identifiedStars: List<IdentifiedPhotoStar>,
    val fieldStars: List<FieldPhotoStar>,
    val constellationOverlays: List<PhotoConstellationOverlay>,
    val constellationsSummary: List<Pair<Constellation, Int>>
)

/**
 * Astrometry.net-style Blind Geometric Quad Plate Solver v2.0.
 *
 * Upgrades:
 * 1. Multi-Scale All-Sky Canonical 4-Star Quad Hash (fine 4°..16°, medium 13°..32°, wide 25°..60°) over ~340 bright + uniformized Hipparcos stars.
 * 2. Spatial `uniformize` seed selection so dense clusters or noisy corners never starve other sky quadrants.
 * 3. True Bayesian Log-Odds Verification (`lnOdds`) counting ONLY independent non-seed predicted star matches, eliminating false 4-star coincidences.
 * 4. Two-stage WCS refinement solving Horn SO(3) 3D rotation + exact focal length + radial lens distortion `k1`.
 * 5. Full-catalog deep star matching against all 5,044 Hipparcos stars (down to Vmag 6.0) across all 88 IAU constellations.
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

    /**
     * Index stars (~340 stars): brightest 260 stars across the sky PLUS brightest stars in each of 24 sky sectors
     * so sparser constellations (Triangulum, Aries, Pisces, Lynx, Cancer, Delphinus, Equuleus) have dense quads!
     */
    private val indexStars: List<StarEntry> by lazy {
        val all = StarCatalog.allStars
        val chosenIds = HashSet<Int>(400)
        val result = ArrayList<StarEntry>(360)

        for (s in all) {
            if (result.size >= 265) break
            if (chosenIds.add(s.hipId)) result.add(s)
        }

        // Ensure every RA/Dec sky sector (8 RA bins x 4 Dec bands = 32 cells) has at least 10 index stars!
        val sectorCounts = IntArray(32)
        for (s in result) {
            val raBin = ((s.raHours / 24.0) * 8.0).toInt().coerceIn(0, 7)
            val decBin = (((s.decDeg + 90.0) / 180.0) * 4.0).toInt().coerceIn(0, 3)
            sectorCounts[decBin * 8 + raBin]++
        }
        for (s in all) {
            if (s.magnitude > 4.65f) break
            val raBin = ((s.raHours / 24.0) * 8.0).toInt().coerceIn(0, 7)
            val decBin = (((s.decDeg + 90.0) / 180.0) * 4.0).toInt().coerceIn(0, 3)
            val sec = decBin * 8 + raBin
            if (sectorCounts[sec] < 11 && chosenIds.add(s.hipId)) {
                result.add(s)
                sectorCounts[sec]++
            }
        }
        result.sortedBy { it.magnitude }
    }

    /** Verification catalog (~1,450 stars down to Vmag 4.95) for fast hypothesis scoring. */
    private val verifyCatalogStars: List<StarEntry> by lazy {
        StarCatalog.allStars.filter { it.magnitude <= 4.95f }
    }

    private const val HASH_BINS = 16 // 16^4 = 65,536 buckets for fast O(1) lookup

    private val quadBuckets: Array<MutableList<CatalogQuad>?> by lazy {
        buildQuadIndex()
    }

    private val catalogTriangles: List<CatalogTriangle> by lazy {
        buildTriangleIndex()
    }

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

    private fun computeCanonicalQuad(vecs: Array<Vec3>, i0: Int, i1: Int, i2: Int, i3: Int): ComputedQuad? {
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
        if (angleDeg < 3.8f || angleDeg > 62.0f) return null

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

        // Require C and D to lie inside the circle of diameter AB (classic Astrometry.net geometric validity!)
        val dcSq = (xC - 0.5) * (xC - 0.5) + yC * yC
        val ddSq = (xD - 0.5) * (xD - 0.5) + yD * yD
        if (dcSq > 0.30 || ddSq > 0.30) return null // radius <= 0.548 * |AB|

        // Canonicalize A <-> B orientation so xC + xD <= 1.0
        if (xC + xD > 1.0) {
            val tmpAB = idA; idA = idB; idB = tmpAB
            xC = 1.0 - xC; yC = -yC
            xD = 1.0 - xD; yD = -yD
        }

        // Canonicalize C <-> D order so xC <= xD
        if (xC > xD) {
            val tmpCD = idC; idC = idD; idD = tmpCD
            val tx = xC; xC = xD; xD = tx
            val ty = yC; yC = yD; yD = ty
        }

        return ComputedQuad(
            posA = idA,
            posB = idB,
            posC = idC,
            posD = idD,
            xC = xC.toFloat(),
            yC = yC.toFloat(),
            xD = xD.toFloat(),
            yD = yD.toFloat(),
            angleABDeg = angleDeg
        )
    }

    private fun buildQuadIndex(): Array<MutableList<CatalogQuad>?> {
        val buckets = arrayOfNulls<MutableList<CatalogQuad>>(HASH_BINS * HASH_BINS * HASH_BINS * HASH_BINS)
        val n = indexStars.size
        val vecs = Array(n) { indexStars[it].j2000Vec }
        val seenKeys = HashSet<Long>(48_000)

        for (anchor in 0 until n) {
            // 3 angular scales: fine (3.8°..16°), medium (12°..32°), wide (24°..58°)
            val fineNbrs = ArrayList<Int>(7)
            val medNbrs = ArrayList<Int>(8)
            val wideNbrs = ArrayList<Int>(7)

            for (j in 0 until n) {
                if (j == anchor) continue
                val ang = vecs[anchor].angularSeparationDeg(vecs[j])
                if (ang in 3.8..16.5 && fineNbrs.size < 7) fineNbrs.add(j)
                if (ang in 12.0..33.0 && medNbrs.size < 8) medNbrs.add(j)
                if (ang in 24.0..58.0 && wideNbrs.size < 7) wideNbrs.add(j)
                if (fineNbrs.size >= 7 && medNbrs.size >= 8 && wideNbrs.size >= 7) break
            }

            for (neighbors in listOf(fineNbrs, medNbrs, wideNbrs)) {
                val m = neighbors.size
                if (m < 3) continue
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

                            val cq = computeCanonicalQuad(vecs, s0, s1, s2, s3) ?: continue
                            val b0 = hashBin(cq.xC, -0.05f, 1.05f)
                            val b1 = hashBin(cq.yC, -0.56f, 0.56f)
                            val b2 = hashBin(cq.xD, -0.05f, 1.05f)
                            val b3 = hashBin(cq.yD, -0.56f, 0.56f)
                            val bk = bucketKey(b0, b1, b2, b3)
                            val list = buckets[bk] ?: ArrayList<CatalogQuad>(4).also { buckets[bk] = it }
                            list.add(
                                CatalogQuad(
                                    idxA = cq.posA,
                                    idxB = cq.posB,
                                    idxC = cq.posC,
                                    idxD = cq.posD,
                                    xC = cq.xC,
                                    yC = cq.yC,
                                    xD = cq.xD,
                                    yD = cq.yD,
                                    angleABDeg = cq.angleABDeg
                                )
                            )
                        }
                    }
                }
            }
        }
        return buckets
    }

    private fun buildTriangleIndex(): List<CatalogTriangle> {
        val topCount = min(150, indexStars.size)
        val vecs = Array(topCount) { indexStars[it].j2000Vec }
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
        val sides = listOf(
            SideOpp(d01, i2),
            SideOpp(d12, i0),
            SideOpp(d20, i1)
        ).sortedByDescending { it.len }

        val maxLen = sides[0].len
        val midLen = sides[1].len
        val minLen = sides[2].len
        if (maxLen < 4.0 || maxLen > 52.0 || minLen < 1.2) return null

        val idxC = sides[0].oppIdx
        val idxA = sides[1].oppIdx
        val idxB = sides[2].oppIdx

        val det = vecs[idxA].cross(vecs[idxB]).dot(vecs[idxC])
        val sign = if (det >= 0.0) 1 else -1

        return CatalogTriangle(
            idxA = idxA,
            idxB = idxB,
            idxC = idxC,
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
        n[0][1] = syz - szy
        n[0][2] = szx - sxz
        n[0][3] = sxy - syx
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
            // 2-step Newton inversion of r_dist = r * (1 + k1 * r^2)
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

    /**
     * Solves directly from raw ARGB pixels using multi-pass adaptive star detection:
     * - Pass 1: Crisp point-source detector (handles sharp, dense, or foliage-occluded photos)
     * - Pass 2 (automatic fallback): Soft-focus multi-scale DoG detector (handles blurry, out-of-focus, hazy low-contrast photos!)
     */
    fun solvePixels(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        exifHorizontalFovDeg: Double? = null
    ): PhotoSolveResult {
        val sharpBlobs = StarImageDetector.detectStars(argbPixels, width, height, maxStars = 360, softFocusMode = false)
        val pass1 = solveFromDetections(sharpBlobs, width, height, exifHorizontalFovDeg)
        if (pass1.isSolved) return pass1

        // Automatic Pass 2: Blurry / low-clarity / hazy image recovery mode!
        val softBlobs = StarImageDetector.detectStars(argbPixels, width, height, maxStars = 320, softFocusMode = true)
        val pass2 = solveFromDetections(softBlobs, width, height, exifHorizontalFovDeg)
        if (pass2.isSolved) return pass2

        return if (softBlobs.size > sharpBlobs.size) pass2 else pass1
    }

    /**
     * Solves from extracted star blobs using Spatial Uniformized Seeds + 4-Star Quad Hash + Bayesian Log-Odds WCS.
     */
    fun solveFromDetections(
        blobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        exifHorizontalFovDeg: Double? = null
    ): PhotoSolveResult {
        if (blobs.size < 3) {
            return failedResult(
                blobs.size,
                "仅检测到 ${blobs.size} 个有效星点（已自动排除模糊噪斑与亮线），至少需要 4 颗清晰恒星才能解算星座。"
            )
        }

        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val maxDim = max(imageWidth, imageHeight).toDouble()

        // Spatially uniformized seed stars across 4x4 image grid so every sky quadrant contributes clean quads
        val seeds = StarImageDetector.selectUniformizedSeeds(blobs, imageWidth, imageHeight, maxSeeds = 21)
        val topN = seeds.size

        // Trial horizontal FOVs: 63° (24mm smartphone 1x), 50°, 76° (ultra-wide/crop), 38° (50mm), 26°, 90°, 18°
        val trialFovs = LinkedHashSet<Double>()
        if (exifHorizontalFovDeg != null && exifHorizontalFovDeg in 8.0..125.0) {
            trialFovs.add(exifHorizontalFovDeg)
            trialFovs.add((exifHorizontalFovDeg * 0.88).coerceIn(10.0, 120.0))
            trialFovs.add((exifHorizontalFovDeg * 1.14).coerceIn(10.0, 120.0))
        }
        trialFovs.addAll(listOf(63.0, 50.0, 76.0, 38.0, 26.0, 90.0, 18.0))

        var bestSolution: CameraSolution? = null

        // Phase 1: 4-Star Canonical Quad Hash Search
        if (topN >= 4) {
            for (mirrored in listOf(false, true)) {
                if (mirrored && bestSolution != null && bestSolution.logOdds >= 22.0) break

                for (fovDeg in trialFovs) {
                    val focalPx = (imageWidth * 0.5) / tan(Math.toRadians(fovDeg * 0.5))
                    val camVecs = Array(topN) { i ->
                        pixelToCamVec(seeds[i].x, seeds[i].y, centerX, centerY, focalPx, 0.0, mirrored)
                    }

                    for (i0 in 0 until topN - 3) {
                        for (i1 in i0 + 1 until topN - 2) {
                            for (i2 in i1 + 1 until topN - 1) {
                                for (i3 in i2 + 1 until topN) {
                                    val pq = computeCanonicalQuad(camVecs, i0, i1, i2, i3) ?: continue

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
                                                    val list = quadBuckets[bucketKey(b0, b1, b2, b3)] ?: continue
                                                    for (cq in list) {
                                                        if (abs(cq.angleABDeg - pq.angleABDeg) > max(4.0f, cq.angleABDeg * 0.22f)) continue
                                                        val dxC = cq.xC - pq.xC
                                                        val dyC = cq.yC - pq.yC
                                                        val dxD = cq.xD - pq.xD
                                                        val dyD = cq.yD - pq.yD
                                                        if (dxC * dxC + dyC * dyC + dxD * dxD + dyD * dyD > 0.0016f) continue

                                                        val sol = verifyAndRefineBayesian(
                                                            seedBlobs = arrayOf(seeds[pq.posA], seeds[pq.posB], seeds[pq.posC], seeds[pq.posD]),
                                                            catIndices = intArrayOf(cq.idxA, cq.idxB, cq.idxC, cq.idxD),
                                                            allBlobs = blobs,
                                                            imageWidth = imageWidth,
                                                            imageHeight = imageHeight,
                                                            initialFocalPx = focalPx,
                                                            mirroredX = mirrored
                                                        ) ?: continue

                                                        if (bestSolution == null || sol.logOdds > bestSolution.logOdds) {
                                                            bestSolution = sol
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    // Unmistakable Bayesian lock (odds > e^55 ~= 10^24 to 1!) -> immediate early exit!
                                    if (bestSolution != null && bestSolution.logOdds >= 55.0 && bestSolution.independentInliers >= 10) {
                                        break
                                    }
                                }
                                if (bestSolution != null && bestSolution.logOdds >= 55.0 && bestSolution.independentInliers >= 10) break
                            }
                            if (bestSolution != null && bestSolution.logOdds >= 55.0 && bestSolution.independentInliers >= 10) break
                        }
                        if (bestSolution != null && bestSolution.logOdds >= 55.0 && bestSolution.independentInliers >= 10) break
                    }
                    if (bestSolution != null && bestSolution.logOdds >= 45.0 && bestSolution.independentInliers >= 8) {
                        break
                    }
                }
            }
        }

        // Phase 2: 3-Star Spherical Triangle Fallback (for tight crops with only 3~5 stars)
        if (bestSolution == null || bestSolution.logOdds < 13.5) {
            val triTop = min(9, seeds.size)
            for (fovDeg in listOf(42.0, 62.0, 26.0, 80.0)) {
                val focalPx = (imageWidth * 0.5) / tan(Math.toRadians(fovDeg * 0.5))
                val camVecs = Array(triTop) { i ->
                    pixelToCamVec(seeds[i].x, seeds[i].y, centerX, centerY, focalPx, 0.0, false)
                }
                for (i0 in 0 until triTop - 2) {
                    for (i1 in i0 + 1 until triTop - 1) {
                        for (i2 in i1 + 1 until triTop) {
                            val pt = makeTriangle(camVecs, i0, i1, i2) ?: continue
                            for (ct in catalogTriangles) {
                                if (ct.signedOrientation != pt.signedOrientation) continue
                                if (abs(ct.maxAngleDeg - pt.maxAngleDeg) > max(4.5f, ct.maxAngleDeg * 0.24f)) continue
                                if (abs(ct.ratioBC - pt.ratioBC) > 0.024f || abs(ct.ratioAC - pt.ratioAC) > 0.024f) continue

                                val sol = verifyAndRefineBayesian(
                                    seedBlobs = arrayOf(seeds[pt.idxA], seeds[pt.idxB], seeds[pt.idxC]),
                                    catIndices = intArrayOf(ct.idxA, ct.idxB, ct.idxC),
                                    allBlobs = blobs,
                                    imageWidth = imageWidth,
                                    imageHeight = imageHeight,
                                    initialFocalPx = focalPx,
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
        if (winner == null || winner.independentInliers < minIndep || winner.logOdds < 13.0) {
            return failedResult(
                blobs.size,
                "检测到 ${blobs.size} 个星点候选（已过滤模糊亮斑与亮线），但独立天球对数似然未达安全阈值，已拒绝不可靠匹配。建议拍摄包含更完整星群的画面。"
            )
        }

        return buildDeepSolvedResult(
            solution = winner,
            blobs = blobs,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            maxDim = maxDim
        )
    }

    /**
     * Bayesian Log-Odds Verification & Two-Stage (R, focalPx, radialK1) WCS Refinement.
     * Crucially: seed quad stars are excluded from independent log-odds evidence so a random 4-star quad NEVER self-validates!
     */
    private fun verifyAndRefineBayesian(
        seedBlobs: Array<DetectedStarBlob>,
        catIndices: IntArray,
        allBlobs: List<DetectedStarBlob>,
        imageWidth: Int,
        imageHeight: Int,
        initialFocalPx: Double,
        mirroredX: Boolean
    ): CameraSolution? {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val maxDim = max(imageWidth, imageHeight).toDouble()
        val imgArea = (imageWidth * imageHeight).toDouble()

        val s0 = indexStars[catIndices[0]].j2000Vec
        val s1 = indexStars[catIndices[1]].j2000Vec
        val skyAngleRad = Math.toRadians(s0.angularSeparationDeg(s1))
        val pixDist = hypot((seedBlobs[0].x - seedBlobs[1].x).toDouble(), (seedBlobs[0].y - seedBlobs[1].y).toDouble())
        if (skyAngleRad < 0.02 || pixDist < 14.0) return null

        var focalPx = ((pixDist * 0.5) / tan(skyAngleRad * 0.5)) * 0.65 + initialFocalPx * 0.35
        var radialK1 = 0.0

        val impliedFov = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / focalPx))
        if (impliedFov < 7.0 || impliedFov > 130.0) return null

        val seedCam = seedBlobs.map { b -> pixelToCamVec(b.x, b.y, centerX, centerY, focalPx, 0.0, mirroredX) }
        val seedSky = catIndices.map { idx -> indexStars[idx].j2000Vec }
        var rot = solveRotationHorn(seedCam, seedSky)

        // Fast seed residual gate before scanning verification catalog
        val seedGateSq = (maxDim * 0.032).let { it * it }
        for (k in seedBlobs.indices) {
            val proj = j2000ToPixel(seedSky[k], rot, centerX, centerY, focalPx, 0.0, mirroredX) ?: return null
            val dx = proj.first - seedBlobs[k].x
            val dy = proj.second - seedBlobs[k].y
            if (dx * dx + dy * dy > seedGateSq) return null
        }

        val seedHipSet = HashSet<Int>(6)
        for (idx in catIndices) seedHipSet.add(indexStars[idx].hipId)

        val activeBlobLimit = min(85, allBlobs.size)
        var logOdds = 0.0
        var totalInliers = 0
        var independentInliers = 0

        // 2-Pass Refinement: Pass 0 locks inliers & solves (focalPx, radialK1, R); Pass 1 evaluates strict sub-percent Bayesian log-odds!
        repeat(2) { pass ->
            val tolPx = if (pass == 0) max(6.5, maxDim * 0.015) else max(4.2, maxDim * 0.0088)
            val tolSq = tolPx * tolPx

            val curFovDeg = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / focalPx))
            val magLimit = when {
                curFovDeg < 32.0 -> 4.95f
                curFovDeg < 58.0 -> 4.65f
                else -> 4.35f
            }

            val centerSky = rot.mul(Vec3(0.0, 0.0, 1.0))
            val diagHalfRad = atan(hypot(imageWidth * 0.5, imageHeight * 0.5) / focalPx) * 1.14
            val minCos = cos(diagHalfRad.coerceAtMost(1.45))

            val matchedBlobPts = ArrayList<DetectedStarBlob>(32)
            val matchedSky = ArrayList<Vec3>(32)
            val weights = ArrayList<Double>(32)
            val usedBlobs = BooleanArray(activeBlobLimit)

            logOdds = 0.0
            independentInliers = 0
            var expectedInteriorBright = 0
            var matchedInteriorBright = 0

            // Random coincidence probability per catalog test star inside tolPx disk
            val pBg = ((activeBlobLimit * PI * tolSq) / imgArea).coerceIn(1e-4, 0.35)

            for (star in verifyCatalogStars) {
                if (star.magnitude > magLimit) break
                if (star.j2000Vec.dot(centerSky) < minCos) continue

                val proj = j2000ToPixel(star.j2000Vec, rot, centerX, centerY, focalPx, radialK1, mirroredX) ?: continue
                if (proj.first < 0f || proj.first >= imageWidth || proj.second < 0f || proj.second >= imageHeight) continue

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
                    val w = (6.5 - star.magnitude.coerceIn(-1.5f, 5.5f)).toDouble()
                    weights.add(w)

                    // ONLY non-seed independent matches contribute positive Bayesian log-odds!
                    if (!seedHipSet.contains(star.hipId)) {
                        independentInliers++
                        val acc = 1.0 - (bestD2 / tolSq)
                        val rankBoost = if (bestBi < 18) 1.25 else 0.95
                        val starBoost = ln(1.0 / pBg) * (0.55 + 0.45 * acc) * rankBoost + (w * 0.25)
                        logOdds += starBoost
                    }
                } else if (!seedHipSet.contains(star.hipId) && star.magnitude <= 3.0f) {
                    // Mild penalty for bright catalog stars inside interior that had no detected star
                    val inInterior = proj.first in (imageWidth * 0.1f)..(imageWidth * 0.9f) &&
                        proj.second in (imageHeight * 0.1f)..(imageHeight * 0.9f)
                    if (inInterior && allBlobs.size >= 12) {
                        logOdds -= (3.3 - star.magnitude) * 1.4
                    }
                }
            }

            // If sky patch claims multiple <=2.3 mag stars inside frame and almost none matched -> false alignment
            if (expectedInteriorBright >= 2 && matchedInteriorBright == 0 && allBlobs.size >= 10) {
                return null
            }

            totalInliers = matchedSky.size
            if (totalInliers < 4 || (pass == 0 && independentInliers < 1)) return null

            if (pass == 0 && totalInliers >= 5) {
                // Jointly solve linear least-squares for (alpha = focalPx, beta = focalPx * k1):
                // pixelOffset = alpha * t + beta * (r^2 * t)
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
                        if (alpha > 50.0 && newFov in 7.0..130.0) {
                            focalPx = alpha
                            radialK1 = (beta / alpha).coerceIn(-0.20, 0.14)
                        }
                    }
                } else if (a11 > 1e-6 && rhs1 > 0.0) {
                    val alpha = rhs1 / a11
                    val newFov = Math.toDegrees(2.0 * atan((imageWidth * 0.5) / alpha))
                    if (newFov in 7.0..130.0) focalPx = alpha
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
     * Once WCS (R, focalPx, radialK1) is locked with high Bayesian certainty, matches ALL 5,044 Hipparcos stars
     * (down to Vmag 6.0) against ALL detected photo stars (up to 360 stars!) across all 88 IAU constellations!
     */
    private fun buildDeepSolvedResult(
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

        val diagHalfRad = atan(hypot(imageWidth * 0.5, imageHeight * 0.5) / focalPx) * 1.15
        val minCos = cos(diagHalfRad.coerceAtMost(1.48))

        val tolPx = max(5.5, maxDim * 0.0115) // ~11px on 1024px -> tight & accurate!
        val tolSq = tolPx * tolPx
        val usedBlobs = BooleanArray(blobs.size)
        val identified = ArrayList<IdentifiedPhotoStar>(128)

        // Match all 5,044 Hipparcos stars (sorted brightest-first) against all detected photo star centroids!
        for (star in StarCatalog.allStars) {
            if (star.j2000Vec.dot(centerSky) < minCos) continue
            val proj = j2000ToPixel(star.j2000Vec, rot, centerX, centerY, focalPx, k1, mirrored) ?: continue
            if (proj.first < 0f || proj.first >= imageWidth || proj.second < 0f || proj.second >= imageHeight) continue

            // Tighter matching radius for very faint 5.3~6.0 mag stars to avoid accidental matches in crowded fields
            val starTolSq = if (star.magnitude <= 4.8f) tolSq else (tolSq * 0.55)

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

        // Localize remaining fainter (> Vmag 6.0) detected stars to exact (RA, Dec) & 88-Constellation!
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

        // Build 88-constellation line overlays for constellations present in the photo!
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
                // Only draw segments whose endpoints are reasonably close to or inside the image (no wild offscreen lines!)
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

        val conf = (75 + min(24, (solution.logOdds * 0.45).toInt())).coerceIn(78, 99)
        val mainConsts = summary.take(5).joinToString("、") { "${it.first.nameZh}(${it.second}颗)" }

        return PhotoSolveResult(
            isSolved = true,
            confidencePercent = conf,
            statusMessage = "共识别出 ${identified.size} 颗恒星，分布在 ${summary.size} 个星座：$mainConsts",
            centerRaHours = centerRa,
            centerDecDeg = centerDec,
            horizontalFovDeg = fovDeg,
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
            detectedBlobCount = blobCount,
            identifiedStars = emptyList(),
            fieldStars = emptyList(),
            constellationOverlays = emptyList(),
            constellationsSummary = emptyList()
        )
    }
}
