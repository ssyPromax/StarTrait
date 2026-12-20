package com.starlens.ar

import com.starlens.ar.recognition.FovRangeOption
import com.starlens.ar.recognition.PhotoAnalysisSession
import com.starlens.ar.recognition.SolveProgress
import com.starlens.ar.recognition.StarPlateSolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoAnalysisSessionTest {
    private val result = StarPlateSolver.solveFromDetections(emptyList(), 100, 120)

    @Test fun newSelectionRejectsLateCallbacksAndReusesOnlyLatestImage() = runBlocking {
        val oldStarted = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        val releaseNew = CompletableDeferred<Unit>()
        val finalDone = CompletableDeferred<Unit>()
        lateinit var lateCallback: (SolveProgress) -> Unit
        var loads = 0
        var cancelled = false
        val session = PhotoAnalysisSession<String>(this) { image, fov, progress ->
            if (image == "old") {
                lateCallback = progress
                oldStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            assertEquals("new", image)
            if (fov == FovRangeOption.AUTO) {
                newStarted.complete(Unit)
                releaseNew.await()
            } else {
                finalDone.complete(Unit)
            }
            result
        }
        withTimeout(5_000) {
            session.selectImage { "old" }
            oldStarted.await()
            session.selectImage { loads++; "new" }
            newStarted.await()
            assertTrue(cancelled)
            val current = session.state.value
            lateCallback(SolveProgress(1f, "late", emptyList(), 0.0))
            assertEquals(current, session.state.value)
            session.selectFov(FovRangeOption.PHONE_MAIN)
            finalDone.await()
            assertEquals(1, loads)
            assertEquals("new", session.state.value.image)
            assertEquals(FovRangeOption.PHONE_MAIN, session.state.value.fov)
            assertEquals(result, session.state.value.result)
            assertNull(session.state.value.progress)
            assertNull(session.state.value.error)
        }
    }

    @Test fun fovDuringDecodeUsesIncomingSourceAndFailedLoadClearsResult() = runBlocking {
        val decoding = CompletableDeferred<Unit>()
        val solved = CompletableDeferred<Unit>()
        val failure = CompletableDeferred<Unit>()
        val session = PhotoAnalysisSession<String>(this) { image, fov, _ ->
            if (image == "gallery") {
                assertEquals(FovRangeOption.TELEPHOTO, fov)
                solved.complete(Unit)
            }
            result
        }
        withTimeout(5_000) {
            session.selectImage { "camera" }
            kotlinx.coroutines.yield()
            assertEquals(result, session.state.value.result)
            session.selectImage {
                if (decoding.complete(Unit)) awaitCancellation()
                "gallery"
            }
            decoding.await()
            assertNull(session.state.value.image)
            assertNull(session.state.value.result)
            session.selectFov(FovRangeOption.TELEPHOTO)
            solved.await()
            assertEquals("gallery", session.state.value.image)
            session.selectImage {
                failure.complete(Unit)
                error("decode failed")
            }
            failure.await()
            assertNull(session.state.value.image)
            assertNull(session.state.value.result)
            assertNull(session.state.value.progress)
            assertEquals("decode failed", session.state.value.error)
        }
    }

    @Test fun interruptedDetectorPropagatesCancellation() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            StarPlateSolver.solvePixels(IntArray(512 * 384), 512, 384, checkActive = {
                if (++checks == 4) throw CancellationException("replaced")
            })
        }
        assertEquals(4, checks)
    }
}
