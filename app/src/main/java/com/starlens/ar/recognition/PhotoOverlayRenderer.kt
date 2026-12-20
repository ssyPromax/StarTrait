package com.starlens.ar.recognition

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface

/** A snapshot shared by the preview and the save action. Each draw owns its paints and layout. */
internal class PhotoOverlayRenderer(
    private val plan: PhotoOverlayPlan,
    private val accent: Int,
    private val gold: Int,
    private val foreground: Int
) {
    fun draw(
        canvas: Canvas, width: Float, height: Float, unit: Float,
        zoom: Float = 1f, panX: Float = 0f, panY: Float = 0f, caption: RectF? = null
    ): Int {
        val options = plan.options
        fun x(nx: Float) = ((nx - 0.5f) * zoom + 0.5f) * width + panX
        fun y(ny: Float) = ((ny - 0.5f) * zoom + 0.5f) * height + panY

        val layout = LabelLayout(width, height, unit)
        if (caption != null) layout.reserve(caption)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.BUTT
        }

        if (plan.constellations.isNotEmpty()) {
            // Also protect stars crossed by a line between two other vertices.
            val interiors = Path()
            for ((center, ring) in plan.rings) {
                interiors.addCircle(x(center.first), y(center.second), ring.radius * unit, Path.Direction.CW)
            }
            val saved = canvas.save()
            canvas.clipOutPath(interiors)
            for (overlay in plan.constellations) {
                val id = overlay.constellation.id
                val active = options.matches(id)
                stroke.color = if (options.highlightedConstellationId == id) gold else accent
                for ((a, b) in overlay.segments) {
                    val line = trimmedSegment(
                        x(a.first), y(a.second), x(b.first), y(b.second),
                        plan.rings.getValue(a).radius * unit, plan.rings.getValue(b).radius * unit
                    ) ?: continue
                    stroke.alpha = if (active) 45 else 12
                    stroke.strokeWidth = 4.5f * unit
                    canvas.drawLine(line.x1, line.y1, line.x2, line.y2, stroke)
                    stroke.alpha = if (active) 215 else 60
                    stroke.strokeWidth = 1.6f * unit
                    canvas.drawLine(line.x1, line.y1, line.x2, line.y2, stroke)
                }
            }
            canvas.restoreToCount(saved)
        }

        for ((center, ring) in plan.rings) {
            val sx = x(center.first)
            val sy = y(center.second)
            val r = ring.radius * unit
            if (sx < -r || sx > width + r || sy < -r || sy > height + r) continue
            stroke.color = if (ring.selected) gold else accent
            stroke.alpha = when {
                ring.selected -> 255
                !ring.active -> 64
                else -> 215
            }
            stroke.strokeWidth = (if (ring.selected) 3.2f else 1.8f) * unit
            canvas.drawCircle(sx, sy, r, stroke)
            layout.reserve(RectF(sx - r, sy - r, sx + r, sy + r))
        }

        // Keep room for the stars themselves when labels are enabled without rings.
        for (item in plan.labels) {
            if (item.normX to item.normY in plan.rings) continue
            val sx = x(item.normX)
            val sy = y(item.normY)
            if (sx !in 0f..width || sy !in 0f..height) continue
            val r = 4f * unit
            layout.reserve(RectF(sx - r, sy - r, sx + r, sy + r))
        }

        fun placeTitles() {
            for (overlay in plan.constellations) {
                if (!options.matches(overlay.constellation.id)) continue
                val sx = x(overlay.labelNormX)
                val sy = y(overlay.labelNormY)
                if (sx !in 0f..width || sy !in 0f..height) continue
                layout.place("【${overlay.constellation.nameZh}】", sx, sy, 10f, 26f, accent)
            }
        }

        // Position manual labels first, constellation titles second and automatic names last.
        var count = 0
        var titlesPlaced = false
        for (item in plan.labels) {
            val sx = x(item.normX)
            val sy = y(item.normY)
            if (sx !in 0f..width || sy !in 0f..height) continue
            val selected = item.star.id in options.selectedStarIds
            if (!selected && !titlesPlaced) {
                placeTitles()
                titlesPlaced = true
            }
            val name = item.star.nameZh.substringBefore("(").ifBlank { item.star.id }
            val radius = plan.rings[item.normX to item.normY]?.radius ?: 5f
            val size = when {
                selected -> 25f
                item.star.hasTraditionalChineseName -> 20f
                else -> 16f
            }
            layout.place(name, sx, sy, radius, size, if (selected) gold else foreground)
            count++
        }
        if (!titlesPlaced) placeTitles()
        layout.draw(canvas)
        return count
    }
}

