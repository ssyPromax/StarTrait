package com.starlens.ar.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Requests and completions run on the UI thread. A tap promotes a silent check in place. */
internal class UpdateChecks(
    private val scope: CoroutineScope,
    private val timeoutMillis: Long = 25_000,
    private val check: suspend () -> UpdateCheckOutcome
) {
    data class State(
        val running: Boolean = false,
        val manual: Boolean = false,
        val result: UpdateCheckOutcome? = null
    )

    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()

    fun request(manual: Boolean) {
        if (current.value.running) {
            if (manual) current.value = current.value.copy(manual = true)
            return
        }
        current.value = State(running = true, manual = manual)
        scope.launch {
            var result: UpdateCheckOutcome? = null
            try {
                result = withTimeoutOrNull(timeoutMillis) { check() }
                    ?: UpdateCheckOutcome.Error("检查更新超时，请检查网络后重试")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                result = UpdateCheckOutcome.Error("暂时无法连接 GitHub，请稍后重试")
            } finally {
                val visible = current.value.manual || result is UpdateCheckOutcome.UpdateAvailable
                current.value = State(result = result.takeIf { visible })
            }
        }
    }

    fun dismiss() {
        if (!current.value.running) current.value = State()
    }
}
