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

data class ExportOverlayOptions(
    val showConstellationLines: Boolean,
    val showStarLabels: Boolean,
    val showAllStarRings: Boolean,
    val showFieldDots: Boolean,
    val highlightedStarId: String?,
    val highlightedConstellationId: String?,
    val accentColorArgb: Int,
    val goldColorArgb: Int
)

data class SavedImageResult(
    val fileName: String,
    val displayPath: String,
    val labeledStarCount: Int
)

/**
 * Renders a high-resolution annotated starry sky PNG matching the user's currently active overlay toggles
 * (constellation lines, star labels including faint Tycho-2 stars down to V<=10.0, star rings, faint field dots)
 * and saves it directly to the device gallery (`Pictures/StarTrait/`).
 */
object AnnotatedStarImageExporter {

    private data class RenderOutput(
        val bitmap: Bitmap,
        val labeledStarCount: Int
    )

    suspend fun saveAnnotatedImageToGallery(
        context: Context,
        source: Bitmap,
        result: PhotoSolveResult,
        options: ExportOverlayOptions
    ): SavedImageResult {
        val rendered = withContext(Dispatchers.Default) {
            renderAnnotatedBitmap(source, result, options)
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
        options: ExportOverlayOptions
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
        val occupiedRects = ArrayList<RectF>(256)

        val accent = options.accentColorArgb
        val gold = options.goldColorArgb

        // 1. Constellation Stick-Figure Lines & Constellation Labels
        if (options.showConstellationLines) {
            val glowLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = 7.5f * unit
            }
            val crispLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = 2.6f * unit
            }
            val constTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(gold, 245)
                textSize = 30f * unit
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(8f * unit, 0f, 1.5f * unit, Color.BLACK)
            }

