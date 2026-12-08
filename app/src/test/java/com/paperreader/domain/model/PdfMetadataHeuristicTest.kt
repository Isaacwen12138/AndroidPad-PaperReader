package com.paperreader.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PdfMetadataHeuristicTest {

    @Test
    fun extractsDoiAndTitleFromPage1IgnoringGarbageFilename() {
        val page1 = """
            Published as a conference paper at ICLR 2024
            DOI: 10.1038/s41586-024-07487-w.
            Deep Residual Learning for Image Recognition
            Kaiming He, Xiangyu Zhang, Shaoqing Ren, Jian Sun
            Microsoft Research
            Abstract
            Deeper neural networks are more difficult to train.
        """.trimIndent()

        val hints = PdfMetadataHeuristic.extract(
            embeddedTitle = "Microsoft Word - paper1.docx",
            embeddedAuthor = "Kaiming He",
            embeddedSubject = null,
            page1Text = page1,
            page2Text = "",
            fallbackFilename = "paper1.pdf"
        )

        assertEquals("10.1038/s41586-024-07487-w", hints.extractedDoi)
        assertEquals("Deep Residual Learning for Image Recognition", hints.guessedTitle)
        assertFalse(PdfMetadataHeuristic.isPlausibleTitle("1-s2.0-S0140673624001234-main.pdf"))
    }

    @Test
    fun extractsArxivIdFromStampOrFilename() {
        val hints = PdfMetadataHeuristic.extract(
            embeddedTitle = "",
            embeddedAuthor = "",
            embeddedSubject = "",
            page1Text = "arXiv:2312.00752v2 [cs.LG] 1 Dec 2023\nMamba: Linear-Time Sequence Modeling with Selective State Spaces\nAlbert Gu, Tri Dao",
            page2Text = "",
            fallbackFilename = "2312.00752.pdf"
        )

        assertEquals("2312.00752", hints.extractedArxivId)
        assertEquals("Mamba: Linear-Time Sequence Modeling with Selective State Spaces", hints.guessedTitle)
    }
}
