package com.starlens.ar.astronomy

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.*

/**
 * Spatial reader for the Tycho-2 catalog down to Vmag 10.0.
 * + Stellarium/StarTools Chinese TYC Star Names (4,208 named stars)
 * + Exact Roman (1987) Official IAU 88-Constellation Boundary Precession Engine.
 */
object Tycho2Catalog {

    private data class NameMeta(
        val hip: Int,
        val nameZh: String,
        val nameEn: String,
        val desig: String
    )

    private data class RomanSlice(
        val raMinHours: Double,
        val raMaxHours: Double,
        val decLowDeg: Double,
        val constCode: String
    )

    private class DecodedRow(val row: Int, val star: StarEntry)

    private class SpatialBinaryIndex(
        val raBins: Int,
        val decBins: Int,
        val totalStars: Int,
        val constCodes: Array<String>,
        val cellOffsets: IntArray,
        val starBuffer: ByteBuffer
    ) {
        private val directions = AtomicReferenceArray<DoubleArray>(raBins * decBins)
        private val hotRows = AtomicReferenceArray<DecodedRow>(8192)

        // Only compute the bright prefix initially. A deeper query replaces it with
        // the complete cell. Published arrays are immutable for concurrent solvers.
        fun directionsFor(cell: Int, magLimit: Int): DoubleArray {
            val start = cellOffsets[cell]
            val end = cellOffsets[cell + 1]
            val cached = directions.get(cell)
            if (cached != null && (magLimit <= 620 || cached.size == (end - start) * 3)) {
                return cached
            }
            var stop = end
            if (magLimit <= 620) {
                stop = start
                while (stop < end && starBuffer.getShort(stop * 16 + 14) <= 620) stop++
            }
            val xyz = DoubleArray((stop - start) * 3)
            var i = 0
            for (row in start until stop) {
                val ra = Math.toRadians(starBuffer.getFloat(row * 16).toDouble())
                val dec = Math.toRadians(starBuffer.getFloat(row * 16 + 4).toDouble())
                val cd = cos(dec)
                xyz[i++] = cd * cos(ra)
                xyz[i++] = cd * sin(ra)
                xyz[i++] = sin(dec)
            }
            directions.compareAndSet(cell, cached, xyz)
            return xyz
        }

        // Bound the number of retained objects even during a full sky search.
        fun starAt(row: Int, magCenti: Int): StarEntry {
            val slot = row and (hotRows.length() - 1)
            val cached = hotRows.get(slot)
            if (cached != null && cached.row == row) return cached.star
            val star = decodeRow(this, row * 16, magCenti)
            hotRows.set(slot, DecodedRow(row, star))
            return star
        }
    }

    private val nameByPackedTyc: Map<Long, NameMeta> by lazy { loadNameTable() }
    private val romanSlices: List<RomanSlice> by lazy { loadRoman87Bounds() }
    private val index: SpatialBinaryIndex by lazy { loadBinaryIndex() }

    /** Exact IAU 1976 Precession Matrix from J2000.0 -> B1875.0 (T = -1.250026 Julian centuries). */
    private val precJ2000ToB1875: DoubleArray by lazy {
        val t = -1.250026
        val zeta = Math.toRadians((2306.2181 * t + 0.30188 * t * t + 0.017998 * t * t * t) / 3600.0)
        val z = Math.toRadians((2306.2181 * t + 1.09468 * t * t + 0.018203 * t * t * t) / 3600.0)
        val theta = Math.toRadians((2004.3109 * t - 0.42665 * t * t - 0.041833 * t * t * t) / 3600.0)
        val cz = cos(zeta); val sz = sin(zeta)
        val cZ = cos(z);    val sZ = sin(z)
        val ct = cos(theta); val st = sin(theta)
        doubleArrayOf(
            cz * ct * cZ - sz * sZ, -sz * ct * cZ - cz * sZ, -st * cZ,
            cz * ct * sZ + sz * cZ, -sz * ct * sZ + cz * cZ, -st * sZ,
            cz * st,                -sz * st,                 ct
        )
    }

    val totalStarCount: Int
        get() = index.totalStars

    /**
     * Exact Official IAU 88 Constellation lookup via Roman (1987) B1875 boundary table!
     */
    fun constellationCodeAt(j2000Vec: Vec3): String {
        val u = j2000Vec.normalized()
        val m = precJ2000ToB1875
        val x1 = m[0] * u.x + m[1] * u.y + m[2] * u.z
        val y1 = m[3] * u.x + m[4] * u.y + m[5] * u.z
        val z1 = m[6] * u.x + m[7] * u.y + m[8] * u.z

        val dec1875 = Math.toDegrees(asin(z1.coerceIn(-1.0, 1.0)))
        var ra1875Deg = Math.toDegrees(atan2(y1, x1))
        if (ra1875Deg < 0.0) ra1875Deg += 360.0
        val ra1875Hours = ra1875Deg / 15.0

        for (s in romanSlices) {
            if (dec1875 >= s.decLowDeg && ra1875Hours >= s.raMinHours && ra1875Hours < s.raMaxHours) {
                return s.constCode
            }
        }
        return romanSlices.lastOrNull()?.constCode ?: "ORI"
    }

