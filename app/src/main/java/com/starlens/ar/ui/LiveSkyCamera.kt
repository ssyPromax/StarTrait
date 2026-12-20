package com.starlens.ar.ui

import android.hardware.camera2.CameraCharacteristics
import android.view.Surface
import android.view.View
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation

internal class LiveSkyCameraState {
    var horizontalFovDeg by mutableFloatStateOf(PreviewOptics.fallback.horizontalFovDeg(9, 16, 90, 1f))
        private set
    var zoomRatio by mutableFloatStateOf(1f)
        private set
    var isReady by mutableStateOf(false)
        private set

    private var camera: Camera? = null

    fun zoomBy(factor: Float) {
        val active = camera ?: return
        val zoom = active.cameraInfo.zoomState.value ?: return
        if (!isReady || !factor.isFinite() || factor <= 0f) return
        val ratio = (zoom.zoomRatio * factor).coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
        // Only the ZoomState observer updates the overlay, including on lifecycle resets.
        if (ratio != zoom.zoomRatio) active.cameraControl.setZoomRatio(ratio)
    }

    internal fun setStreamingCamera(active: Camera?) {
        camera = active
        isReady = active != null
    }

    internal fun updateProjection(
        view: PreviewView,
        preview: Preview,
        info: CameraInfo,
        optics: PreviewOptics
    ) {
        val frame = preview.resolutionInfo
        zoomRatio = info.zoomState.value?.zoomRatio ?: 1f
        horizontalFovDeg = optics.horizontalFovDeg(
            view.width, view.height,
            frame?.rotationDegrees ?: info.getSensorRotationDegrees(preview.targetRotation),
            zoomRatio,
            frame?.resolution?.width ?: 0, frame?.resolution?.height ?: 0,
            frame?.cropRect?.width() ?: 0, frame?.cropRect?.height() ?: 0
        )
    }
}

@Composable
internal fun LiveSkyCamera(
    state: LiveSkyCameraState,
    imageCapture: ImageCapture,
    modifier: Modifier = Modifier,
    onUnavailable: () -> Unit
) {
    val owner = LocalLifecycleOwner.current
    val unavailable by rememberUpdatedState(onUnavailable)
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PreviewView(context).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                previewView = this
            }
        }
    )

    val view = previewView ?: return
    LaunchedEffect(view, owner, state, imageCapture) {
        try {
            val provider = ProcessCameraProvider.awaitInstance(view.context)
            val rotation = view.display?.rotation ?: Surface.ROTATION_0
            val preview = Preview.Builder().setTargetRotation(rotation).build()
            preview.setSurfaceProvider(view.surfaceProvider)
            imageCapture.targetRotation = rotation
            val camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            val info = camera.cameraInfo
            val optics = info.previewOptics()
            fun sync() = state.updateProjection(view, preview, info, optics)
            val zoomObserver = Observer<ZoomState> { sync() }
            val streamObserver = Observer<PreviewView.StreamState> { stream ->
                state.setStreamingCamera(camera.takeIf { stream == PreviewView.StreamState.STREAMING })
                sync()
            }
            val errorObserver = Observer<CameraState> { if (it.error != null) unavailable() }
            val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                view.display?.rotation?.let {
                    preview.targetRotation = it
                    imageCapture.targetRotation = it
                }
                sync()
            }
            try {
                info.zoomState.observe(owner, zoomObserver)
                view.previewStreamState.observe(owner, streamObserver)
                info.cameraState.observe(owner, errorObserver)
                view.addOnLayoutChangeListener(layoutListener)
                awaitCancellation()
            } finally {
                state.setStreamingCamera(null)
                view.removeOnLayoutChangeListener(layoutListener)
                info.cameraState.removeObserver(errorObserver)
                view.previewStreamState.removeObserver(streamObserver)
                info.zoomState.removeObserver(zoomObserver)
                provider.unbind(preview, imageCapture)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            unavailable()
        }
    }
}

@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private fun CameraInfo.previewOptics(): PreviewOptics = runCatching {
    val camera = Camera2CameraInfo.from(this)
    val sensor = camera.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        ?: return PreviewOptics.fallback
    val focal = camera.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        ?.firstOrNull { it.isFinite() && it > 0f } ?: return PreviewOptics.fallback
    if (!sensor.width.isFinite() || !sensor.height.isFinite() || sensor.width <= 0f || sensor.height <= 0f) {
        return PreviewOptics.fallback
    }
    val pixels = camera.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
    val active = camera.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
    if (pixels != null && active != null &&
        active.width() in 1..pixels.width && active.height() in 1..pixels.height
    ) {
        PreviewOptics(sensor.width * active.width() / pixels.width, sensor.height * active.height() / pixels.height, focal)
    } else {
        PreviewOptics(sensor.width, sensor.height, focal)
    }
}.getOrDefault(PreviewOptics.fallback)
