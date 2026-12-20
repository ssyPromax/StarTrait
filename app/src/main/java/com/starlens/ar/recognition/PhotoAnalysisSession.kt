package com.starlens.ar.recognition

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class PhotoState<Image>(
    val requestId: Long = 0,
    val fov: FovRangeOption = FovRangeOption.AUTO,
    val image: Image? = null,
    val progress: SolveProgress? = null,
    val result: PhotoSolveResult? = null,
    val error: String? = null
)

/** Selection events run on the UI thread. Solver callbacks may arrive on worker threads. */
internal class PhotoAnalysisSession<Image : Any>(
    private val scope: CoroutineScope,
    private val solve: suspend (Image, FovRangeOption, (SolveProgress) -> Unit) -> PhotoSolveResult
) {
    private val mutableState = MutableStateFlow(PhotoState<Image>())
    val state = mutableState.asStateFlow()
    private var currentJob: Job? = null
    private var loadImage: (suspend () -> Image)? = null
    private val solverLock = Mutex()

    fun selectImage(fov: FovRangeOption = state.value.fov, load: suspend () -> Image) {
        loadImage = load
        start(load, fov)
    }

    fun selectFov(fov: FovRangeOption) {
        if (state.value.fov == fov && state.value.error == null) return
        // The loader belongs to the latest selection even when decoding hasn't finished.
        val load = loadImage
        if (load == null) mutableState.value = PhotoState(fov = fov) else start(load, fov)
    }

    private fun start(load: suspend () -> Image, fov: FovRangeOption) {
        val id = state.value.requestId + 1
        mutableState.value = PhotoState(
            requestId = id, fov = fov,
            progress = SolveProgress(0f, "正在准备照片…", emptyList(), 5.0)
        )
        currentJob?.cancel()
        currentJob = scope.launch {
            try {
                // Serialize the short non-cancellable portions (e.g. platform image decode).
                solverLock.withLock {
                    ensureActive()
                    val image = load()
                    ensureActive()
                    loadImage = { image }
                    mutableState.update { it.copy(image = image) }
                    val result = solve(image, fov) { progress ->
                        mutableState.update {
                            if (it.requestId == id && it.progress != null) it.copy(progress = progress) else it
                        }
                    }
                    ensureActive()
                    mutableState.update { it.copy(result = result, progress = null) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.update {
                    if (it.requestId == id) it.copy(error = failure.message ?: "照片识别失败", progress = null) else it
                }
            }
        }
    }
}
