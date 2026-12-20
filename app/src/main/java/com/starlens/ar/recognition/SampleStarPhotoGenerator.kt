package com.starlens.ar.recognition

import android.graphics.Bitmap
import com.starlens.ar.astronomy.StarCatalog
import com.starlens.ar.astronomy.StarEntry
import com.starlens.ar.astronomy.Tycho2Catalog
import com.starlens.ar.astronomy.Vec3
import kotlin.math.*
import kotlin.random.Random

/**
 * Generates realistic, unannotated astrophotography night-sky Bitmaps for built-in demo testing.
 * Importantly: ONLY raw pixel light (stars + sky glow + noise) is rendered onto the Bitmap;
 * when selected by the user, the Bitmap goes through the EXACT SAME blind StarImageDetector + StarPlateSolver
 * pipeline as any real gallery photo!
 */
object SampleStarPhotoGenerator {

    data class SamplePreset(
        val id: String,
        val title: String,
        val subtitle: String,
        val centerRaHours: Double,
        val centerDecDeg: Double,
        val horizontalFovDeg: Double,
        val rollDeg: Double
    )

    val presets: List<SamplePreset> = listOf(
        SamplePreset(
            id = "orion_winter",
            title = "猎户座与天狼星冬夜星野",
            subtitle = "广角 56° · 含猎户腰带、参宿四、参宿七、天狼星、毕宿五",
            centerRaHours = 5.75,
            centerDecDeg = -2.0,
            horizontalFovDeg = 56.0,
            rollDeg = -8.0
        ),
        SamplePreset(
            id = "big_dipper_spring",
            title = "北斗七星与北极星春夜星空",
            subtitle = "中焦 44° · 含大熊座北斗七星与小熊座北极星",
            centerRaHours = 12.25,
            centerDecDeg = 60.5,
            horizontalFovDeg = 44.0,
            rollDeg = 14.0
        ),
        SamplePreset(
            id = "summer_triangle",
            title = "夏季大三角璀璨银河",
            subtitle = "广角 52° · 含织女星、牛郎星、天津四、海豚座",
            centerRaHours = 19.85,
            centerDecDeg = 28.5,
            horizontalFovDeg = 52.0,
            rollDeg = -12.0
        ),
        SamplePreset(
            id = "cassiopeia_autumn",
            title = "秋夜仙后座与英仙座星野",
            subtitle = "标准 46° · 含仙后座 W 星群、天船三、大陵五",
            centerRaHours = 2.05,
            centerDecDeg = 54.0,
            horizontalFovDeg = 46.0,
            rollDeg = 18.0
        ),
        SamplePreset(
            id = "lyra_tycho_deep",
            title = "天琴座长焦深空星野 (Tycho-2)",
            subtitle = "长焦 16° · 含织女星、渐台二、渐台三及数十颗 6~8 等 TYC 深空星",
            centerRaHours = 18.78,
            centerDecDeg = 36.2,
            horizontalFovDeg = 16.0,
            rollDeg = -15.0
        )
    )

