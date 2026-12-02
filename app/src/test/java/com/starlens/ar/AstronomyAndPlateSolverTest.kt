package com.starlens.ar

import com.starlens.ar.astronomy.AstronomyEngine
import com.starlens.ar.astronomy.StarCatalog
import com.starlens.ar.astronomy.Vec3
import com.starlens.ar.recognition.SampleStarPhotoGenerator
import com.starlens.ar.recognition.StarPlateSolver
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.exp

class AstronomyAndPlateSolverTest {

    @Test
    fun catalogIntegrity_88ConstellationsAnd5000HipparcosStarsLoaded() {
        assertEquals("Must have all 88 official IAU constellations", 88, StarCatalog.constellations.size)
        assertTrue("Must have > 5,000 Hipparcos stars down to Vmag 6.0", StarCatalog.allStars.size >= 5000)
        assertNotNull("Triangulum (三角座) must exist", StarCatalog.constellationById["TRI"])
        assertEquals("三角座", StarCatalog.constellationById["TRI"]?.nameZh)
    }

    @Test
    fun astronomyEngine_polarisAlwaysNearNorthAtLatitudeAltitude() {
        val polaris = StarCatalog.starByHip.getValue(11767)
        val lat = 39.9042
        val lon = 116.4074
        val baseTime = 1764600000000L
        for (k in 0..3) {
            val t = baseTime + k * 6 * 3600_000L
            val lst = AstronomyEngine.localSiderealTimeDeg(t, lon)
            val enu = AstronomyEngine.raDecToEnu(polaris.raHours, polaris.decDeg, lst, lat)
            val (az, alt) = AstronomyEngine.enuToAzAlt(enu)
            val northDiff = if (az > 180.0) 360.0 - az else az
            assertTrue("Polaris azimuth ($az) must be within 1.2° of True North", northDiff < 1.2)
            assertEquals("Polaris altitude must match observer latitude (~39.9°)", lat, alt, 1.0)
        }
    }

    @Test
    fun rearCameraSensorMatrix_uprightPhoneFacingNorthPointsAtNorthHorizon() {
        val r = floatArrayOf(
            1f, 0f,  0f,
            0f, 0f, -1f,
            0f, 1f,  0f
        )
        val attitude = AstronomyEngine.attitudeFromSensorMatrix(r)
        assertEquals(0.0, attitude.azimuthDeg % 360.0, 0.01)
        assertEquals(0.0, attitude.altitudeDeg, 0.01)
    }

    @Test
    fun blindPlateSolver_recognizesAllBuiltInNightSkySamples() {
        for (preset in SampleStarPhotoGenerator.presets) {
            val width = 800
            val height = 1000
            val pixels = SampleStarPhotoGenerator.renderRawSkyPixels(preset, width, height)
            val result = StarPlateSolver.solvePixels(pixels, width, height, exifHorizontalFovDeg = null)

            assertTrue("Preset ${preset.id} failed blind solve: ${result.statusMessage}", result.isSolved)
            val truthCenter = Vec3.fromRaDec(preset.centerRaHours, preset.centerDecDeg)
            val solvedCenter = Vec3.fromRaDec(result.centerRaHours, result.centerDecDeg)
            val centerErrDeg = truthCenter.angularSeparationDeg(solvedCenter)

            assertTrue("Preset ${preset.id} center error too large: $centerErrDeg deg", centerErrDeg < 2.0)
            assertTrue(
                "Preset ${preset.id} FOV error too large: solved=${result.horizontalFovDeg}, expected=${preset.horizontalFovDeg}",
                abs(result.horizontalFovDeg - preset.horizontalFovDeg) < 3.5
            )
            assertTrue(
                "Preset ${preset.id} should identify >= 15 Hipparcos stars in dense field, got ${result.identifiedStars.size}",
                result.identifiedStars.size >= 15
            )
        }
    }

