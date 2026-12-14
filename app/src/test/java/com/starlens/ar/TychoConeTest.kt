package com.starlens.ar

import com.starlens.ar.astronomy.Tycho2Catalog
import com.starlens.ar.astronomy.Vec3
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos

class TychoConeTest {
    @Test
    fun queryMatchesStableFullScanAtWrapPolesAndDenseFields() {
        val stars = Tycho2Catalog.extractAllSkyBrightStars(8.5f)
        val centers = listOf(
            Vec3.fromRaDec(23.99, 0.0),
            Vec3.fromRaDec(0.0, 89.7),
            Vec3.fromRaDec(3.79, 24.1),
            Vec3.fromRaDec(18.78, 36.2)
        )
        for (center in centers) {
            for (limit in listOf(6.2f, 8.5f, 6.2f)) {
                val expected = stars.asSequence()
                    .filter { it.magnitude <= limit && it.j2000Vec.dot(center) >= cos(Math.toRadians(12.0)) }
                    .take(48).toList()
                val actual = Tycho2Catalog.queryCone(center, 12.0, limit, 48)
                assertEquals(expected, actual)
            }
        }
    }
}
