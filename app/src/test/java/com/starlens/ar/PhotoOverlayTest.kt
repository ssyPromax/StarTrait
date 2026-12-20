package com.starlens.ar

import com.starlens.ar.astronomy.Constellation
import com.starlens.ar.astronomy.StarEntry
import com.starlens.ar.recognition.IdentifiedPhotoStar
import com.starlens.ar.recognition.PhotoConstellationOverlay
import com.starlens.ar.recognition.PhotoOverlayOptions
import com.starlens.ar.recognition.PhotoOverlayPlan
import com.starlens.ar.recognition.PhotoSolveResult
import com.starlens.ar.recognition.trimmedSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoOverlayTest {
    private val first = Constellation("A", "甲座", "A", 1, 1.0, 0.0, "", "", emptyList())
    private val second = first.copy(id = "B", nameZh = "乙座")
    private val a = star("a", "甲一", -1f, first, 0.1f)
    private val b = star("b", "TYC 1-2-1", 2f, first, 0.3f)
    private val c = star("c", "乙一", 2f, second, 0.5f)
    private val d = star("d", "TYC 1-4-1", 8f, second, 0.7f)
    private val result = PhotoSolveResult(
        isSolved = true, imageWidth = 1600, imageHeight = 900, statusMessage = "",
        centerRaHours = 1.0, centerDecDeg = 0.0, horizontalFovDeg = 50.0,
        catalogDepthMag = 9f, detectedBlobCount = 4,
        identifiedStars = listOf(d, c, a, b),
        fieldStars = emptyList(),
        constellationOverlays = listOf(
            PhotoConstellationOverlay(first, listOf(a.center to b.center), 0.2f, 0.5f, 2)
        ),
        constellationsSummary = listOf(first to 2, second to 2)
    )
    private val off = PhotoOverlayOptions(showConstellationLines = false)

    @Test fun onlyLineNodesAreCircledByDefault() {
        val options = PhotoOverlayOptions()
        assertTrue(options.showConstellationLines)
        assertFalse(options.showStarLabels)
        assertFalse(options.showAllStarRings)
        val plan = PhotoOverlayPlan(result, options)
        assertEquals(setOf(a.center, b.center), plan.rings.keys)
        assertTrue(plan.labels.isEmpty())
    }

    @Test fun allOffHidesEvenTheBrightestStarsAndRingsDoNotTurnOnLabels() {
        val blank = PhotoOverlayPlan(result, off)
        assertTrue(blank.rings.isEmpty())
        assertTrue(blank.labels.isEmpty())
        val circles = PhotoOverlayPlan(result, off.copy(showAllStarRings = true))
        assertEquals(setOf(a.center, b.center, c.center, d.center), circles.rings.keys)
        assertTrue(circles.labels.isEmpty())
    }

    @Test fun equalSliderStepsDoubleTheNumberOfNewLabels() {
        val counts = listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map {
            off.withDensity(it).automaticLabelCount(150)
        }
        assertEquals(listOf(0, 10, 30, 70, 150), counts)
    }

    @Test fun togglingLabelsRestoresTheSliderPositionAndCount() {
        val hidden = off.withDensity(0.5f).copy(showStarLabels = false)
        assertEquals(0f, hidden.activeDensity, 0f)
        assertEquals(0, hidden.automaticLabelCount(150))
        val restored = hidden.copy(showStarLabels = true)
        assertEquals(0.5f, restored.activeDensity, 0f)
        assertEquals(30, restored.automaticLabelCount(150))
    }

    @Test fun positiveDensityShowsAtLeastOneLabelWhenStarsAreAvailable() {
        val low = off.withDensity(0.01f)
        assertEquals(0, low.automaticLabelCount(0))
        assertEquals(1, low.automaticLabelCount(1))
        assertEquals(1, low.automaticLabelCount(4))
    }

    @Test fun densityRevealsNamesByMagnitudeThenIdIncludingTychoWithoutRings() {
        val ordered = listOf(a, b, c, d)
        for ((index, position) in listOf(0.5f, 0.75f, 0.9f, 1f).withIndex()) {
            val options = off.withDensity(position)
            assertTrue(options.showStarLabels)
            val plan = PhotoOverlayPlan(result, options)
            assertEquals(ordered.take(index + 1), plan.labels)
            assertTrue(plan.rings.isEmpty())
        }
        val zero = off.withDensity(1f).withDensity(0f)
        assertFalse(zero.showStarLabels)
        assertTrue(PhotoOverlayPlan(result, zero).labels.isEmpty())
        assertTrue(PhotoOverlayPlan(result, off.copy(showStarLabels = true, labelDensity = 0f)).labels.isEmpty())
    }

    @Test fun manualSelectionSurvivesZeroDensityFilteringAndIndividualDeselection() {
        val both = off.toggleStar("a").toggleStar("d").withDensity(0f)
            .copy(highlightedConstellationId = first.id)
        val one = both.toggleStar("a")
        assertTrue(off.selectedStarIds.isEmpty())
        assertEquals(setOf("a", "d"), both.selectedStarIds)
        val plan = PhotoOverlayPlan(result, both)
        assertEquals(setOf(a, d), plan.labels.toSet())
        assertEquals(setOf(a.center, d.center), plan.rings.keys)
        val remaining = PhotoOverlayPlan(result, one)
        assertEquals(listOf(d), remaining.labels)
        assertEquals(setOf(d.center), remaining.rings.keys)
        assertTrue(PhotoOverlayPlan(result, one.toggleStar("d")).rings.isEmpty())
    }

    @Test fun manualLabelsAreFirstAndAppearOnceEvenWhenIncludedInAutomaticLabels() {
        val selected = off.toggleStar("d").withDensity(0.75f)
        assertEquals(listOf(d, a, b), PhotoOverlayPlan(result, selected).labels)
        assertEquals(listOf(d, a, b, c), PhotoOverlayPlan(result, selected.withDensity(1f)).labels)
        val bright = off.toggleStar("b").withDensity(0.75f)
        assertEquals(listOf(b, a), PhotoOverlayPlan(result, bright).labels)
    }

    @Test fun selectingALineNodeReplacesItsRingAndEnlargesTheGap() {
        val defaults = PhotoOverlayOptions()
        val before = PhotoOverlayPlan(result, defaults).rings
        val after = PhotoOverlayPlan(result, defaults.toggleStar("a")).rings
        assertEquals(before.keys, after.keys)
        assertTrue(after.getValue(a.center).selected)
        assertTrue(after.getValue(a.center).radius > before.getValue(a.center).radius)
        assertEquals(before[b.center], after[b.center])
    }

    @Test fun densityUsesTheFilteredStarCountAndKeepsOtherSelections() {
        val filtered = off.copy(highlightedConstellationId = second.id).toggleStar("b")
        assertEquals(listOf(b, c), PhotoOverlayPlan(result, filtered.withDensity(0.75f)).labels)
        assertEquals(listOf(b, c, d), PhotoOverlayPlan(result, filtered.withDensity(1f)).labels)
    }

    @Test fun segmentStopsAtBothRingEdgesInImagePixels() {
        // A 3:4 diagonal on a non-square image, with a larger selected ring at one end.
        val segment = requireNotNull(trimmedSegment(100f, 600f, 400f, 200f, 10f, 20f))
        assertEquals(106f, segment.x1, 0.001f)
        assertEquals(592f, segment.y1, 0.001f)
        assertEquals(388f, segment.x2, 0.001f)
        assertEquals(216f, segment.y2, 0.001f)
    }

    @Test fun overlappingTouchingAndCoincidentCirclesDoNotProduceReversedLines() {
        assertNull(trimmedSegment(0f, 0f, 4f, 0f, 2f, 3f))
        assertNull(trimmedSegment(0f, 0f, 3f, 4f, 2f, 3f))
        assertNull(trimmedSegment(9f, 9f, 9f, 9f, 0f, 0f))
    }

    private val IdentifiedPhotoStar.center get() = normX to normY

    private fun star(id: String, name: String, magnitude: Float, group: Constellation, x: Float) =
        IdentifiedPhotoStar(
            StarEntry(id, "TYC $id", 0, name, "", "", group.id, 1.0, 0.0, magnitude),
            group, x, 0.4f, null, 0f
        )
}