    @Test
    fun blindPlateSolver_identifiesSpecificStarsUnderArbitraryRotation() {
        val leoPreset = SampleStarPhotoGenerator.SamplePreset(
            id = "leo_rotated_test", title = "Leo", subtitle = "",
            centerRaHours = 10.75, centerDecDeg = 17.5, horizontalFovDeg = 36.0, rollDeg = -28.0
        )
        val pixels = SampleStarPhotoGenerator.renderRawSkyPixels(leoPreset, 840, 840)
        val result = StarPlateSolver.solvePixels(pixels, 840, 840, exifHorizontalFovDeg = null)

        assertTrue("Leo arbitrary roll photo must solve", result.isSolved)
        val regulus = result.identifiedStars.find { it.star.hipId == 49669 }
        assertNotNull("Must identify Regulus (轩辕十四)", regulus)
        assertEquals("狮子座", regulus?.constellation?.nameZh)

        val scoPreset = SampleStarPhotoGenerator.SamplePreset(
            id = "scorpius_wide_test", title = "Scorpius", subtitle = "",
            centerRaHours = 17.3, centerDecDeg = -29.0, horizontalFovDeg = 66.0, rollDeg = 23.0
        )
        val scoPixels = SampleStarPhotoGenerator.renderRawSkyPixels(scoPreset, 900, 720)
        val scoResult = StarPlateSolver.solvePixels(scoPixels, 900, 720, exifHorizontalFovDeg = null)

        assertTrue("Scorpius wide photo must solve", scoResult.isSolved)
        val antares = scoResult.identifiedStars.find { it.star.hipId == 80763 }
        assertNotNull("Must identify Antares (心宿二)", antares)
        assertEquals("天蝎座", antares?.constellation?.nameZh)
    }

    private fun readDesktopImageArgb(file: File): Triple<Int, Int, IntArray> {
        val imageIo = Class.forName("javax.imageio.ImageIO")
        val bufImg = imageIo.getMethod("read", File::class.java).invoke(null, file)
        val biClass = Class.forName("java.awt.image.BufferedImage")
        val w = biClass.getMethod("getWidth").invoke(bufImg) as Int
        val h = biClass.getMethod("getHeight").invoke(bufImg) as Int
        val getRgb = biClass.getMethod(
            "getRGB",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            IntArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        )
        val pixels = getRgb.invoke(bufImg, 0, 0, w, h, null, 0, w) as IntArray
        return Triple(w, h, pixels)
    }