    /**
     * Extracts all global stars across the whole sky brighter than or equal to [maxMag] (sorted brightest-first).
     */
    fun extractAllSkyBrightStars(maxMag: Float): List<StarEntry> {
        val idx = index
        val maxMagCenti = (maxMag * 100f).roundToInt()
        val out = ArrayList<StarEntry>(if (maxMag <= 5.0f) 1800 else 6500)
        val numCells = idx.raBins * idx.decBins

        for (cell in 0 until numCells) {
            val start = idx.cellOffsets[cell]
            val end = idx.cellOffsets[cell + 1]
            for (row in start until end) {
                val bytePos = row * 16
                val magCenti = idx.starBuffer.getShort(bytePos + 14).toInt()
                if (magCenti > maxMagCenti) break // Each cell is sorted ascending by magnitude!
                out.add(decodeRow(idx, bytePos, magCenti))
            }
        }
        out.sortBy { it.magnitude }
        return out
    }

    /**
     * Sub-millisecond spatial cone query returning all Tycho-2 (+ Supplemental Bright) stars
     * within [radiusDeg] of [centerJ2000] down to [maxMag] (up to Vmag 10.0), sorted brightest-first!
     */
    fun queryCone(
        centerJ2000: Vec3,
        radiusDeg: Double,
        maxMag: Float,
        maxResults: Int = 3000
    ): List<StarEntry> {
        val idx = index
        val center = centerJ2000.normalized()
        val clampedRad = radiusDeg.coerceIn(0.2, 95.0)
        val minCos = cos(Math.toRadians(clampedRad))
        val maxMagCenti = (maxMag.coerceAtMost(10.0f) * 100f).roundToInt()

        val (cRaHours, cDecDeg) = Vec3.toRaDec(center)
        val cRaDeg = cRaHours * 15.0

        val decMin = (cDecDeg - clampedRad - 5.0).coerceAtLeast(-90.0)
        val decMax = (cDecDeg + clampedRad + 5.0).coerceAtMost(90.0)
        val db0 = ((decMin + 90.0) / 5.0).toInt().coerceIn(0, idx.decBins - 1)
        val db1 = ((decMax + 90.0) / 5.0).toInt().coerceIn(0, idx.decBins - 1)

        // Near celestial poles, scan all RA bins; otherwise compute spherical RA span
        val maxAbsDec = max(abs(decMin), abs(decMax))
        val scanAllRa = maxAbsDec >= 84.0 || clampedRad >= 75.0
        val raHalfSpan = if (scanAllRa) 180.0 else {
            val cosPole = cos(Math.toRadians(maxAbsDec)).coerceAtLeast(0.08)
            min(180.0, (clampedRad / cosPole) + 6.0)
        }

        if (maxResults == 0) return emptyList()
        // Sort signed centimagnitude first and row second to match the original
        // stable, brightness-first traversal, without decoding rejected rows.
        var matches = LongArray(min(maxResults, 1024))
        var count = 0

        for (db in db0..db1) {
            for (rb in 0 until idx.raBins) {
                if (!scanAllRa) {
                    val cellCenterRa = (rb + 0.5) * 5.0
                    var dRa = abs(cellCenterRa - cRaDeg)
                    if (dRa > 180.0) dRa = 360.0 - dRa
                    if (dRa > raHalfSpan) continue
                }

                val cell = db * idx.raBins + rb
                val start = idx.cellOffsets[cell]
                val xyz = idx.directionsFor(cell, maxMagCenti)
                var i = 0
                var row = start
                while (i < xyz.size) {
                    val magCenti = idx.starBuffer.getShort(row * 16 + 14).toInt()
                    if (magCenti > maxMagCenti) break // Cell is sorted brightest-first!
                    val dot = center.x * xyz[i] + center.y * xyz[i + 1] + center.z * xyz[i + 2]
                    if (dot >= minCos) {
                        if (count == matches.size) matches = matches.copyOf(count * 2)
                        matches[count++] = (magCenti.toLong() shl 32) or row.toLong()
                    }
                    i += 3
                    row++
                }
            }
        }

        matches.sort(0, count)
        return List(min(count, maxResults)) { i ->
            val key = matches[i]
            idx.starAt(key.toInt(), (key shr 32).toInt())
        }
    }

    private fun packTycKey(t1: Int, t2: Int, t3: Int): Long {
        return ((t1.toLong() and 0xFFFFL) shl 20) or
            ((t2.toLong() and 0xFFFFL) shl 4) or
            (t3.toLong() and 0xFL)
    }