    /**
     * Renders a raw pixel array (width x height ARGB) of a realistic starry sky patch.
     * Pure IntArray generator so both Android UI (Bitmap) and JVM unit tests can call it directly!
     */
    fun renderRawSkyPixels(
        preset: SamplePreset,
        width: Int = 900,
        height: Int = 1125,
        checkActive: () -> Unit = {}
    ): IntArray {
        val pixels = IntArray(width * height)
        val rng = Random(preset.id.hashCode())

        // 1. Night sky background gradient + subtle horizon atmospheric glow + sensor read noise
        for (y in 0 until height) {
            if (y % 32 == 0) checkActive()
            val v = y.toFloat() / height
            val baseR = 6f + 16f * v * v
            val baseG = 10f + 22f * v * v
            val baseB = 24f + 38f * v
            val rowOff = y * width
            for (x in 0 until width) {
                val u = (x.toFloat() / width) - 0.5f
                // Subtle diagonal Milky Way band glow
                val bandDist = (u * 0.85f + (v - 0.48f) * 0.55f)
                val milkyGlow = (14f * exp(-(bandDist * bandDist) / 0.045f))
                val noise = (rng.nextFloat() - 0.5f) * 4.5f

                val r = (baseR + milkyGlow * 0.7f + noise).toInt().coerceIn(0, 255)
                val g = (baseG + milkyGlow * 0.85f + noise).toInt().coerceIn(0, 255)
                val b = (baseB + milkyGlow * 1.15f + noise).toInt().coerceIn(0, 255)
                pixels[rowOff + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        // 2. Build true sky camera basis at (centerRaHours, centerDecDeg, rollDeg):
        // Forward = outward to celestial center; North tangent; East tangent (+X_cam = East = left of image)
        val forward = Vec3.fromRaDec(preset.centerRaHours, preset.centerDecDeg)
        val celestialPole = Vec3(0.0, 0.0, 1.0)
        // camRightWest = forward x pole; so East = pole x forward!
        val rawEast = celestialPole.cross(forward).let {
            if (it.norm() < 1e-6) Vec3(1.0, 0.0, 0.0) else it.normalized()
        }
        val rawNorth = forward.cross(rawEast).normalized()

        val rollRad = Math.toRadians(preset.rollDeg)
        val cosR = cos(rollRad)
        val sinR = sin(rollRad)
        val camEast = (rawEast * cosR + rawNorth * sinR).normalized()
        val camNorth = (rawNorth * cosR - rawEast * sinR).normalized()

        val focalPx = (width * 0.5) / tan(Math.toRadians(preset.horizontalFovDeg * 0.5))
        val cx = width * 0.5
        val cy = height * 0.5

        // 3. Sprinkle ~70 faint background field stars (mag 5.3..6.5) for realistic astrophotography texture
        repeat(75) {
            val fx = rng.nextFloat() * (width - 20) + 10f
            val fy = rng.nextFloat() * (height - 20) + 10f
            val peak = 26f + rng.nextFloat() * 34f
            drawGaussianStar(pixels, width, height, fx, fy, sigma = 1.05f, peak = peak, rTint = 0.92f, gTint = 0.95f, bTint = 1.0f)
        }

        // 4. Project real Tycho-2 stars inside camera cone (down to Vmag 7.2 for narrow FOV, 5.8 for wide FOV)
        val sampleMagDepth = if (preset.horizontalFovDeg < 22.0) 7.6f else 5.8f
        checkActive()
        val coneStars = Tycho2Catalog.queryCone(
            centerJ2000 = forward,
            radiusDeg = preset.horizontalFovDeg * 0.80,
            maxMag = sampleMagDepth,
            maxResults = 1500
        )
        for (star in coneStars) {
            val cz = star.j2000Vec.dot(forward)
            if (cz <= 0.15) continue
            val xEast = (star.j2000Vec.dot(camEast) / cz) * focalPx
            val yNorth = (star.j2000Vec.dot(camNorth) / cz) * focalPx
            val px = (cx - xEast).toFloat()
            val py = (cy - yNorth).toFloat()
            if (px < 10f || px >= width - 10f || py < 10f || py >= height - 10f) continue

            val (rTint, gTint, bTint) = starRgbTint(star)
            val magClamped = star.magnitude.coerceIn(-1.5f, 7.8f)
            val fluxFactor = 10.0.pow((-0.26 * (magClamped - 2.4)).toDouble()).toFloat()
            val sigma = (1.10f + 0.45f * max(0f, 3.4f - magClamped)).coerceIn(0.95f, 3.2f)
            val peak = (145f * fluxFactor).coerceIn(18f, 380f)

            drawGaussianStar(pixels, width, height, px, py, sigma, peak, rTint, gTint, bTint)
        }

        return pixels
    }

    fun renderSampleBitmap(
        preset: SamplePreset,
        width: Int = 900,
        height: Int = 1125,
        checkActive: () -> Unit = {}
    ): Bitmap {
        val pixels = renderRawSkyPixels(preset, width, height, checkActive)
        checkActive()
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun starRgbTint(star: StarEntry): Triple<Float, Float, Float> {
        val bv = star.bvColorIndex
        return when {
            bv < -0.1f -> Triple(0.80f, 0.90f, 1.00f)
            bv < 0.2f -> Triple(0.95f, 0.98f, 1.00f)
            bv < 0.7f -> Triple(1.00f, 0.97f, 0.86f)
            bv < 1.3f -> Triple(1.00f, 0.86f, 0.65f)
            else -> Triple(1.00f, 0.72f, 0.52f)
        }
    }

    private fun drawGaussianStar(
        pixels: IntArray,
        width: Int,
        height: Int,
        cx: Float,
        cy: Float,
        sigma: Float,
        peak: Float,
        rTint: Float,
        gTint: Float,
        bTint: Float
    ) {
        val rad = ceil(sigma * 4.0f).toInt().coerceAtMost(14)
        val x0 = max(0, floor(cx).toInt() - rad)
        val x1 = min(width - 1, ceil(cx).toInt() + rad)
        val y0 = max(0, floor(cy).toInt() - rad)
        val y1 = min(height - 1, ceil(cy).toInt() + rad)
        val twoSigmaSq = 2f * sigma * sigma

        for (y in y0..y1) {
            val dy = y - cy
            val rowOff = y * width
            for (x in x0..x1) {
                val dx = x - cx
                val d2 = dx * dx + dy * dy
                val g = exp(-d2 / twoSigmaSq)
                val intensity = peak * g
                if (intensity < 0.8f) continue

                val c = pixels[rowOff + x]
                val r = (((c shr 16) and 0xFF) + intensity * rTint).toInt().coerceIn(0, 255)
                val gr = (((c shr 8) and 0xFF) + intensity * gTint).toInt().coerceIn(0, 255)
                val b = ((c and 0xFF) + intensity * bTint).toInt().coerceIn(0, 255)
                pixels[rowOff + x] = (0xFF shl 24) or (r shl 16) or (gr shl 8) or b
            }
        }
    }
}
