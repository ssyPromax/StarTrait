package com.starlens.ar

import com.starlens.ar.update.UpdateCheckOutcome
import com.starlens.ar.update.UpdateChecks
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class UpdateChecksTest {
    @Test fun manualTapJoinsAutomaticRequest() = runBlocking {
        var count = 0
        val pending = CompletableDeferred<UpdateCheckOutcome>()
        val checks = UpdateChecks(this) {
            count++
            pending.await()
        }
        checks.request(false)
        yield()
        assertFalse(checks.state.value.manual)
        repeat(3) { checks.request(true) }
        assertTrue(checks.state.value.running && checks.state.value.manual)
        val expected = UpdateCheckOutcome.UpToDate("1.2.12")
        pending.complete(expected)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(1, count)
        assertEquals(expected, checks.state.value.result)
        assertFalse(checks.state.value.running)
        checks.dismiss()
        assertNull(checks.state.value.result)
    }

    @Test fun startupErrorIsSilentAndManualRetryRecovers() = runBlocking {
        var calls = 0
        val checks = UpdateChecks(this) {
            if (++calls < 3) error("offline")
            UpdateCheckOutcome.UpToDate("1.2.12")
        }
        checks.request(false)
        yield()
        assertEquals(UpdateChecks.State(), checks.state.value)
        checks.request(true)
        yield()
        assertTrue(checks.state.value.result is UpdateCheckOutcome.Error)
        checks.request(true)
        yield()
        assertTrue(checks.state.value.result is UpdateCheckOutcome.UpToDate)
    }

    @Test fun timeoutReleasesRequest() = runBlocking {
        val checks = UpdateChecks(this, timeoutMillis = 20) { awaitCancellation() }
        checks.request(true)
        coroutineContext.job.children.toList().joinAll()
        assertTrue(checks.state.value.result is UpdateCheckOutcome.Error)
        assertFalse(checks.state.value.running)
    }

    @Test fun cancellationClearsProgressWithoutShowingNetworkError() = runBlocking {
        val checks = UpdateChecks(this) { awaitCancellation() }
        checks.request(true)
        yield()
        coroutineContext.job.children.toList().forEach { it.cancelAndJoin() }
        assertEquals(UpdateChecks.State(), checks.state.value)
    }
}
