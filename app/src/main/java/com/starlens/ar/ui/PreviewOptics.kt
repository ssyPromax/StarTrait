package com.starlens.ar.ui

import kotlin.math.atan

/** Sensor dimensions and focal length at 1× for a rectilinear rear camera. */
internal class PreviewOptics(
    private val widthMm: Float,
    private val heightMm: Float,
    private val focalLengthMm: Float
) {
    /** CameraX reports resolution and crop in the unrotated sensor coordinate system. */
    fun horizontalFovDeg(
        viewWidth: Int,
        viewHeight: Int,
        rotationDegrees: Int,
        zoomRatio: Float,
        streamWidth: Int = 0,
        streamHeight: Int = 0,
        cropWidth: Int = streamWidth,
        cropHeight: Int = streamHeight
    ): Float {
        // First crop the active sensor to the stream aspect ratio, then apply
        // CameraX's optional viewport crop before PreviewView's FILL_CENTER.
        var width = widthMm
        var height = heightMm
        if (streamWidth > 0 && streamHeight > 0) {
            val mmPerPixel = minOf(width / streamWidth, height / streamHeight)
            width = mmPerPixel * (cropWidth.takeIf { it in 1..streamWidth } ?: streamWidth)
            height = mmPerPixel * (cropHeight.takeIf { it in 1..streamHeight } ?: streamHeight)
        }
        val rotated = rotationDegrees % 180 != 0
        val frameWidth = if (rotated) height else width
        val frameHeight = if (rotated) width else height
        val visibleWidth = if (viewWidth > 0 && viewHeight > 0) {
            minOf(frameWidth, frameHeight * viewWidth / viewHeight)
        } else frameWidth
        val zoom = zoomRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
        return Math.toDegrees(2 * atan(visibleWidth / (2.0 * focalLengthMm * zoom))).toFloat()
    }

    companion object {
        // Typical phone main lens, about 24 mm full-frame equivalent.
        val fallback = PreviewOptics(6.4f, 4.8f, 4.5f)
    }
}
