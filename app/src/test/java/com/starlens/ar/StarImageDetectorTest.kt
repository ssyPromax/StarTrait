package com.starlens.ar

import com.starlens.ar.recognition.StarImageDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StarImageDetectorTest {
    @Test fun sparseFieldRetainsFallbackStarsOnlyBelowPrimaryCutoff() {
        val size = 168
        // Each 6x6 tile has median 21 and MAD 2. The sharp kernel cancels
        // the checkerboard, so the faint star's peak contrast is exactly 8.
        val pixels = IntArray(size * size) { i ->
            if ((i / size + i % size) % 2 == 0) 0x131313 else 0x151515
        }
        fun star(x: Int, y: Int, contrast: Int) {
            for (dy in -1..1) for (dx in -1..1) {
                pixels[(y + dy) * size + x + dx] += 0x010101 * contrast
            }
        }
        star(24, 24, 8)
        for (i in 1..17) star(24 + i % 6 * 24, 24 + i / 6 * 24, 80)
        val sparse = StarImageDetector.detectStars(pixels, size, size)
        assertEquals(18, sparse.size)
        assertEquals(24f, sparse.last().x, 0.01f)
        assertEquals(24f, sparse.last().y, 0.01f)
        star(24, 96, 80)
        val dense = StarImageDetector.detectStars(pixels, size, size)
        assertEquals(18, dense.size)
        assertTrue(dense.all { it.peakSignal > 40f })
    }

    @Test fun softFilterCentersStarsAcrossRollingRowBoundaries() {
        val width = 283
        val height = 293
        val pixels = IntArray(width * height)
        for (y in listOf(20, 71, 129)) {
            for (dy in -1..1) for (dx in -1..1) {
                pixels[(y + dy) * width + 55 + dx] = 0x808080
            }
        }
        val stars = StarImageDetector.detectStars(pixels, width, height, softFocusMode = true)
        assertEquals(3, stars.size)
        for ((i, y) in listOf(20, 71, 129).withIndex()) {
            assertEquals(55f, stars[i].x, 0.01f)
            assertEquals(y.toFloat(), stars[i].y, 0.01f)
        }
    }
}
