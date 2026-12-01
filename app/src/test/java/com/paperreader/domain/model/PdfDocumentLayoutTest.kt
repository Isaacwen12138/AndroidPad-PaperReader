package com.paperreader.domain.model

import com.paperreader.ui.pdf.PdfPageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDocumentLayoutTest {

    @Test
    fun continuousVerticalScrollLayoutAndTargetScrollMath() {
        val layout = PdfDocumentLayout(
            pageCount = 5,
            pageSizes = mapOf(
                0 to PdfPageSize(600f, 900f),
                1 to PdfPageSize(600f, 900f),
                2 to PdfPageSize(600f, 900f)
            ),
            viewportWidthPx = 1048f,
            viewportHeightPx = 1200f,
            zoomScale = 1f,
            horizontalMarginPx = 24f,
            pageGapPx = 20f,
            verticalPaddingPx = 20f
        )

        assertEquals(1000f, layout.basePageWidth(), 1e-3f)
        assertEquals(1500f, layout.basePageHeight(0), 1e-3f)
        assertEquals(20f, layout.basePageTop(0), 1e-3f)
        assertEquals(20f + 1500f + 20f, layout.basePageTop(1), 1e-3f)
        assertTrue(layout.maxScrollY() > 4000f)

        val targetPage2 = layout.targetScrollYForPage(2, 0f)
        assertTrue(targetPage2 > layout.targetScrollYForPage(1, 0f))

        val (clampedX, clampedY) = layout.clampedScroll(500f, -100f)
        assertEquals(0f, clampedX, 1e-3f)
        assertEquals(0f, clampedY, 1e-3f)
    }
}
