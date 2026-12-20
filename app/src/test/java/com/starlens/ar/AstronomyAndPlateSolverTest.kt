package com.starlens.ar

import com.starlens.ar.astronomy.AstronomyEngine
import com.starlens.ar.astronomy.StarCatalog
import com.starlens.ar.astronomy.Tycho2Catalog
import com.starlens.ar.astronomy.Vec3
import com.starlens.ar.recognition.FovRangeOption
import com.starlens.ar.recognition.IdentifiedPhotoStar
import com.starlens.ar.recognition.PhotoLineAnchors
import com.starlens.ar.recognition.SampleStarPhotoGenerator
import com.starlens.ar.recognition.StarPlateSolver
import com.starlens.ar.update.GitHubAutoUpdater
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.exp

class AstronomyAndPlateSolverTest {

    @Test
    fun customFovExponentialSlider_supportsZeroFloorAndDecimalsBelowThree() {
        assertEquals(0.0, FovRangeOption.sliderPositionToFov(0f), 1e-6)
        assertEquals(115.0, FovRangeOption.sliderPositionToFov(1f), 1e-6)
        assertEquals("0°", FovRangeOption.formatFovDeg(0.0))
        assertEquals("0.5°", FovRangeOption.formatFovDeg(0.5))
        assertEquals("2.9°", FovRangeOption.formatFovDeg(2.9))
        assertEquals("3°", FovRangeOption.formatFovDeg(3.0))
        assertEquals("62°", FovRangeOption.formatFovDeg(62.0))

        // Exponential axis: midpoint (0.5) must be much smaller than linear midpoint (57.5)
        val midFov = FovRangeOption.sliderPositionToFov(0.5f)
        assertTrue("Exponential midpoint should be < 20 deg, got $midFov", midFov in 8.0..20.0)

        // Small FOV below 3° must allow decimals and non-zero resolution on slider
        val lowPos = FovRangeOption.fovToSliderPosition(1.5)
        assertEquals(1.5, FovRangeOption.sliderPositionToFov(lowPos), 0.11)
        assertTrue("1.5° should occupy noticeable slider travel (>10%), got $lowPos", lowPos > 0.10f)

        // Custom option at 0° and 1.2° should keep minFovDeg >= 0 without forcing 4° floor
        val zeroOpt = FovRangeOption.custom(0.0)
        assertEquals(0.0, zeroOpt.minFovDeg, 1e-6)
        assertTrue(zeroOpt.maxFovDeg > zeroOpt.minFovDeg)

        val smallOpt = FovRangeOption.custom(1.2)
        assertTrue("Custom 1.2° minFovDeg should be < 1.2°, got ${smallOpt.minFovDeg}", smallOpt.minFovDeg in 0.8..1.1)
        assertEquals("自定义 1.2°", smallOpt.label)
    }

