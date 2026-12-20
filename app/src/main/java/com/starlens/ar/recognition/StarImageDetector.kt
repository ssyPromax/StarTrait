package com.starlens.ar.recognition

import kotlin.math.*

/**
 * Detected point-like star source extracted from an uploaded night-sky image.
 */
data class DetectedStarBlob(
    val x: Float,              // Sub-pixel X in working image [0 .. width)
    val y: Float,              // Sub-pixel Y in working image [0 .. height)
    val normX: Float,          // Normalized X [0 .. 1]
    val normY: Float,          // Normalized Y [0 .. 1]
    val flux: Float,           // Background-subtracted integrated point flux
    val peakSignal: Float,     // Prominence above local sky ring median
    val snr: Float,            // Local signal-to-noise ratio (prominence / localSigma)
    val sharpness: Float = 1f  // Point-concentration quality score
)

/**
 * Astrophysical Point-Source Detector v2.0.
 *
 * Specifically engineered for real smartphone night-sky photos:
 * 1. Dual-Envelope Sky Background & Silhouette Guard: eliminates backlit sky holes through tree leaves / buildings.
 * 2. Antipodal Ring & Azimuthal Sector Tests: eliminates bright lines, satellite/airplane trails, wires, and cloud rims.
 * 3. Concentration (Sharpness) & 2D Moment Tensor Eigenvalue Filter: eliminates blurry diffuse blobs and motion streaks.
 * 4. Multi-scale recovery mode (`softFocusMode = true`) for blurry, out-of-focus, hazy, or low-contrast images.
 * 5. High-capacity extraction (up to 360 stars) + Astrometry.net `uniformize` spatial grid seed selection.
 */
object StarImageDetector {

    // 16-point circle offsets for radii 5, 8, and 11.
    private val ring5X = intArrayOf(5, 5, 4, 2, 0, -2, -4, -5, -5, -5, -4, -2, 0, 2, 4, 5)
    private val ring5Y = intArrayOf(0, 2, 4, 5, 5, 5, 4, 2, 0, -2, -4, -5, -5, -5, -4, -2)

    private val ring8X = intArrayOf(8, 7, 6, 3, 0, -3, -6, -7, -8, -7, -6, -3, 0, 3, 6, 7)
    private val ring8Y = intArrayOf(0, 3, 6, 7, 8, 7, 6, 3, 0, -3, -6, -7, -8, -7, -6, -3)

    private val ring11X = intArrayOf(11, 10, 8, 4, 0, -4, -8, -10, -11, -10, -8, -4, 0, 4, 8, 10)
    private val ring11Y = intArrayOf(0, 4, 8, 10, 11, 10, 8, 4, 0, -4, -8, -10, -11, -10, -8, -4)

