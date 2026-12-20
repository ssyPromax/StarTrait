package com.starlens.ar.recognition

import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt

/** The slider controls automatic labels only. Manual selections survive filters and label toggles. */
internal data class PhotoOverlayOptions(
    val showConstellationLines: Boolean = true,
    val showStarLabels: Boolean = false,
    val showAllStarRings: Boolean = false,
    val labelDensity: Float = 0.1f,
    val selectedStarIds: Set<String> = emptySet(),
    val highlightedConstellationId: String? = null
) {
    val activeDensity: Float get() = if (showStarLabels) labelDensity else 0f

    // Keep the last non-zero value for the next press of the label switch.
    fun withDensity(value: Float): PhotoOverlayOptions =
        if (value <= 0f) copy(showStarLabels = false)
        else copy(showStarLabels = true, labelDensity = value.coerceAtMost(1f))

    fun toggleStar(id: String) = copy(
        selectedStarIds = if (id in selectedStarIds) selectedStarIds - id else selectedStarIds + id
    )

    fun automaticLabelCount(total: Int): Int {
        if (activeDensity <= 0f || total <= 0) return 0
        // Each quarter of slider travel adds twice as many names as the previous quarter.
        val fraction = (16.0.pow(activeDensity.toDouble()) - 1.0) / 15.0
        return (fraction * total).roundToInt().coerceIn(1, total)
    }

    fun matches(constellationId: String) =
        highlightedConstellationId == null || highlightedConstellationId == constellationId
}

internal data class StarRing(val radius: Float, val selected: Boolean, val active: Boolean)

/** Built when the annotations change, not on each frame of a pan or zoom. */
internal class PhotoOverlayPlan(result: PhotoSolveResult, val options: PhotoOverlayOptions) {
    val constellations = if (options.showConstellationLines) result.constellationOverlays else emptyList()

    // Endpoints that match a detected star use the exact same normalized coordinates as the star.
    // Repeated vertices, constellation rings and selected rings should only be drawn once.
    val rings = buildMap<Pair<Float, Float>, StarRing> {
        for (overlay in constellations) {
            val node = StarRing(8f, selected = false, active = options.matches(overlay.constellation.id))
            for ((a, b) in overlay.segments) {
                put(a, node)
                put(b, node)
            }
        }
        for (item in result.identifiedStars) {
            val selected = item.star.id in options.selectedStarIds
            val center = item.normX to item.normY
            if (!selected && !options.showAllStarRings && center !in this) continue
            val radius = when {
                selected -> 17f
                item.star.magnitude <= 2.2f -> 12f
                item.star.magnitude <= 4.5f -> 9.5f
                else -> 7f
            }
            put(center, StarRing(radius, selected, options.matches(item.constellation.id)))
        }
    }

    private val eligible = result.identifiedStars.filter { options.matches(it.constellation.id) }
    val automaticCount = options.automaticLabelCount(eligible.size)
    val labels: List<IdentifiedPhotoStar> = buildList {
        val byBrightness = compareBy<IdentifiedPhotoStar> { it.star.magnitude }.thenBy { it.star.id }
        val selectedIds = options.selectedStarIds
        if (selectedIds.isNotEmpty()) {
            addAll(result.identifiedStars.filter { it.star.id in selectedIds }.sortedWith(byBrightness))
        }
        if (automaticCount > 0) {
            eligible.sortedWith(byBrightness).take(automaticCount).filterTo(this) { it.star.id !in selectedIds }
        }
    }
}

internal data class LineSegment(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

/** Trim in screen pixels, after aspect ratio, zoom and pan have been applied. */
internal fun trimmedSegment(
    x1: Float, y1: Float, x2: Float, y2: Float, startRadius: Float, endRadius: Float
): LineSegment? {
    val dx = x2 - x1
    val dy = y2 - y1
    val distance = hypot(dx, dy)
    if (distance <= startRadius + endRadius) return null
    val ux = dx / distance
    val uy = dy / distance
    return LineSegment(
        x1 + ux * startRadius, y1 + uy * startRadius,
        x2 - ux * endRadius, y2 - uy * endRadius
    )
}
