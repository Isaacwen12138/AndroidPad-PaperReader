package com.paperreader.data.remote

import com.paperreader.data.local.BlockType
import com.paperreader.domain.model.NormalizedBBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MinerUContentParserTest {

    @Test
    fun parsesStructuredBlocksAndNormalizesBBox() {
        val sampleJson = """
            [
              {
                "type": "text",
                "text_level": 1,
                "text": "Attention Is All You Need",
                "bbox": [100, 50, 900, 120],
                "page_idx": 0
              },
              {
                "type": "text",
                "text": "The dominant sequence transduction models are based on complex recurrent networks.",
                "bbox": [100, 150, 900, 260],
                "page_idx": 0
              },
              {
                "type": "equation",
                "text": "\\mathrm{Attention}(Q,K,V)=\\mathrm{softmax}\\left(\\frac{QK^T}{\\sqrt{d_k}}\\right)V",
                "bbox": [150, 300, 850, 380],
                "page_idx": 0
              },
              {
                "type": "image",
                "img_path": "images/fig1.png",
                "image_caption": ["Figure 1: Transformer architecture."],
                "bbox": [200, 400, 800, 750],
                "page_idx": 1
              }
            ]
        """.trimIndent()

        val blocks = MinerUContentParser.parseContentListJson(
            docHash = "abc123",
            jsonText = sampleJson,
            imageUrlPrefix = "https://appassets.androidplatform.net/papers/abc123/images/"
        )

        assertEquals(4, blocks.size)
        assertEquals("abc123_0_0", blocks[0].blockId)
        assertEquals(BlockType.TITLE, blocks[0].type)
        assertEquals("# Attention Is All You Need", blocks[0].rawContent)

        assertEquals(BlockType.TEXT, blocks[1].type)
        assertEquals(BlockType.EQUATION, blocks[2].type)
        assertTrue(blocks[2].rawContent.startsWith("$$"))

        assertEquals(BlockType.IMAGE, blocks[3].type)
        assertEquals(1, blocks[3].pageIdx)
        assertEquals("abc123_1_0", blocks[3].blockId)
        assertTrue(blocks[3].rawContent.contains("https://appassets.androidplatform.net/papers/abc123/images/fig1.png"))

        val bbox0 = NormalizedBBox.parseJson(blocks[0].bboxJson)
        assertNotNull(bbox0)
        assertEquals(0.1f, bbox0!!.x0, 1e-5f)
        assertEquals(0.05f, bbox0.y0, 1e-5f)
        assertEquals(0.9f, bbox0.x1, 1e-5f)
        assertEquals(0.12f, bbox0.y1, 1e-5f)
    }
}