    fun detectStars(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        maxStars: Int = 360,
        softFocusMode: Boolean = false,
        checkActive: () -> Unit = {}
    ): List<DetectedStarBlob> {
        if (width < 48 || height < 48 || argbPixels.size < width * height) {
            return emptyList()
        }

        checkActive()
        val total = width * height
        val rawLum = FloatArray(total)
        for (i in 0 until total) {
            val c = argbPixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            rawLum[i] = 0.22f * r + 0.50f * g + 0.28f * b
        }

        // 1. Tile-based local background median, open-sky upper envelope (for silhouette/tree-gap rejection), and local noise sigma
        val gridCols = 28
        val gridRows = 28
        val tileUpper = FloatArray(gridCols * gridRows)
        val tileSigma = FloatArray(gridCols * gridRows)
        val buf = FloatArray(300)
        val diffBuf = FloatArray(300)

        for (gy in 0 until gridRows) {
            checkActive()
            val y0 = (gy * height) / gridRows
            val y1 = ((gy + 1) * height) / gridRows
            val stepY = max(1, (y1 - y0) / 14)
            for (gx in 0 until gridCols) {
                val x0 = (gx * width) / gridCols
                val x1 = ((gx + 1) * width) / gridCols
                val stepX = max(1, (x1 - x0) / 14)
                var cnt = 0
                var y = y0
                while (y < y1 && cnt < buf.size) {
                    var x = x0
                    while (x < x1 && cnt < buf.size) {
                        buf[cnt++] = rawLum[y * width + x]
                        x += stepX
                    }
                    y += stepY
                }
                val idx = gy * gridCols + gx
                if (cnt > 4) {
                    buf.sort(0, cnt)
                    val med = buf[cnt / 2]
                    tileUpper[idx] = buf[(cnt * 86) / 100]
                    for (k in 0 until cnt) diffBuf[k] = abs(buf[k] - med)
                    diffBuf.sort(0, cnt)
                    tileSigma[idx] = (diffBuf[cnt / 2] * 1.4826f).coerceIn(1.1f, 16.0f)
                } else {
                    tileUpper[idx] = 0f
                    tileSigma[idx] = 2.0f
                }
            }
        }

        // Dilate tileUpper over 3x3 neighbor tiles so tiles covered 80% by dark tree branches
        // still know the true luminance of adjacent open sky!
        val skyEnvelopeGrid = FloatArray(gridCols * gridRows)
        val smoothSigmaGrid = FloatArray(gridCols * gridRows)
        for (gy in 0 until gridRows) {
            for (gx in 0 until gridCols) {
                var maxEnv = 0f
                var sumSig = 0f
                var cnt = 0
                for (dy in -1..1) {
                    val ny = (gy + dy).coerceIn(0, gridRows - 1)
                    for (dx in -1..1) {
                        val nx = (gx + dx).coerceIn(0, gridCols - 1)
                        val u = tileUpper[ny * gridCols + nx]
                        if (u > maxEnv) maxEnv = u
                        sumSig += tileSigma[ny * gridCols + nx]
                        cnt++
                    }
                }
                skyEnvelopeGrid[gy * gridCols + gx] = maxEnv
                smoothSigmaGrid[gy * gridCols + gx] = sumSig / cnt
            }
        }

        // 2. Matched-filter convolution (preserving sharp 1.5-3px stars in normal mode; 5x5 Gaussian in softFocusMode)
        val filtered = FloatArray(total)
        if (!softFocusMode) {
            // Crisp 3x3 PSF matched kernel (center weight 6/16 so 1-2px stars retain strong contrast!)
            for (y in 1 until height - 1) {
                if (y % 32 == 0) checkActive()
                val rp = (y - 1) * width
                val rc = y * width
                val rn = (y + 1) * width
                for (x in 1 until width - 1) {
                    filtered[rc + x] = (
                        rawLum[rc + x] * 6f +
                        (rawLum[rc + x - 1] + rawLum[rc + x + 1] + rawLum[rp + x] + rawLum[rn + x]) * 2f +
                        (rawLum[rp + x - 1] + rawLum[rp + x + 1] + rawLum[rn + x - 1] + rawLum[rn + x + 1]) * 0.5f
                    ) / 16f
                }
            }
        } else {
            // Separable 5-tap Gaussian [1, 4, 6, 4, 1]/16 for blurry / out-of-focus / low-clarity photos
            // Emit each vertical result as soon as the fifth horizontal row is ready.
            val rows = Array(5) { FloatArray(width) }
            for (y in 0 until height) {
                if (y % 32 == 0) checkActive()
                val ro = y * width
                val r4 = rows[y % 5]
                for (x in 2 until width - 2) {
                    r4[x] = (
                        rawLum[ro + x - 2] + 4f * rawLum[ro + x - 1] + 6f * rawLum[ro + x] +
                        4f * rawLum[ro + x + 1] + rawLum[ro + x + 2]
                    ) / 16f
                }
                if (y < 4) continue
                val r0 = rows[(y - 4) % 5]
                val r1 = rows[(y - 3) % 5]
                val r2 = rows[(y - 2) % 5]
                val r3 = rows[(y - 1) % 5]
                val out = (y - 2) * width
                for (x in 2 until width - 2) {
                    filtered[out + x] = (
                        r0[x] + 4f * r1[x] + 6f * r2[x] + 4f * r3[x] + r4[x]
                    ) / 16f
                }
            }
        }

        val candidates = scanPointSources(
            rawLum = rawLum,
            filtered = filtered,
            skyEnvelopeGrid = skyEnvelopeGrid,
            smoothSigmaGrid = smoothSigmaGrid,
            gridCols = gridCols,
            gridRows = gridRows,
            width = width,
            height = height,
            softFocusMode = softFocusMode,
            checkActive = checkActive
        )

        // 3. Non-maximum suppression (small radius so close clusters like Pleiades keep individual stars!)
        val sorted = candidates.sortedByDescending { it.snr * (0.7f + 0.3f * it.sharpness) }
        val minSep = if (softFocusMode) {
            max(5.5f, max(width, height) * 0.0075f)
        } else {
            max(4.2f, max(width, height) * 0.0052f) // ~5.3px on 1024px -> resolves Pleiades sisters!
        }
        val minSepSq = minSep * minSep
        val kept = ArrayList<DetectedStarBlob>(min(maxStars, sorted.size))

        for (cand in sorted) {
            var tooClose = false
            for (existing in kept) {
                val dx = cand.x - existing.x
                val dy = cand.y - existing.y
                if (dx * dx + dy * dy < minSepSq) {
                    tooClose = true
                    break
                }
            }
            if (!tooClose) {
                kept.add(cand)
                if (kept.size >= maxStars) break
            }
        }
        return kept
    }

