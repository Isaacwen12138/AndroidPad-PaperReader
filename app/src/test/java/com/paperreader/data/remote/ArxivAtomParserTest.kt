package com.paperreader.data.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class ArxivAtomParserTest {

    @Test
    fun parsesArxivAtomEntryWithPdfUrlAndMetadata() {
        val sampleXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:arxiv="http://arxiv.org/schemas/atom">
              <entry>
                <id>http://arxiv.org/abs/1706.03762v7</id>
                <published>2017-06-12T17:57:34Z</published>
                <title>Attention Is All
                  You Need</title>
                <summary>The dominant sequence transduction models are based on complex recurrent or convolutional neural networks.</summary>
                <author><name>Ashish Vaswani</name></author>
                <author><name>Noam Shazeer</name></author>
                <arxiv:primary_category term="cs.CL" scheme="http://arxiv.org/schemas/atom"/>
              </entry>
            </feed>
        """.trimIndent()

        val items = ArxivAtomParser.parse(sampleXml)
        assertEquals(1, items.size)
        val item = items.first()
        assertEquals("Attention Is All You Need", item.title)
        assertEquals("Ashish Vaswani, Noam Shazeer", item.authors)
        assertEquals("2017", item.year)
        assertEquals("arXiv:cs.CL", item.venue)
        assertEquals("1706.03762", item.arxivId)
        assertEquals("https://arxiv.org/pdf/1706.03762.pdf", item.pdfUrl)
    }
}