/** Reserve the best slots for manual labels and bright stars, then paint them last. */
private class LabelLayout(private val width: Float, private val height: Float, private val unit: Float) {
    private data class Label(val text: String, val left: Float, val baseline: Float, val size: Float, val color: Int)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(5f * unit, 0f, unit, Color.BLACK)
    }
    private val labels = ArrayList<Label>()
    // Only test rectangles in nearby rows, even with every star and ring visible.
    private val rowHeight = 36f * unit
    private val rows = Array((height / rowHeight).toInt() + 1) { ArrayList<RectF>() }
    private fun row(y: Float) = (y / rowHeight).toInt().coerceIn(rows.indices)

    fun reserve(rect: RectF) {
        for (i in row(rect.top)..row(rect.bottom)) rows[i].add(rect)
    }

    fun place(text: String, x: Float, y: Float, radius: Float, size: Float, color: Int) {
        val margin = 3f * unit
        paint.textSize = size * unit
        val w = paint.measureText(text)
        val h = paint.descent() - paint.ascent()
        val rect = RectF()
        var bestX = 0f
        var bestY = 0f
        var bestScore = Float.MAX_VALUE

        // At full density even crowded labels must be present. Prefer a free slot, then the
        // smallest overlap, keeping edge labels on the image rather than dropping them.
        for (candidate in 0 until 24) {
            val slot = candidate % 8
            val gap = (radius + 5f) * unit + (candidate / 8) * h * 0.8f
            val diagonal = gap * 0.75f
            val left = when (slot) {
                0, 1 -> x - w / 2
                2 -> x + gap
                3 -> x - gap - w
                4, 6 -> x + diagonal
                else -> x - diagonal - w
            }
            val top = when (slot) {
                0 -> y - gap - h
                1 -> y + gap
                2, 3 -> y - h / 2
                4, 5 -> y - diagonal - h
                else -> y + diagonal
            }
            val tx = left.coerceIn(margin, (width - w - margin).coerceAtLeast(margin))
            val ty = top.coerceIn(margin, (height - h - margin).coerceAtLeast(margin))
            rect.set(tx - unit, ty, tx + w + unit, ty + h)
            var score = if (tx != left || ty != top) unit * unit else 0f
            val first = row(rect.top)
            scan@ for (i in first..row(rect.bottom)) {
                for (other in rows[i]) {
                    if (i > first && row(other.top) < i) continue
                    if (!RectF.intersects(rect, other)) continue
                    score += (minOf(rect.right, other.right) - maxOf(rect.left, other.left)) *
                        (minOf(rect.bottom, other.bottom) - maxOf(rect.top, other.top))
                    if (score >= bestScore) break@scan
                }
            }
            if (score < bestScore) {
                bestX = tx
                bestY = ty
                bestScore = score
                if (score == 0f) break
            }
        }
        reserve(RectF(bestX - unit, bestY, bestX + w + unit, bestY + h))
        labels.add(Label(text, bestX, bestY - paint.ascent(), paint.textSize, color))
    }

    fun draw(canvas: Canvas) {
        for (i in labels.indices.reversed()) {
            val label = labels[i]
            paint.textSize = label.size
            paint.color = label.color
            canvas.drawText(label.text, label.left, label.baseline, paint)
        }
    }
}