    /**
     * Astrometry.net-style spatial `uniformize`: divides the image into a grid (e.g. 4x4) and interleaves
     * the cleanest bright stars from each cell while enforcing minimum seed separation so clusters don't monopolize quads.
     */
    fun selectUniformizedSeeds(
        blobs: List<DetectedStarBlob>,
        width: Int,
        height: Int,
        maxSeeds: Int = 22
    ): List<DetectedStarBlob> {
        if (blobs.size <= maxSeeds) return blobs

        val cols = 4
        val rows = 4
        val cells = Array(cols * rows) { ArrayList<DetectedStarBlob>() }

        // Enforce seed spacing >= 3.2% of max dimension so quad vertices are clean, well-separated stars
        val seedSep = max(14f, max(width, height) * 0.032f)
        val seedSepSq = seedSep * seedSep
        val preFiltered = ArrayList<DetectedStarBlob>(blobs.size)

        for (b in blobs) {
            var clash = false
            for (kept in preFiltered) {
                val dx = b.x - kept.x
                val dy = b.y - kept.y
                if (dx * dx + dy * dy < seedSepSq) {
                    clash = true
                    break
                }
            }
            if (!clash) preFiltered.add(b)
        }

        for (b in preFiltered) {
            val gx = ((b.normX * cols).toInt()).coerceIn(0, cols - 1)
            val gy = ((b.normY * rows).toInt()).coerceIn(0, rows - 1)
            cells[gy * cols + gx].add(b)
        }

        // Order cells by brightest star inside each cell
        val cellOrder = (0 until cols * rows).sortedByDescending { idx ->
            cells[idx].firstOrNull()?.snr ?: 0f
        }

        val result = ArrayList<DetectedStarBlob>(maxSeeds)
        // Always include the global top 6 brightest clean stars first, then round-robin across all 16 sky cells!
        for (i in 0 until min(6, preFiltered.size)) {
            result.add(preFiltered[i])
        }
        var depth = 0
        while (result.size < maxSeeds && depth < 10) {
            var addedAny = false
            for (cIdx in cellOrder) {
                val cell = cells[cIdx]
                if (depth < cell.size) {
                    val candidate = cell[depth]
                    if (!result.contains(candidate)) {
                        result.add(candidate)
                        if (result.size >= maxSeeds) break
                    }
                    addedAny = true
                }
            }
            if (!addedAny) break
            depth++
        }
        return result
    }

