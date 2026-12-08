package com.paperreader.domain.ink

import com.paperreader.domain.model.NormalizedStrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InkStrokeSplitterTest {

    private fun horizontalLinePoints(count: Int = 21): List<NormalizedStrokePoint> {
        return (0 until count).map { i ->
            NormalizedStrokePoint(
                x = i * 10f, // 0..200
                y = 50f,
                pressure = 0.5f,
                tiltRadians = 0f,
                orientationRadians = 0f,
                elapsedTimeMillis = i * 10L
            )
        }
    }

    @Test
    fun `eraser crossing middle splits stroke into two valid fragments`() {
        val pts = horizontalLinePoints()
        val result = InkStrokeSplitter.splitStrokeByEraserSegment(
            points = pts,
            segStartX = 100f,
            segStartY = 30f,
            segEndX = 100f,
            segEndY = 70f,
            eraserRadius = 15f
        )

        assertNotNull(result)
        assertEquals(2, result!!.size)
        // Left fragment should end before x=85, right fragment should start after x=115
        assertTrue(result[0].last().x < 90f)
        assertTrue(result[1].first().x > 110f)
        // Each fragment must have re-anchored monotonic timestamps starting at 0
        assertEquals(0L, result[0].first().elapsedTimeMillis)
        assertEquals(0L, result[1].first().elapsedTimeMillis)
    }

    @Test
    fun `eraser far from stroke returns null without modifying`() {
        val pts = horizontalLinePoints()
        val result = InkStrokeSplitter.splitStrokeByEraserSegment(
            points = pts,
            segStartX = 100f,
            segStartY = 300f,
            segEndX = 120f,
            segEndY = 320f,
            eraserRadius = 15f
        )
        assertNull(result)
    }

    @Test
    fun `eraser sweeping entire stroke returns empty fragment list`() {
        val pts = horizontalLinePoints()
        val result = InkStrokeSplitter.splitStrokeByEraserSegment(
            points = pts,
            segStartX = 0f,
            segStartY = 50f,
            segEndX = 200f,
            segEndY = 50f,
            eraserRadius = 20f
        )
        assertNotNull(result)
        assertTrue(result!!.isEmpty())
    }
}
