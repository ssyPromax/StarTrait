package com.starlens.ar.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.atan
import kotlin.math.max

/**
 * Loads user-selected starry sky photos, extracts optional EXIF focal-length FOV hints,
 * and runs dual-tier astrometric recognition with configurable [FovRangeOption].
 */
object PhotoRecognitionRepository {

    data class LoadedPhotoAnalysis(
        val displayBitmap: Bitmap,
        val exifHorizontalFovDeg: Double?,
        val result: PhotoSolveResult
    )

    suspend fun analyzeUri(
        context: Context,
        uri: Uri,
        fovOption: FovRangeOption = FovRangeOption.AUTO,
        onProgress: ((SolveProgress) -> Unit)? = null
    ): LoadedPhotoAnalysis = withContext(Dispatchers.Default) {
        onProgress?.invoke(SolveProgress(0.01f, "正在读取图片与 EXIF 信息...", emptyList(), 5.0))
        val (exifRotationDeg, exifFovDeg) = readExifMetadata(context, uri)
        val bitmap = decodeScaledBitmap(context, uri, maxSidePx = 1440, rotationDeg = exifRotationDeg)
            ?: throw IllegalArgumentException("无法读取所选图片文件")
        val result = analyzeBitmapInternal(bitmap, exifFovDeg, fovOption, onProgress)
        LoadedPhotoAnalysis(displayBitmap = bitmap, exifHorizontalFovDeg = exifFovDeg, result = result)
    }

    suspend fun analyzeSamplePreset(
        preset: SampleStarPhotoGenerator.SamplePreset,
        fovOption: FovRangeOption = FovRangeOption.AUTO,
        onProgress: ((SolveProgress) -> Unit)? = null
    ): LoadedPhotoAnalysis = withContext(Dispatchers.Default) {
        onProgress?.invoke(SolveProgress(0.01f, "正在生成星野样张...", emptyList(), 4.0))
        val bitmap = SampleStarPhotoGenerator.renderSampleBitmap(preset, width = 1024, height = 1280)
        val result = analyzeBitmapInternal(bitmap, exifHorizontalFovDeg = null, fovOption = fovOption, onProgress = onProgress)
        LoadedPhotoAnalysis(displayBitmap = bitmap, exifHorizontalFovDeg = null, result = result)
    }

    suspend fun analyzeBitmap(
        bitmap: Bitmap,
        exifHorizontalFovDeg: Double? = null,
        fovOption: FovRangeOption = FovRangeOption.AUTO,
        onProgress: ((SolveProgress) -> Unit)? = null
    ): PhotoSolveResult = withContext(Dispatchers.Default) {
        analyzeBitmapInternal(bitmap, exifHorizontalFovDeg, fovOption, onProgress)
    }

    private fun analyzeBitmapInternal(
        bitmap: Bitmap,
        exifHorizontalFovDeg: Double?,
        fovOption: FovRangeOption,
        onProgress: ((SolveProgress) -> Unit)? = null
    ): PhotoSolveResult {
        val maxSide = max(bitmap.width, bitmap.height)
        val workBmp = if (maxSide > 1280) {
            val scale = 1280f / maxSide
            val w = (bitmap.width * scale).toInt().coerceAtLeast(64)
            val h = (bitmap.height * scale).toInt().coerceAtLeast(64)
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        } else {
            bitmap
        }

        val w = workBmp.width
        val h = workBmp.height
        val pixels = IntArray(w * h)
        workBmp.getPixels(pixels, 0, w, 0, 0, w, h)

        return StarPlateSolver.solvePixels(
            argbPixels = pixels,
            width = w,
            height = h,
            exifHorizontalFovDeg = exifHorizontalFovDeg,
            fovOption = fovOption,
            onProgress = onProgress
        )
    }

    private fun readExifMetadata(context: Context, uri: Uri): Pair<Int, Double?> {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
                val rotDeg = when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
                val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
                val fovDeg = if (focal35 in 10..300) {
                    val sensorSpanMm = if (rotDeg == 90 || rotDeg == 270) 24.0 else 36.0
                    Math.toDegrees(2.0 * atan((sensorSpanMm * 0.5) / focal35.toDouble()))
                } else {
                    null
                }
                Pair(rotDeg, fovDeg)
            } ?: Pair(0, null)
        } catch (_: Exception) {
            Pair(0, null)
        }
    }

    private fun decodeScaledBitmap(
        context: Context,
        uri: Uri,
        maxSidePx: Int,
        rotationDeg: Int
    ): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (max(boundsOpts.outWidth, boundsOpts.outHeight) / sampleSize > maxSidePx * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        return if (rotationDeg != 0) {
            val m = Matrix().apply { postRotate(rotationDeg.toFloat()) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        } else {
            raw
        }
    }
}
