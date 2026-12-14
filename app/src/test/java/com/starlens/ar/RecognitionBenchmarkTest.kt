package com.starlens.ar

import com.starlens.ar.astronomy.Vec3
import com.starlens.ar.recognition.SampleStarPhotoGenerator
import com.starlens.ar.recognition.StarPlateSolver
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RecognitionBenchmarkTest {
    @Test fun benchmarkKnownFields() {
        val samples = SampleStarPhotoGenerator.presets
        val w = 800
        val h = 1000
        val photos = samples.map { SampleStarPhotoGenerator.renderRawSkyPixels(it, w, h) }
        val runs = if (System.getenv("STARTRAIT_BENCHMARK") == "1") 4 else 1
        repeat(runs) { run ->
            for ((i, target) in samples.withIndex()) {
                val t0 = System.nanoTime()
                val result = StarPlateSolver.solvePixels(photos[i], w, h)
                val ms = (System.nanoTime() - t0) / 1e6
                val truth = Vec3.fromRaDec(target.centerRaHours, target.centerDecDeg)
                val center = Vec3.fromRaDec(result.centerRaHours, result.centerDecDeg)
                val err = center.angularSeparationDeg(truth)
                val fovErr = abs(result.horizontalFovDeg - target.horizontalFovDeg)
                println("FIELD $run ${target.id} $ms $err $fovErr ${result.identifiedStars.size}")
                assertTrue(target.id, result.isSolved && err < 0.05 && fovErr < 0.1)
            }
        }
    }

    @Test fun featurelessFrameCannotSolve() {
        val blank = IntArray(512 * 384) { 0xff101010.toInt() }
        val result = StarPlateSolver.solvePixels(blank, 512, 384)
        assertTrue(!result.isSolved && result.identifiedStars.isEmpty())
    }
}
