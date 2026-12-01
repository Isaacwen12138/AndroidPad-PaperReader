package com.paperreader.domain.ink

import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.domain.model.NormalizedStrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InkCoordinateAndSerializationTest {

    @Test
    fun screenToNormalizedRoundTripAcrossZoomLevels() {
        val pageLeft1x = 120f
        val pageTop1x = 40f
        val pageW1x = 700f
        val pageH1x = 990f

        val originalScreenX = 365f
        val originalScreenY = 535f

        val (nx, ny) = InkCoordinateMapper.screenToNormalized(
            screenX = originalScreenX,
            screenY = originalScreenY,
            pageLeft = pageLeft1x,
            pageTop = pageTop1x,
            pageDisplayWidth = pageW1x,
            pageDisplayHeight = pageH1x
        )

        // Verify exact round trip at 100%
        val (backX1x, backY1x) = InkCoordinateMapper.normalizedToScreen(
            nx, ny, pageLeft1x, pageTop1x, pageW1x, pageH1x
        )
        assertEquals(originalScreenX, backX1x, 1e-3f)
        assertEquals(originalScreenY, backY1x, 1e-3f)

        // Verify exact relative position at 200% zoom with arbitrary pan
        val pageLeft2x = -230f
        val pageTop2x = -180f
        val pageW2x = pageW1x * 2f
        val pageH2x = pageH1x * 2f
        val (sx2x, sy2x) = InkCoordinateMapper.normalizedToScreen(
            nx, ny, pageLeft2x, pageTop2x, pageW2x, pageH2x
        )
        val (nxAfterZoom, nyAfterZoom) = InkCoordinateMapper.screenToNormalized(
            sx2x, sy2x, pageLeft2x, pageTop2x, pageW2x, pageH2x
        )
        assertEquals(nx, nxAfterZoom, 1e-5f)
        assertEquals(ny, nyAfterZoom, 1e-5f)
    }

    @Test
    fun normalizedToInkSpacePreservesAspectRatio() {
        val aspect = 842f / 595f
        val (inkX, inkY) = InkCoordinateMapper.normalizedToInkSpace(0.25f, 0.75f, aspect)
        val (nx, ny) = InkCoordinateMapper.inkSpaceToNormalized(inkX, inkY, aspect)
        assertEquals(0.25f, nx, 1e-5f)
        assertEquals(0.75f, ny, 1e-5f)
    }

    @Test
    fun binaryStrokeSerializationRoundTrip() {
        val points = listOf(
            NormalizedStrokePoint(0.12f, 0.34f, 0.55f, 0.2f, 1.1f, 0L),
            NormalizedStrokePoint(0.15f, 0.36f, 0.72f, 0.22f, 1.12f, 12L),
            NormalizedStrokePoint(0.21f, 0.40f, 0.61f, 0.18f, 1.05f, 28L)
        )
        val bytes = InkStrokeSerializer.serializePoints(points)
        val restored = InkStrokeSerializer.deserializePoints(bytes)

        assertEquals(points.size, restored.size)
        for (i in points.indices) {
            assertEquals(points[i].x, restored[i].x, 1e-6f)
            assertEquals(points[i].y, restored[i].y, 1e-6f)
            assertEquals(points[i].pressure, restored[i].pressure, 1e-6f)
            assertEquals(points[i].tiltRadians, restored[i].tiltRadians, 1e-6f)
            assertEquals(points[i].orientationRadians, restored[i].orientationRadians, 1e-6f)
            assertEquals(points[i].elapsedTimeMillis, restored[i].elapsedTimeMillis)
        }
    }

    @Test
    fun lassoPolygonMapsToNormalizedBBox() {
        val polygon = listOf(
            200f to 300f,
            400f to 310f,
            390f to 500f,
            210f to 490f
        )
        val bbox = InkCoordinateMapper.screenPolygonToNormalizedBBox(
            screenPoints = polygon,
            pageLeft = 100f,
            pageTop = 100f,
            pageDisplayWidth = 500f,
            pageDisplayHeight = 1000f
        )
        assertNotNull(bbox)
        assertEquals(0.2f, bbox!!.x0, 1e-4f)
        assertEquals(0.2f, bbox.y0, 1e-4f)
        assertEquals(0.6f, bbox.x1, 1e-4f)
        assertEquals(0.4f, bbox.y1, 1e-4f)
    }

    @Test
    fun normalizedBBoxHitTestAndMinerU1000Normalization() {
        val bbox = NormalizedBBox.fromMinerU1000(listOf(100f, 200f, 500f, 400f))
        assertEquals(0.1f, bbox.x0, 1e-5f)
        assertEquals(0.2f, bbox.y0, 1e-5f)
        assertEquals(0.5f, bbox.x1, 1e-5f)
        assertEquals(0.4f, bbox.y1, 1e-5f)
        assertTrue(bbox.contains(0.3f, 0.3f))
        assertFalse(bbox.contains(0.8f, 0.8f))
    }
}