    @Test
    fun githubAutoUpdater_webFallbackParsersExtractTagApkAndNotes() {
        assertEquals(
            "v1.3.0",
            GitHubAutoUpdater.parseTagFromLocationUrl("https://github.com/ssyPromax/StarTrait/releases/tag/v1.3.0")
        )
        assertEquals(
            "/ssyPromax/StarTrait/releases/download/v1.3.0/StarTrait-v1.3.0.apk",
            GitHubAutoUpdater.parseApkAssetPathFromHtml(
                "<a href=\"/ssyPromax/StarTrait/releases/download/v1.3.0/StarTrait-v1.3.0.apk\" rel=\"nofollow\">APK</a>"
            )
        )
        val sampleAtom = """
            <feed>
              <entry>
                <id>tag:github.com,2008:Repository/1480492848/v1.3.0</id>
                <link rel="alternate" type="text/html" href="https://github.com/ssyPromax/StarTrait/releases/tag/v1.3.0"/>
                <title>StarTrait v1.3.0</title>
                <content type="html">&lt;ul&gt;&lt;li&gt;修复 403 更新问题&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val parsed = GitHubAutoUpdater.parseAtomEntryForTag(sampleAtom, "v1.3.0")
        assertNotNull(parsed)
        assertEquals("StarTrait v1.3.0", parsed?.first)
        assertTrue(parsed?.second?.contains("修复 403 更新问题") == true)
    }

    @Test
    fun githubAutoUpdater_semanticVersionComparisonIsAccurate() {
        assertTrue(GitHubAutoUpdater.isRemoteNewer("1.1.1", "v1.2.0"))
        assertTrue(GitHubAutoUpdater.isRemoteNewer("1.2.0", "v1.10.0"))
        assertTrue(GitHubAutoUpdater.isRemoteNewer("1.2.0", "v1.2.1"))
        assertFalse(GitHubAutoUpdater.isRemoteNewer("1.2.0", "v1.2.0"))
        assertFalse(GitHubAutoUpdater.isRemoteNewer("1.2.0", "v1.1.9"))
    }

    @Test
    fun catalogIntegrity_tycho2BinaryIndexAndRoman87BoundariesLoaded() {
        assertEquals("Must have all 88 official IAU constellations", 88, StarCatalog.constellations.size)
        assertTrue(
            "Unified Hipparcos + Tycho-2 index must contain > 325,000 stars, got ${StarCatalog.totalTycho2Stars}",
            StarCatalog.totalTycho2Stars >= 325_000
        )
        assertTrue("Complete Hipparcos V<=6.0 layer must have >= 5,000 stars", StarCatalog.allStars.size >= 5000)

        // Verify previously-missing Tycho-2 bright stars (Alnilam, Alnitak, Bellatrix, Elnath, Mirfak, Shaula, Adhara) are 100% present!
        for (mustHaveHip in listOf(26311, 26727, 25336, 25428, 15863, 85927, 33579)) {
            assertNotNull("Bright star HIP $mustHaveHip MUST exist in catalog!", StarCatalog.starByHip[mustHaveHip])
        }

        // Exact Roman 1987 IAU boundary checks
        assertEquals("LYR", Tycho2Catalog.constellationCodeAt(Vec3.fromRaDec(18.6156, 38.7837))) // Vega
        assertEquals("TAU", Tycho2Catalog.constellationCodeAt(Vec3.fromRaDec(3.7914, 24.1051)))  // Alcyone
        assertEquals("TRI", Tycho2Catalog.constellationCodeAt(Vec3.fromRaDec(2.1590, 34.9873)))  // Beta Tri
        assertEquals("CMA", Tycho2Catalog.constellationCodeAt(Vec3.fromRaDec(6.7525, -16.7161))) // Sirius

        // Fast cone query check on Pleiades down to Vmag 10.0
        val pleiadesCone = Tycho2Catalog.queryCone(Vec3.fromRaDec(3.79, 24.1), radiusDeg = 2.5, maxMag = 10.0f)
        assertTrue("Pleiades 2.5° cone down to mag 10 must contain >= 40 Tycho-2 stars, got ${pleiadesCone.size}", pleiadesCone.size >= 40)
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
    fun blindPlateSolver_recognizesAllBuiltInNightSkyAndTelephotoTychoSamples() {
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
                "Preset ${preset.id} should identify >= 15 Tycho-2 stars, got ${result.identifiedStars.size}",
                result.identifiedStars.size >= 15
            )
        }
    }

    @Test
    fun constellationVertex_keepsProjectionWhenItsCatalogStarIsMissing() {
        val target = StarCatalog.starByHip.getValue(49669)
        val neighbor = target.copy(id = "neighbor", decDeg = target.decDeg + 0.002)
        val observed = IdentifiedPhotoStar(
            neighbor, StarCatalog.constellationById.getValue("LEO"), 0.31f, 0.76f, null, 0.2f
        )
        val anchors = PhotoLineAnchors(listOf(neighbor, target), listOf(observed))
        val projected = 0.3f to 0.75f
        assertEquals(projected, anchors.resolve(target.j2000Vec, projected))
        assertEquals(projected, anchors.resolve(Vec3.fromRaDec(target.raHours, target.decDeg + 0.02), projected))
        assertEquals(observed.normX to observed.normY, anchors.resolve(neighbor.j2000Vec, projected))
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
        val center = antares!!.normX to antares.normY
        val scorpio = scoResult.constellationOverlays.single { it.constellation.id == "SCO" }
        // In constellations_88.tsv, Antares joins the tail and three branches of the head.
        assertEquals(4, scorpio.segments.count { it.first == center || it.second == center })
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
    fun realUserSmartphonePhoto_solvesWithDeepTycho2Matches() {
        val photoPath = System.getenv("STARTRAIT_BENCHMARK_PHOTO").orEmpty()
        val realFile = File(photoPath)
        assumeTrue("Set STARTRAIT_BENCHMARK_PHOTO to a readable reference photo", realFile.isFile && realFile.canRead())

        val (w, h, pixels) = readDesktopImageArgb(realFile)
        val res = StarPlateSolver.solvePixels(pixels, w, h, exifHorizontalFovDeg = null)
        println("=== TYCHO-2 REAL USER PHOTO RESULT ===")
        println("Solved=${res.isSolved} medianError=${res.medianPixelErrorPx}px FOV=${"%.2f".format(res.horizontalFovDeg)}° depth=V<=${res.catalogDepthMag}")
        println("Status: ${res.statusMessage}")

        assertTrue("Real user photo MUST solve!", res.isSolved)
        assertTrue("Tycho-2 must identify >= 115 clean stars on user photo, got ${res.identifiedStars.size}", res.identifiedStars.size >= 115)
        val matchedConsts = res.constellationsSummary.map { it.first.id }.toSet()
        assertTrue("Must NOT falsely claim Orion (ORI) in tree foliage!", "ORI" !in matchedConsts)

        // Degraded blur + low-contrast + streaks + blobs check
        val hazy = IntArray(w * h)
        val lumOrig = FloatArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            lumOrig[i] = 0.25f * ((c shr 16) and 0xFF) + 0.50f * ((c shr 8) and 0xFF) + 0.25f * (c and 0xFF)
        }
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                var sum = 0f
                for (dy in -1..1) for (dx in -1..1) sum += lumOrig[(y + dy) * w + (x + dx)]
                val v = ((sum / 9f) * 0.45f + 85f).toInt().coerceIn(0, 255)
                hazy[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        for (t in 80 until 720) {
            for (thick in -1..1) {
                val x1 = t; val y1 = (120 + t * 0.55f + thick).toInt()
                if (x1 in 0 until w && y1 in 0 until h) hazy[y1 * w + x1] = 0xFFEEEEEE.toInt()
            }
        }
        for ((bx, by) in arrayOf(300 to 200, 680 to 500)) {
            for (dy in -20..20) for (dx in -20..20) {
                val px = bx + dx; val py = by + dy
                if (px !in 0 until w || py !in 0 until h) continue
                val add = (95f * exp(-(dx * dx + dy * dy) / (2f * 8.5f * 8.5f))).toInt()
                val nv = ((hazy[py * w + px] and 0xFF) + add).coerceIn(0, 255)
                hazy[py * w + px] = (0xFF shl 24) or (nv shl 16) or (nv shl 8) or nv
            }
        }
        val degRes = StarPlateSolver.solvePixels(hazy, w, h, exifHorizontalFovDeg = null, fovOption = FovRangeOption.PHONE_MAIN)
        assertTrue("Degraded photo with PHONE_MAIN FOV variable must solve cleanly!", degRes.isSolved)
        val degCustom = StarPlateSolver.solvePixels(hazy, w, h, exifHorizontalFovDeg = null, fovOption = FovRangeOption.custom(63.0))
        assertTrue("Degraded photo with custom 63° FOV must solve cleanly!", degCustom.isSolved)
    }
}