    private fun decodeRow(idx: SpatialBinaryIndex, bytePos: Int, magCenti: Int): StarEntry {
        val buf = idx.starBuffer
        val raDeg = buf.getFloat(bytePos).toDouble()
        val decDeg = buf.getFloat(bytePos + 4).toDouble()
        val t1 = buf.getShort(bytePos + 8).toInt() and 0xFFFF
        val t2 = buf.getShort(bytePos + 10).toInt() and 0xFFFF
        val packed16 = buf.getShort(bytePos + 12).toInt() and 0xFFFF

        val t3 = (packed16 ushr 12) and 0xF
        val cIdx = (packed16 ushr 5) and 0x7F
        val bv5 = packed16 and 0x1F

        val constId = idx.constCodes.getOrElse(cIdx) { "ORI" }
        val mag = magCenti / 100f
        val bv = (bv5 / 12.0f) - 0.4f

        val pkey = packTycKey(t1, t2, t3)
        val meta = nameByPackedTyc[pkey]

        val isSupplementalHip = (t1 == 0)
        val hipId = if (isSupplementalHip) ((t3 shl 16) or t2) else (meta?.hip ?: 0)
        val tycId = if (isSupplementalHip) "HIP $hipId" else "TYC $t1-$t2-$t3"
        val uniqueId = if (isSupplementalHip) "SUPP_HIP_$hipId" else "TYC_${t1}_${t2}_$t3"

        val nameZh = meta?.nameZh?.takeIf { it.isNotBlank() } ?: tycId
        val nameEn = meta?.nameEn?.takeIf { it.isNotBlank() } ?: ""
        val desig = meta?.desig?.takeIf { it.isNotBlank() } ?: tycId

        return StarEntry(
            id = uniqueId,
            tycId = tycId,
            hipId = hipId,
            nameZh = nameZh,
            nameEn = nameEn,
            bayer = desig,
            constellationId = constId,
            raHours = raDeg / 15.0,
            decDeg = decDeg,
            magnitude = mag,
            bvColorIndex = bv
        )
    }

    private fun loadBinaryIndex(): SpatialBinaryIndex {
        val rawBytes = Tycho2Catalog::class.java.classLoader
            ?.getResourceAsStream("celestial/tycho2_v10.bin")
            ?.use { it.readBytes() }
            ?: error("Missing celestial/tycho2_v10.bin resource")

        val bb = ByteBuffer.wrap(rawBytes).order(ByteOrder.BIG_ENDIAN)
        val m0 = bb.get().toInt().toChar()
        val m1 = bb.get().toInt().toChar()
        val m2 = bb.get().toInt().toChar()
        val m3 = bb.get().toInt().toChar()
        check("$m0$m1$m2$m3" == "TYC2") { "Invalid tycho2_v10.bin magic header" }

        val version = bb.int
        check(version == 1) { "Unsupported tycho2_v10.bin version $version" }
        val raBins = bb.int
        val decBins = bb.int
        val totalStars = bb.int

        val constCodes = Array(88) {
            val cBytes = ByteArray(3)
            bb.get(cBytes)
            String(cBytes, StandardCharsets.US_ASCII).trim()
        }

        val numCells = raBins * decBins
        val offsets = IntArray(numCells + 1)
        for (i in 0..numCells) {
            offsets[i] = bb.int
        }

        val starSlice = bb.slice().order(ByteOrder.BIG_ENDIAN)
        return SpatialBinaryIndex(
            raBins = raBins,
            decBins = decBins,
            totalStars = totalStars,
            constCodes = constCodes,
            cellOffsets = offsets,
            starBuffer = starSlice
        )
    }

    private fun loadNameTable(): Map<Long, NameMeta> {
        val stream = Tycho2Catalog::class.java.classLoader
            ?.getResourceAsStream("celestial/tycho2_names.tsv")
            ?: return emptyMap()

        val map = HashMap<Long, NameMeta>(5600)
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val p = line.split('\t')
                if (p.size < 5) continue
                val pkey = p[0].toLongOrNull() ?: continue
                val hip = p[1].toIntOrNull() ?: 0
                map[pkey] = NameMeta(hip = hip, nameZh = p[2], nameEn = p[3], desig = p[4])
            }
        }
        return map
    }

    private fun loadRoman87Bounds(): List<RomanSlice> {
        val stream = Tycho2Catalog::class.java.classLoader
            ?.getResourceAsStream("celestial/roman87_bounds.tsv")
            ?: return emptyList()

        val list = ArrayList<RomanSlice>(365)
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val p = line.split('\t')
                if (p.size < 4) continue
                list.add(
                    RomanSlice(
                        raMinHours = p[0].toDouble(),
                        raMaxHours = p[1].toDouble(),
                        decLowDeg = p[2].toDouble(),
                        constCode = p[3].trim()
                    )
                )
            }
        }
        return list
    }
}