    private fun scanPointSources(
        rawLum: FloatArray,
        filtered: FloatArray,
        skyEnvelopeGrid: FloatArray,
        smoothSigmaGrid: FloatArray,
        gridCols: Int,
        gridRows: Int,
        width: Int,
        height: Int,
        softFocusMode: Boolean,
        checkActive: () -> Unit
    ): List<DetectedStarBlob> {
        val margin = 12
        val innerX = if (softFocusMode) ring8X else ring5X
        val innerY = if (softFocusMode) ring8Y else ring5Y
        val outerX = if (softFocusMode) ring11X else ring8X
        val outerY = if (softFocusMode) ring11Y else ring8Y
        val innerOffsets = IntArray(16) { innerY[it] * width + innerX[it] }
        val outerOffsets = IntArray(16) { outerY[it] * width + outerX[it] }

        val ringValsInner = FloatArray(16)
        val ringSorted = FloatArray(16)
        val ringAbsDiff = FloatArray(16)
        val ringValsOuter = FloatArray(16)
        val results = ArrayList<DetectedStarBlob>(256)
        // Collect the low-contrast fallback in scan order until it is no longer needed.
        val fallback = ArrayList<DetectedStarBlob>()
        val minPrimaryCount = 18
        val primarySnr = if (softFocusMode) 2.55f else 3.35f
        val fallbackSnr = if (softFocusMode) 2.0f else 2.35f
        val minAbsProm = if (softFocusMode) 2.6f else 4.0f

        for (y in margin until height - margin) {
            if (y % 16 == 0) checkActive()
            val gy = ((y * gridRows) / height).coerceIn(0, gridRows - 1)
            val rCurr = y * width
            for (x in margin until width - margin) {
                val pos = rCurr + x
                val centerVal = filtered[pos]
                // Reject slopes and plateaus cheaply, preserving the first-in-scan tie rule.
                if (centerVal < minAbsProm ||
                    filtered[pos - 1] >= centerVal || filtered[pos + 1] > centerVal ||
                    filtered[pos - width] >= centerVal || filtered[pos + width] > centerVal
                ) continue

                // Quick local maximum check in 5x5 neighborhood
                var isMax = true
                outerMax@ for (dy in -2..2) {
                    val row = (y + dy) * width
                    for (dx in -2..2) {
                        if (dx == 0 && dy == 0) continue
                        val nb = filtered[row + x + dx]
                        if (nb > centerVal || (nb == centerVal && (dy < 0 || (dy == 0 && dx < 0)))) {
                            isMax = false
                            break@outerMax
                        }
                    }
                }
                if (!isMax) continue

                // Sample 16-point inner annulus (r=5 or r=8)
                var ringMin = Float.MAX_VALUE
                var ringMax = -Float.MAX_VALUE
                for (k in 0 until 16) {
                    val v = filtered[pos + innerOffsets[k]]
                    ringValsInner[k] = v
                    ringSorted[k] = v
                    if (v < ringMin) ringMin = v
                    if (v > ringMax) ringMax = v
                }
                // The ring minimum bounds prominence from above, even before sorting.
                if (centerVal - ringMin < minAbsProm) continue
                ringSorted.sort()
                val ringMed = (ringSorted[7] + ringSorted[8]) * 0.5f
                val prominence = centerVal - ringMed
                val cell = gy * gridCols + (x * gridCols) / width
                val localSigma = smoothSigmaGrid[cell]
                val snrThreshold = if (results.size < minPrimaryCount) fallbackSnr else primarySnr
                if (prominence < max(minAbsProm, localSigma * snrThreshold)) continue
                // StarTools-inspired Cloud & Wisp Annulus MAD Contrast Gate:
                // Around cloud wisps, cloud rims, or foliage edges, the annulus MAD (`annSigma`) spikes sharply,
                // automatically suppressing false cloud knots while preserving real stars!
                for (k in 0 until 16) {
                    ringAbsDiff[k] = abs(ringValsInner[k] - ringMed)
                }
                ringAbsDiff.sort()
                val annMad = (ringAbsDiff[7] + ringAbsDiff[8]) * 0.5f * 1.4826f
                val effectiveSigma = max(localSigma, annMad * 0.85f)

                if (prominence < effectiveSigma * snrThreshold) continue
                val isPrimary = prominence >= effectiveSigma * primarySnr

                val rawPeak = rawLum[rCurr + x]
                val isSaturatedBright = rawPeak >= 246f && prominence > 70f

                // ==================== FILTER 1: Tree-Foliage / Silhouette Sky-Hole Rejection ====================
                // If dark silhouette pixels (leaves, branches, buildings) sit on the ring (`ringMin < 0.54 * skyEnv`)
                // AND the peak doesn't rise clearly above the adjacent open-sky brightness `skyEnv`,
                // it is 100% a sky gap peeking through dark foliage, NOT a star!
                val skyEnv = skyEnvelopeGrid[cell]
                if (skyEnv > 18f && ringMin < skyEnv * 0.54f && rawPeak < skyEnv + max(11f, localSigma * 4.0f)) {
                    continue
                }
                // Also if ring background has an extreme cliff (`ringMed - ringMin` huge while `ringMax >= centerVal - 0.25*prom`),
                // it sits on a silhouette boundary / cloud edge!
                if (!isSaturatedBright && (ringMed - ringMin) > max(18f, prominence * 0.65f) && ringMax > centerVal - prominence * 0.30f) {
                    continue
                }

                // ==================== FILTER 2: Single-Pixel Hot Sensor Defect Rejection ====================
                if (!softFocusMode) {
                    val rawBg = ringMed
                    val rawCenterExc = rawPeak - rawBg
                    val max4NbExc = max(
                        max(rawLum[rCurr + x - 1], rawLum[rCurr + x + 1]),
                        max(rawLum[(y - 1) * width + x], rawLum[(y + 1) * width + x])
                    ) - rawBg
                    if (rawCenterExc > 15f && max4NbExc < rawCenterExc * 0.07f) {
                        continue
                    }
                }

                // ==================== FILTER 3: Bright Line / Streak / Satellite Trail Rejection ====================
                // Check outer ring (r=8 or r=11) & antipodal diameter pairs
                var outerSum = 0f
                var outerHighCount = 0
                val outerHighThresh = ringMed + prominence * 0.42f
                for (k in 0 until 16) {
                    val ov = filtered[pos + outerOffsets[k]]
                    ringValsOuter[k] = ov
                    outerSum += ov
                    if (ov > outerHighThresh) outerHighCount++
                }
                // Point source decays by r=8..11; extended blurry patch or cloud rim stays high in >=4 directions
                if (!isSaturatedBright && outerHighCount >= 4) continue
                if (isSaturatedBright && outerHighCount >= 8) continue

                // Antipodal ridge check: if BOTH opposite directions (k and k+8) stay bright on inner or outer ring -> LINE!
                var isBrightLine = false
                val antiInnerThresh = ringMed + prominence * (if (isSaturatedBright) 0.68f else 0.44f)
                val antiOuterThresh = ringMed + prominence * 0.34f
                for (k in 0 until 8) {
                    if (ringValsInner[k] > antiInnerThresh && ringValsInner[k + 8] > antiInnerThresh) {
                        isBrightLine = true
                        break
                    }
                    if (ringValsOuter[k] > antiOuterThresh && ringValsOuter[k + 8] > antiOuterThresh) {
                        isBrightLine = true
                        break
                    }
                }
                if (isBrightLine) continue

                // ==================== FILTER 4: Blurry Diffuse Blob & 2D Moment Eccentricity ====================
                val outerMeanExcess = (outerSum / 16f) - ringMed
                if (!isSaturatedBright && outerMeanExcess > prominence * 0.36f) {
                    continue // Flat diffuse glow / blurry blob!
                }

                val apRad = if (softFocusMode) 5 else 4
                val apRadSq = apRad * apRad
                var sumW = 0f
                var sumWX = 0f
                var sumWY = 0f
                val floorBg = ringMed + localSigma * 0.5f

                for (dy in -apRad..apRad) {
                    val row = (y + dy) * width
                    for (dx in -apRad..apRad) {
                        if (dx * dx + dy * dy > apRadSq) continue
                        val w = max(0f, filtered[row + x + dx] - floorBg)
                        if (w > 0f) {
                            sumW += w
                            sumWX += w * dx
                            sumWY += w * dy
                        }
                    }
                }
                if (sumW <= 0.5f) continue

                val offX = (sumWX / sumW).coerceIn(-2.0f, 2.0f)
                val offY = (sumWY / sumW).coerceIn(-2.0f, 2.0f)

                // Second central moments around sub-pixel centroid to measure elongation & FWHM blob size
                var mxx = 0f
                var myy = 0f
                var mxy = 0f
                for (dy in -apRad..apRad) {
                    val row = (y + dy) * width
                    for (dx in -apRad..apRad) {
                        if (dx * dx + dy * dy > apRadSq) continue
                        val w = max(0f, filtered[row + x + dx] - floorBg)
                        if (w > 0f) {
                            val ux = dx - offX
                            val uy = dy - offY
                            mxx += w * ux * ux
                            myy += w * uy * uy
                            mxy += w * ux * uy
                        }
                    }
                }
                mxx /= sumW
                myy /= sumW
                mxy /= sumW

                val trace = mxx + myy
                val rmsRadius = sqrt(max(0f, trace))
                val maxAllowedRms = when {
                    isSaturatedBright -> 3.8f
                    softFocusMode -> 3.6f
                    else -> 2.55f
                }
                if (rmsRadius > maxAllowedRms) continue // Rejects blurry blobs!

                val diffM = mxx - myy
                val disc = sqrt(diffM * diffM + 4f * mxy * mxy)
                val lambda1 = (trace + disc) * 0.5f
                val lambda2 = max(0.06f, (trace - disc) * 0.5f)
                val axisRatio = sqrt(lambda1 / lambda2)
                if (axisRatio > (if (softFocusMode) 2.55f else 2.25f)) {
                    continue // Rejects elongated streaks / motion-blur lines!
                }

                val cx = x + offX
                val cy = y + offY
                val snr = prominence / localSigma
                val sharpness = (prominence / max(1.0f, prominence * 0.2f + max(0f, outerMeanExcess) * 3.0f)).coerceIn(0.4f, 3.0f)

                val blob = DetectedStarBlob(
                    x = cx,
                    y = cy,
                    normX = (cx / width).coerceIn(0f, 1f),
                    normY = (cy / height).coerceIn(0f, 1f),
                    flux = sumW,
                    peakSignal = prominence,
                    snr = snr,
                    sharpness = sharpness
                )
                if (isPrimary) results.add(blob)
                if (results.size < minPrimaryCount) fallback.add(blob)
            }
        }
        return if (results.size < minPrimaryCount) fallback else results
    }
}