    @Test
    fun realUserSmartphonePhoto_solvesAccuratelyAndRejectsTreeFoliageBlobsAndStreaks() {
        val photoPath = System.getenv("STARTRAIT_BENCHMARK_PHOTO") ?: return
        val realFile = File(photoPath)
        if (!realFile.exists()) return

        val (w, h, pixels) = readDesktopImageArgb(realFile)

        val res = StarPlateSolver.solvePixels(pixels, w, h, exifHorizontalFovDeg = null)
        println("=== REAL USER PHOTO SOLVE RESULT ===")
        println("Solved=${res.isSolved} conf=${res.confidencePercent}% FOV=${"%.2f".format(res.horizontalFovDeg)}° RA=${"%.2f".format(res.centerRaHours)}h Dec=${"%.2f".format(res.centerDecDeg)}°")
        println("Status: ${res.statusMessage}")
        println("Top 20 matched stars:")
        res.identifiedStars.take(20).forEach { s ->
            println("  - ${s.star.nameZh} (${s.star.bayer}) [${s.constellation.nameZh}] mag=${s.star.magnitude} pos=(${"%.3f".format(s.normX)}, ${"%.3f".format(s.normY)}) err=${"%.2f".format(s.pixelErrorPx)}px")
        }

        assertTrue("Real user photo MUST solve!", res.isSolved)
        assertTrue(
            "Real user photo should identify >= 35 real stars across the dense field, got ${res.identifiedStars.size}",
            res.identifiedStars.size >= 35
        )

        val matchedHips = res.identifiedStars.map { it.star.hipId }.toSet()
        val matchedConsts = res.constellationsSummary.map { it.first.id }.toSet()

        // Verify key astronomical landmarks actually present in the user's photo!
        assertTrue("Must identify Capella 五车二 (HIP 24608) in Auriga", 24608 in matchedHips)
        assertTrue("Must identify Mirfak 天船三 (HIP 15863) in Perseus", 15863 in matchedHips)
        assertTrue("Must identify Algol 大陵五 (HIP 14576) in Perseus", 14576 in matchedHips)
        assertTrue("Must identify Alcyone 昴宿六/昴星团 (HIP 17702) in Taurus", 17702 in matchedHips)
        assertTrue("Must identify Hamal 娄宿三 (HIP 9884) in Aries", 9884 in matchedHips)
        assertTrue("Must identify Triangulum 三角座", "TRI" in matchedConsts)
        assertTrue("Must NOT falsely claim Orion (ORI) in tree foliage!", "ORI" !in matchedConsts)

        // ==================== SEVERE DEGRADATION STRESS TEST ====================
        // Take the user's photo and simultaneously inflict:
        // 1) 55% contrast reduction + heavy urban haze floor (+85 grey fog)
        // 2) Out-of-focus 3x3 box blur
        // 3) 3 bright airplane/satellite trail streaks across the sky
        // 4) 4 large blurry diffuse glow blobs (r ~ 14px)
        val hazy = IntArray(w * h)
        val lumOrig = FloatArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            lumOrig[i] = 0.25f * ((c shr 16) and 0xFF) + 0.50f * ((c shr 8) and 0xFF) + 0.25f * (c and 0xFF)
        }
        // Blur + compress contrast into narrow hazy band
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                var sum = 0f
                for (dy in -1..1) for (dx in -1..1) sum += lumOrig[(y + dy) * w + (x + dx)]
                val blurred = sum / 9f
                val v = (blurred * 0.45f + 85f).toInt().coerceIn(0, 255)
                hazy[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        // Inject 3 bright satellite/airplane lines!
        for (t in 80 until 720) {
            for (thick in -1..1) {
                val x1 = t; val y1 = (120 + t * 0.55f + thick).toInt()
                if (x1 in 0 until w && y1 in 0 until h) hazy[y1 * w + x1] = 0xFFEEEEEE.toInt()
                val x2 = t + 120; val y2 = (620 - t * 0.42f + thick).toInt()
                if (x2 in 0 until w && y2 in 0 until h) hazy[y2 * w + x2] = 0xFFE5E5E5.toInt()
            }
        }
        // Inject 4 large blurry diffuse blobs (sigma = 8px)
        val blobCenters = arrayOf(300 to 200, 680 to 500, 420 to 660, 760 to 180)
        for ((bx, by) in blobCenters) {
            for (dy in -20..20) {
                for (dx in -20..20) {
                    val px = bx + dx; val py = by + dy
                    if (px !in 0 until w || py !in 0 until h) continue
                    val add = (95f * exp(-(dx * dx + dy * dy) / (2f * 8.5f * 8.5f))).toInt()
                    val cur = hazy[py * w + px] and 0xFF
                    val nv = (cur + add).coerceIn(0, 255)
                    hazy[py * w + px] = (0xFF shl 24) or (nv shl 16) or (nv shl 8) or nv
                }
            }
        }

        val degradedRes = StarPlateSolver.solvePixels(hazy, w, h, exifHorizontalFovDeg = null)
        println("=== DEGRADED (BLUR + LOW CONTRAST + STREAKS + BLOBS) RESULT ===")
        println("Solved=${degradedRes.isSolved} conf=${degradedRes.confidencePercent}% matched=${degradedRes.identifiedStars.size} status=${degradedRes.statusMessage}")

        assertTrue("Degraded blurry/low-contrast/streak-polluted photo MUST still solve!", degradedRes.isSolved)
        val realCenter = Vec3.fromRaDec(res.centerRaHours, res.centerDecDeg)
        val degCenter = Vec3.fromRaDec(degradedRes.centerRaHours, degradedRes.centerDecDeg)
        assertTrue(
            "Degraded photo sky center must match clean solve within 1.5°!",
            realCenter.angularSeparationDeg(degCenter) < 1.5
        )
    }
}
