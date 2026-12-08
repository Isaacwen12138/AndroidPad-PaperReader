package com.paperreader.domain.model

data class LocalPdfMetadataHints(
    val embeddedTitle: String = "",
    val embeddedAuthor: String = "",
    val embeddedSubject: String = "",
    val page1Text: String = "",
    val page2Text: String = "",
    val extractedDoi: String = "",
    val extractedArxivId: String = "",
    val guessedTitle: String = ""
)

/**
 * 参照 Zotero "Retrieve Metadata for PDF" 的纯函数启发式提取器：
 * 1. 从 PDF 前两页原文与内嵌属性中提取标准 DOI（10.xxxx/...）
 * 2. 提取 arXiv 编号（arXiv:YYMM.NNNNN 或文件名中的 YYMM.NNNNN）
 * 3. 过滤会议页眉/版权行/邮箱/垃圾文件名，提取可信的论文主标题
 */
object PdfMetadataHeuristic {

    private val doiRegex = Regex(
        """(?i)(?:doi\s*[:：]?\s*|https?://(?:dx\.)?doi\.org/)?(10\.\d{4,9}/[^\s"<>\]\)）;,]+)"""
    )
    private val arxivExplicitRegex = Regex("""(?i)arXiv\s*[:：]\s*(\d{4}\.\d{4,5}(?:v\d+)?)""")
    private val arxivBareRegex = Regex("""\b(\d{4}\.\d{4,5})(?:v\d+)?\b""")

    private val garbageTitlePatterns = listOf(
        Regex("""(?i)^(untitled|document|paper|manuscript|article|draft|output|main|thesis|report)\d*$"""),
        Regex("""(?i)^microsoft\s+word\b.*"""),
        Regex("""(?i).*\.(pdf|docx?|tex|dvi|ps)$"""),
        Regex("""(?i)^\d{4}\.\d{4,5}(v\d+)?$"""),
        Regex("""(?i)^1-s2\.0-.*""")
    )

    private val headerNoisePatterns = listOf(
        Regex("""(?i)^arXiv\s*:.*"""),
        Regex("""(?i)^(preprint|published\s+as|accepted\s+at|proceedings\s+of|under\s+review|submitted\s+to|to\s+appear|conference\s+paper|workshop|journal\s+of|ieee\s+transactions|acm\s+transactions|nature\s*\||science\s*\||volume\s+\d+|vol\.\s*\d+|pp\.\s*\d+|copyright|©|\d{4}\s+ieee).*"""),
        Regex("""(?i)^(https?://|www\.|doi\s*:|issn|isbn).*"""),
        Regex("""^\s*\d+\s*$""")
    )

    fun extract(
        embeddedTitle: String?,
        embeddedAuthor: String?,
        embeddedSubject: String?,
        page1Text: String,
        page2Text: String,
        fallbackFilename: String,
        existingDoi: String = ""
    ): LocalPdfMetadataHints {
        val combinedText = listOf(existingDoi, embeddedSubject.orEmpty(), page1Text, page2Text)
            .filter { it.isNotBlank() }
            .joinToString("\n")

        val doi = extractDoi(combinedText)
        val arxivId = extractArxivId(combinedText).ifBlank { extractArxivId(fallbackFilename) }

        val cleanEmbeddedTitle = embeddedTitle.orEmpty().replace(Regex("\\s+"), " ").trim()
        val cleanEmbeddedAuthor = embeddedAuthor.orEmpty().replace(Regex("\\s+"), " ").trim()

        val validEmbeddedTitle = cleanEmbeddedTitle.takeIf { isPlausibleTitle(it) }.orEmpty()
        val page1Title = extractTitleFromPage1Text(page1Text)
        val cleanFilename = fallbackFilename
            .removeSuffix(".pdf")
            .removeSuffix(".PDF")
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        val validFilename = cleanFilename.takeIf { isPlausibleTitle(it) }.orEmpty()

        val guessedTitle = when {
            validEmbeddedTitle.length >= 12 -> validEmbeddedTitle
            page1Title.length >= 10 -> page1Title
            validEmbeddedTitle.isNotBlank() -> validEmbeddedTitle
            else -> validFilename
        }

        return LocalPdfMetadataHints(
            embeddedTitle = validEmbeddedTitle,
            embeddedAuthor = cleanEmbeddedAuthor,
            embeddedSubject = embeddedSubject.orEmpty().trim(),
            page1Text = page1Text,
            page2Text = page2Text,
            extractedDoi = doi,
            extractedArxivId = arxivId,
            guessedTitle = guessedTitle
        )
    }

    fun extractDoi(text: String): String {
        val match = doiRegex.find(text) ?: return ""
        return match.groupValues[1]
            .trimEnd('.', ',', ';', ')', ']', '}', '"', '\'')
            .trim()
    }

    fun extractArxivId(text: String): String {
        arxivExplicitRegex.find(text)?.let { m ->
            return m.groupValues[1].replace(Regex("v\\d+$"), "")
        }
        arxivBareRegex.find(text)?.let { m ->
            return m.groupValues[1]
        }
        return ""
    }

    fun isPlausibleTitle(candidate: String): Boolean {
        val t = candidate.trim()
        if (t.length < 6 || t.length > 260) return false
        if (garbageTitlePatterns.any { it.matches(t) }) return false
        val letterCount = t.count { it.isLetter() || it.code in 0x4E00..0x9FFF }
        return letterCount >= 5
    }

    fun extractTitleFromPage1Text(page1Text: String): String {
        if (page1Text.isBlank()) return ""
        val rawLines = page1Text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }

        val titleLines = mutableListOf<String>()
        for (line in rawLines.take(25)) {
            if (headerNoisePatterns.any { it.matches(line) }) continue
            if (line.contains("@") || line.contains("University", ignoreCase = true) && titleLines.isNotEmpty()) break
            if (line.equals("Abstract", ignoreCase = true) || line.startsWith("Abstract", ignoreCase = true)) break
            if (line.length < 4 && titleLines.isEmpty()) continue

            // Stop when we reach likely author lines after collecting title lines
            if (titleLines.isNotEmpty() && looksLikeAuthorLine(line)) break

            titleLines.add(line)
            val joined = titleLines.joinToString(" ")
            if (titleLines.size >= 3 || joined.length >= 130) break
        }
        val joined = titleLines.joinToString(" ").trim()
        return if (isPlausibleTitle(joined)) joined else ""
    }

    private fun looksLikeAuthorLine(line: String): Boolean {
        val commaCount = line.count { it == ',' }
        if (commaCount >= 2) return true
        if (commaCount == 1) {
            val parts = line.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val allLookLikeNames = parts.size == 2 && parts.all { p ->
                val words = p.split(Regex("\\s+")).filter { it.isNotEmpty() }
                words.size in 2..3 && words.all { w -> w.first().isUpperCase() }
            }
            if (allLookLikeNames) return true
        }
        if (line.contains("*") || line.contains("†") || line.contains("‡")) return true
        if (Regex("""\b(Department|Institute|Laboratory|School|Google|Meta|Microsoft|OpenAI|DeepMind)\b""", RegexOption.IGNORE_CASE).containsMatchIn(line)) {
            return true
        }
        return false
    }
}