            for (overlay in result.constellationOverlays) {
                val isConstActive = options.highlightedConstellationId == null ||
                    options.highlightedConstellationId == overlay.constellation.id
                val alphaMul = if (isConstActive) 1f else 0.28f
                val lineCol = if (options.highlightedConstellationId == overlay.constellation.id) gold else accent

                glowLinePaint.color = withAlpha(lineCol, (56 * alphaMul).toInt())
                crispLinePaint.color = withAlpha(lineCol, (218 * alphaMul).toInt())

                for ((a, b) in overlay.segments) {
                    val x1 = a.first * w; val y1 = a.second * h
                    val x2 = b.first * w; val y2 = b.second * h
                    canvas.drawLine(x1, y1, x2, y2, glowLinePaint)
                    canvas.drawLine(x1, y1, x2, y2, crispLinePaint)
                }

                val lx = overlay.labelNormX * w
                val ly = overlay.labelNormY * h
                if (lx in (16f * unit)..(w - 16f * unit) && ly in (36f * unit)..(h - 16f * unit) && isConstActive) {
                    val title = "【${overlay.constellation.nameZh}】"
                    val tw = constTextPaint.measureText(title)
                    val ty = ly - 14f * unit
                    occupiedRects.add(RectF(lx - tw * 0.5f - 4f, ty - 32f * unit, lx + tw * 0.5f + 4f, ty + 6f))
                    canvas.drawText(title, lx, ty, constTextPaint)
                }
            }
        }

        // 2. Optional Faint >6.0 Mag Uncatalogued Field Stars
        if (options.showFieldDots) {
            val fieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * unit
                color = Color.argb(145, 128, 216, 255)
            }
            val fieldR = 5.5f * unit
            for (fs in result.fieldStars) {
                val fx = fs.normX * w
                val fy = fs.normY * h
                if (fx in 0f..w && fy in 0f..h) {
                    canvas.drawCircle(fx, fy, fieldR, fieldPaint)
                }
            }
        }

        // 3. Identified Stars (Rings + Full Smart Non-Overlapping Labels including Faint Tycho-2 Stars!)
        val orderedStars = result.identifiedStars.sortedWith(
            compareByDescending<IdentifiedPhotoStar> { it.star.id == options.highlightedStarId }
                .thenByDescending { it.star.hasTraditionalChineseName && it.star.magnitude <= 5.0f }
                .thenBy { it.star.magnitude }
        )

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        val starLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
            setShadowLayer(5.5f * unit, 0f, 1.2f * unit, Color.BLACK)
        }

        // Reserve bottom-left strip for clean metadata caption
        val footerHeight = 46f * unit
        occupiedRects.add(RectF(0f, h - footerHeight - 8f * unit, w * 0.78f, h))

        var labeledCount = 0

        for (item in orderedStars) {
            val isConstMatch = options.highlightedConstellationId == null ||
                options.highlightedConstellationId == item.constellation.id
            val isHighlighted = item.star.id == options.highlightedStarId

            val sx = item.normX * w
            val sy = item.normY * h
            if (sx !in 0f..w || sy !in 0f..h) continue

            val ringRadius = when {
                isHighlighted -> 16f * unit
                item.star.magnitude <= 2.2f -> 12f * unit
                item.star.magnitude <= 4.5f -> 9.5f * unit
                item.star.magnitude <= 7.0f -> 7.2f * unit
                else -> 5.6f * unit
            }

            val shouldDrawRing = options.showAllStarRings || item.star.magnitude <= 4.5f || isHighlighted
            if (shouldDrawRing) {
                val ringAlpha = when {
                    isHighlighted -> 255
                    !isConstMatch -> 64
                    item.star.magnitude <= 4.5f -> 235
                    item.star.magnitude <= 7.5f -> 195
                    else -> 150
                }
                ringPaint.color = withAlpha(if (isHighlighted) gold else accent, ringAlpha)
                ringPaint.strokeWidth = (if (isHighlighted) 3.2f else 1.8f) * unit
                canvas.drawCircle(sx, sy, ringRadius, ringPaint)
                occupiedRects.add(RectF(sx - ringRadius, sy - ringRadius, sx + ringRadius, sy + ringRadius))
            }

            if (!options.showStarLabels || (!isConstMatch && !isHighlighted)) continue

            // Annotate ALL identifiable stars (named bright stars AND faint Tycho-2 / HIP stars down to V<=10.0!)
            val cleanName = item.star.nameZh.substringBefore("(")
            val isBrightOrNamed = item.star.hasTraditionalChineseName || item.star.magnitude <= 5.5f
            val labelText = when {
                isHighlighted || (item.star.hasTraditionalChineseName && item.star.magnitude <= 3.5f) ->
                    "$cleanName(${item.constellation.nameZh})"
                else -> cleanName
            }

            val fontSize = when {
                isHighlighted -> 24f * unit
                isBrightOrNamed -> 20f * unit
                else -> 15.5f * unit // Crisp compact font so dense faint Tycho-2 stars pack cleanly without overlap
            }
            starLabelPaint.textSize = fontSize
            starLabelPaint.color = when {
                isHighlighted -> gold
                isBrightOrNamed -> Color.WHITE
                else -> Color.argb(232, 212, 236, 255)
            }
            starLabelPaint.typeface = if (isBrightOrNamed || isHighlighted) {
                Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            } else {
                Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            }

            val textW = starLabelPaint.measureText(labelText)
            val textH = fontSize * 1.05f
            val pad = ringRadius + 5f * unit
            val diagPad = pad * 0.78f

            // 8-direction smart collision avoidance so maximum number of faint stars get clean labels!
            val candidates = arrayOf(
                Pair(sx + pad, sy + textH * 0.34f),                         // Right
                Pair(sx - pad - textW, sy + textH * 0.34f),                 // Left
                Pair(sx - textW * 0.5f, sy - pad - 2f * unit),              // Top
                Pair(sx - textW * 0.5f, sy + pad + textH),                  // Bottom
                Pair(sx + diagPad, sy - diagPad),                           // Top-Right
                Pair(sx - diagPad - textW, sy - diagPad),                   // Top-Left
                Pair(sx + diagPad, sy + diagPad + textH),                   // Bottom-Right
                Pair(sx - diagPad - textW, sy + diagPad + textH)            // Bottom-Left
            )

            val margin = 6f * unit
            var chosenX = 0f
            var chosenY = 0f
            var chosenRect: RectF? = null

            for ((cx, cy) in candidates) {
                val r = RectF(cx - 2f * unit, cy - textH, cx + textW + 2f * unit, cy + 3f * unit)
                if (r.left < margin || r.right > w - margin || r.top < margin || r.bottom > h - margin) continue
                if (isHighlighted) {
                    chosenX = cx; chosenY = cy; chosenRect = r
                    break
                }
                var overlaps = false
                for (occ in occupiedRects) {
                    if (RectF.intersects(r, occ)) {
                        overlaps = true
                        break
                    }
                }
                if (!overlaps) {
                    chosenX = cx; chosenY = cy; chosenRect = r
                    break
                }
            }

            if (chosenRect != null) {
                occupiedRects.add(chosenRect)
                canvas.drawText(labelText, chosenX, chosenY, starLabelPaint)
                labeledCount++
            }
        }

        // 4. Clean subtle bottom-left astrometric caption badge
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

        return RenderOutput(outBmp, labeledCount)
    }

    private fun withAlpha(argb: Int, alpha: Int): Int {
        return (alpha.coerceIn(0, 255) shl 24) or (argb and 0x00FFFFFF)
    }
}
