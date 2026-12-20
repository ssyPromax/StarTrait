package com.starlens.ar.recognition

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class SavedImageResult(
    val fileName: String,
    val displayPath: String,
    val labeledStarCount: Int
)

/** Save the current annotations on the full photo, independently of preview zoom and pan. */
internal object AnnotatedStarImageExporter {

    private data class RenderOutput(
        val bitmap: Bitmap,
        val labeledStarCount: Int
    )

    suspend fun saveAnnotatedImageToGallery(
        context: Context,
        source: Bitmap,
        result: PhotoSolveResult,
        overlay: PhotoOverlayRenderer
    ): SavedImageResult {
        val rendered = withContext(Dispatchers.Default) {
            renderAnnotatedBitmap(source, result, overlay)
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "StarTrait_$timestamp.png"

        return try {
            withContext(Dispatchers.IO) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = context.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/StarTrait")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("无法创建相册图片文件")
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            if (!rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                throw IllegalStateException("图片编码保存失败")
                            }
                        } ?: throw IllegalStateException("无法写入相册输出流")

                        val doneValues = ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 0)
                        }
                        resolver.update(uri, doneValues, null, null)
                    } catch (e: Exception) {
                        runCatching { resolver.delete(uri, null, null) }
                        throw e
                    }
                    SavedImageResult(
                        fileName = fileName,
                        displayPath = "Pictures/StarTrait/$fileName",
                        labeledStarCount = rendered.labeledStarCount
                    )
                } else {
                    @Suppress("DEPRECATION")
                    val publicDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                        "StarTrait"
                    )
                    val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
                        publicDir
                    } else {
                        File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "StarTrait").apply { mkdirs() }
                    }
                    val outFile = File(targetDir, fileName)
                    FileOutputStream(outFile).use { out ->
                        if (!rendered.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                            throw IllegalStateException("图片编码保存失败")
                        }
                    }
                    MediaScannerConnection.scanFile(context, arrayOf(outFile.absolutePath), arrayOf("image/png"), null)
                    SavedImageResult(
                        fileName = fileName,
                        displayPath = "Pictures/StarTrait/$fileName",
                        labeledStarCount = rendered.labeledStarCount
                    )
                }
            }
        } finally {
            rendered.bitmap.recycle()
        }
    }

    private fun renderAnnotatedBitmap(
        source: Bitmap,
        result: PhotoSolveResult,
        overlay: PhotoOverlayRenderer
    ): RenderOutput {
        // Ensure crisp high-resolution canvas (>= 1600px long side) so faint Tycho-2 labels stay razor-sharp!
        val srcMax = max(source.width, source.height).coerceAtLeast(1)
        val scaleUp = when {
            srcMax < 1600 -> 1600f / srcMax.toFloat()
            srcMax > 2400 -> 2400f / srcMax.toFloat()
            else -> 1f
        }
        val outW = (source.width * scaleUp).toInt().coerceAtLeast(64)
        val outH = (source.height * scaleUp).toInt().coerceAtLeast(64)

        val outBmp = if (outW != source.width || outH != source.height) {
            val scaled = Bitmap.createScaledBitmap(source, outW, outH, true)
            if (scaled.config == Bitmap.Config.ARGB_8888 && scaled.isMutable) {
                scaled
            } else {
                scaled.copy(Bitmap.Config.ARGB_8888, true).also {
                    if (scaled != source) scaled.recycle()
                }
            }
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }

        if (!result.isSolved) {
            return RenderOutput(outBmp, 0)
        }

        val canvas = Canvas(outBmp)
        val w = outW.toFloat()
        val h = outH.toFloat()
        val unit = min(w, h) / 1000f // Resolution-independent scale unit

        val badgeText = "StarTrait · RA ${"%.2f".format(Locale.US, result.centerRaHours)}h · Dec ${"%+.2f°".format(Locale.US, result.centerDecDeg)} · 视场 ${"%.1f°".format(Locale.US, result.horizontalFovDeg)} · ${result.identifiedStars.size} 颗恒星"
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 230, 242, 255)
            textSize = 17f * unit
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val badgeW = badgePaint.measureText(badgeText)
        val bx = 16f * unit
        val by = h - 16f * unit
        val bgRect = RectF(bx - 10f * unit, by - 24f * unit, bx + badgeW + 10f * unit, by + 8f * unit)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 6, 13, 30)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(bgRect, 8f * unit, 8f * unit, bgPaint)
        canvas.drawText(badgeText, bx, by, badgePaint)

        val labeledCount = overlay.draw(canvas, w, h, unit, caption = bgRect)
        return RenderOutput(outBmp, labeledCount)
    }
}
