package com.paperreader.data.remote

import com.paperreader.domain.model.OnlinePaperItem
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

enum class OnlineSearchSource(val label: String) {
    ALL("全部来源"),
    ARXIV("arXiv"),
    SCHOLAR("学术检索 (S2/CrossRef)")
}

@Singleton
class OnlinePaperClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    private val userAgent = "PaperReaderAI/1.2 (Android Tablet Academic Reader)"

    suspend fun searchPapers(
        query: String,
        source: OnlineSearchSource = OnlineSearchSource.ALL
    ): List<OnlinePaperItem> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()

        val arxivDeferred: Deferred<List<OnlinePaperItem>>? =
            if (source == OnlineSearchSource.ALL || source == OnlineSearchSource.ARXIV) {
                async { runCatching { searchArxiv(trimmed, 12) }.getOrDefault(emptyList()) }
            } else null

        val s2Deferred: Deferred<List<OnlinePaperItem>>? =
            if (source == OnlineSearchSource.ALL || source == OnlineSearchSource.SCHOLAR) {
                async { runCatching { searchSemanticScholar(trimmed, 10) }.getOrDefault(emptyList()) }
            } else null

        val arxivList = arxivDeferred?.await().orEmpty()
        var scholarList = s2Deferred?.await().orEmpty()

        // Fallback to CrossRef if Semantic Scholar rate-limited or returned empty
        if ((source == OnlineSearchSource.ALL || source == OnlineSearchSource.SCHOLAR) && scholarList.isEmpty()) {
            scholarList = runCatching { searchCrossRef(trimmed, 8) }.getOrDefault(emptyList())
        }

        deduplicateAndRank(arxivList + scholarList)
    }

    /**
     * 根据标题或 DOI/arXiv ID 自动联网匹配最佳论文元信息
     */
    suspend fun lookupBestMetadata(title: String, existingDoi: String = ""): OnlinePaperItem? =
        withContext(Dispatchers.IO) {
            val cleanDoi = existingDoi.trim()
            if (cleanDoi.startsWith("10.")) {
                runCatching { fetchCrossRefByDoi(cleanDoi) }.getOrNull()?.let { return@withContext it }
            }

            val arxivIdFromInput = extractArxivId(cleanDoi).ifBlank { extractArxivId(title) }
            if (arxivIdFromInput.isNotBlank()) {
                runCatching { searchArxiv(arxivIdFromInput, 3) }.getOrNull()?.firstOrNull()?.let {
                    return@withContext it
                }
            }

            val cleanTitle = title.replace('_', ' ').replace('-', ' ').trim()
            if (cleanTitle.isBlank()) return@withContext null

            val candidates = searchPapers(cleanTitle, OnlineSearchSource.ALL)
            if (candidates.isEmpty()) return@withContext null

            val normalizedTarget = normalizeTitleForCompare(cleanTitle)
            candidates.maxByOrNull { item ->
                val normCand = normalizeTitleForCompare(item.title)
                val overlap = tokenJaccard(normalizedTarget, normCand)
                val completenessBonus = (if (item.authors.isNotBlank()) 0.08 else 0.0) +
                    (if (item.year.isNotBlank()) 0.05 else 0.0) +
                    (if (item.venue.isNotBlank()) 0.05 else 0.0) +
                    (if (item.doi.isNotBlank() || item.arxivId.isNotBlank()) 0.04 else 0.0)
                overlap + completenessBonus
            }
        }

    suspend fun searchArxiv(query: String, maxResults: Int = 12): List<OnlinePaperItem> =
        withContext(Dispatchers.IO) {
            val arxivId = extractArxivId(query)
            val url = if (arxivId.isNotBlank() && query.trim().length <= 24) {
                "https://export.arxiv.org/api/query?id_list=${URLEncoder.encode(arxivId, "UTF-8")}"
            } else {
                val encoded = URLEncoder.encode(query.trim(), "UTF-8")
                "https://export.arxiv.org/api/query?search_query=all:$encoded&start=0&max_results=$maxResults&sortBy=relevance"
            }

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .get()
                .build()

            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("arXiv 查询失败 (HTTP ${resp.code})")
                val xml = resp.body?.string().orEmpty()
                ArxivAtomParser.parse(xml)
            }
        }

    suspend fun searchSemanticScholar(query: String, limit: Int = 10): List<OnlinePaperItem> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://api.semanticscholar.org/graph/v1/paper/search" +
                "?query=$encoded&limit=$limit" +
                "&fields=title,authors,year,venue,externalIds,abstract,openAccessPdf,url,citationCount"

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .get()
                .build()

            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Semantic Scholar 查询失败 (HTTP ${resp.code})")
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonObject
                val data = root["data"]?.jsonArray ?: return@use emptyList()

                data.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim() ?: return@mapNotNull null
                    val paperId = obj["paperId"]?.jsonPrimitive?.contentOrNull ?: title.hashCode().toString()
                    val authors = obj["authors"]?.jsonArray
                        ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.trim() }
                        ?.take(8)
                        ?.joinToString(", ")
                        .orEmpty()
                    val year = obj["year"]?.jsonPrimitive?.intOrNull?.toString().orEmpty()
                    val venue = obj["venue"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                    val externalIds = obj["externalIds"]?.jsonObject
                    val doi = externalIds?.get("DOI")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                    val arxivId = externalIds?.get("ArXiv")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                    val openPdf = obj["openAccessPdf"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull?.trim()
                    val resolvedPdf = when {
                        !openPdf.isNullOrBlank() -> openPdf
                        arxivId.isNotBlank() -> "https://arxiv.org/pdf/${arxivId}.pdf"
                        else -> null
                    }
                    val webUrl = obj["url"]?.jsonPrimitive?.contentOrNull
                        ?: if (arxivId.isNotBlank()) "https://arxiv.org/abs/$arxivId"
                        else "https://scholar.google.com/scholar?q=${URLEncoder.encode(title, "UTF-8")}"

                    OnlinePaperItem(
                        id = "s2_$paperId",
                        source = "Semantic Scholar",
                        title = title,
                        authors = authors,
                        year = year,
                        venue = venue.ifBlank { if (arxivId.isNotBlank()) "arXiv" else "" },
                        doi = doi,
                        arxivId = arxivId,
                        abstractText = obj["abstract"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
                        pdfUrl = resolvedPdf,
                        webUrl = webUrl,
                        citationCount = obj["citationCount"]?.jsonPrimitive?.intOrNull
                    )
                }
            }
        }

    suspend fun searchCrossRef(query: String, limit: Int = 8): List<OnlinePaperItem> =
        withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://api.crossref.org/works?query.bibliographic=$encoded&rows=$limit"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .get()
                .build()

            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("CrossRef 查询失败 (HTTP ${resp.code})")
                val body = resp.body?.string().orEmpty()
                val items = json.parseToJsonElement(body).jsonObject["message"]
                    ?.jsonObject?.get("items")?.jsonArray ?: return@use emptyList()
                items.mapNotNull { parseCrossRefItem(it.jsonObject) }
            }
        }

    private fun fetchCrossRefByDoi(doi: String): OnlinePaperItem? {
        val url = "https://api.crossref.org/works/${URLEncoder.encode(doi, "UTF-8")}"
        val req = Request.Builder().url(url).header("User-Agent", userAgent).get().build()
        return okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val msg = json.parseToJsonElement(resp.body?.string().orEmpty())
                .jsonObject["message"]?.jsonObject ?: return@use null
            parseCrossRefItem(msg)
        }
    }

    private fun parseCrossRefItem(obj: JsonObject): OnlinePaperItem? {
        val title = obj["title"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull?.trim()
            ?: return null
        val doi = obj["DOI"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val venue = obj["container-title"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val authors = obj["author"]?.jsonArray?.mapNotNull { a ->
            val ao = a.jsonObject
            val given = ao["given"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val family = ao["family"]?.jsonPrimitive?.contentOrNull.orEmpty()
            listOf(given, family).filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() }
        }?.take(8)?.joinToString(", ").orEmpty()

        val year = extractCrossRefYear(obj)
        val pdfLink = obj["link"]?.jsonArray?.firstOrNull { link ->
            val ct = link.jsonObject["content-type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            ct.contains("pdf", ignoreCase = true)
        }?.jsonObject?.get("URL")?.jsonPrimitive?.contentOrNull

        return OnlinePaperItem(
            id = "cr_${doi.ifBlank { title.hashCode().toString() }}",
            source = "CrossRef",
            title = title,
            authors = authors,
            year = year,
            venue = venue,
            doi = doi,
            arxivId = "",
            abstractText = "",
            pdfUrl = pdfLink,
            webUrl = if (doi.isNotBlank()) "https://doi.org/$doi"
            else "https://scholar.google.com/scholar?q=${URLEncoder.encode(title, "UTF-8")}",
            citationCount = obj["is-referenced-by-count"]?.jsonPrimitive?.intOrNull
        )
    }

    private fun extractCrossRefYear(obj: JsonObject): String {
        val keys = listOf("published-print", "published-online", "issued", "created")
        for (k in keys) {
            val year = obj[k]?.jsonObject?.get("date-parts")?.jsonArray
                ?.firstOrNull()?.jsonArray?.firstOrNull()?.jsonPrimitive?.intOrNull
            if (year != null) return year.toString()
        }
        return ""
    }

    /**
     * 下载远端 PDF 文件并校验 %PDF- 文件头，防止误保存网页重定向/付费墙 HTML
     */
    suspend fun downloadPdfToFile(pdfUrl: String, destFile: File) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(pdfUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "application/pdf,*/*")
            .get()
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("PDF 下载失败 (HTTP ${resp.code})")
            }
            val body = resp.body ?: throw IOException("PDF 响应体为空")
            destFile.parentFile?.mkdirs()
            body.byteStream().use { input ->
                val header = ByteArray(5)
                val readHead = input.read(header)
                if (readHead < 4 || String(header, 0, readHead, Charsets.US_ASCII).startsWith("%PDF").not()) {
                    throw IOException("该链接返回的不是有效 PDF（可能需要机构权限或跳转到网页下载）")
                }
                FileOutputStream(destFile).use { output ->
                    output.write(header, 0, readHead)
                    input.copyTo(output)
                }
            }
        }
    }

    private fun deduplicateAndRank(items: List<OnlinePaperItem>): List<OnlinePaperItem> {
        val seen = linkedMapOf<String, OnlinePaperItem>()
        for (item in items) {
            val key = item.arxivId.lowercase().ifBlank { normalizeTitleForCompare(item.title) }
            val existing = seen[key]
            if (existing == null) {
                seen[key] = item
            } else {
                // Merge best fields (keep PDF url + citation count + venue/DOI)
                seen[key] = existing.copy(
                    authors = existing.authors.ifBlank { item.authors },
                    year = existing.year.ifBlank { item.year },
                    venue = if (existing.venue.isBlank() || existing.venue.startsWith("arXiv")) {
                        item.venue.ifBlank { existing.venue }
                    } else existing.venue,
                    doi = existing.doi.ifBlank { item.doi },
                    arxivId = existing.arxivId.ifBlank { item.arxivId },
                    abstractText = existing.abstractText.ifBlank { item.abstractText },
                    pdfUrl = existing.pdfUrl ?: item.pdfUrl,
                    citationCount = existing.citationCount ?: item.citationCount
                )
            }
        }
        return seen.values.sortedByDescending { if (it.pdfUrl != null) 1 else 0 }
    }

    private fun normalizeTitleForCompare(title: String): String =
        title.lowercase().replace(Regex("[^a-z0-9\\u4e00-\\u9fa5]+"), " ").trim()

    private fun tokenJaccard(a: String, b: String): Double {
        val sa = a.split(" ").filter { it.length > 1 }.toSet()
        val sb = b.split(" ").filter { it.length > 1 }.toSet()
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        val inter = sa.intersect(sb).size.toDouble()
        val union = sa.union(sb).size.toDouble()
        return inter / union
    }

    private fun extractArxivId(text: String): String {
        val match = Regex("""\b(\d{4}\.\d{4,5}(?:v\d+)?)\b""").find(text)
        return match?.groupValues?.get(1).orEmpty()
    }
}

/**
 * 纯 Kotlin arXiv Atom XML 解析器（无 Android 依赖，便于单元测试）
 */
object ArxivAtomParser {
    private val entryRegex = Regex("""<entry>([\s\S]*?)</entry>""")
    private val idRegex = Regex("""<id>([\s\S]*?)</id>""")
    private val titleRegex = Regex("""<title>([\s\S]*?)</title>""")
    private val summaryRegex = Regex("""<summary>([\s\S]*?)</summary>""")
    private val publishedRegex = Regex("""<published>(\d{4})""")
    private val authorNameRegex = Regex("""<author>\s*<name>([\s\S]*?)</name>""")
    private val categoryRegex = Regex("""<arxiv:primary_category[^>]*term="([^"]+)"""")
    private val doiRegex = Regex("""<arxiv:doi[^>]*>([\s\S]*?)</arxiv:doi>""")

    fun parse(xml: String): List<OnlinePaperItem> {
        return entryRegex.findAll(xml).mapNotNull { match ->
            val block = match.groupValues[1]
            val rawId = idRegex.find(block)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            val arxivId = rawId.substringAfter("/abs/").substringBefore("?").trim()
            val title = cleanWhitespace(decodeXmlEntities(titleRegex.find(block)?.groupValues?.get(1).orEmpty()))
            if (title.isBlank()) return@mapNotNull null

            val authors = authorNameRegex.findAll(block)
                .map { cleanWhitespace(decodeXmlEntities(it.groupValues[1])) }
                .take(8)
                .joinToString(", ")
            val year = publishedRegex.find(block)?.groupValues?.get(1).orEmpty()
            val summary = cleanWhitespace(decodeXmlEntities(summaryRegex.find(block)?.groupValues?.get(1).orEmpty()))
            val category = categoryRegex.find(block)?.groupValues?.get(1).orEmpty()
            val doi = cleanWhitespace(decodeXmlEntities(doiRegex.find(block)?.groupValues?.get(1).orEmpty()))
            val cleanIdNoVer = arxivId.replace(Regex("v\\d+$"), "")
            val pdfUrl = "https://arxiv.org/pdf/$cleanIdNoVer.pdf"

            OnlinePaperItem(
                id = "arxiv_$arxivId",
                source = "arXiv",
                title = title,
                authors = authors,
                year = year,
                venue = if (category.isNotBlank()) "arXiv:$category" else "arXiv",
                doi = doi,
                arxivId = cleanIdNoVer,
                abstractText = summary,
                pdfUrl = pdfUrl,
                webUrl = "https://arxiv.org/abs/$cleanIdNoVer",
                citationCount = null
            )
        }.toList()
    }

    private fun cleanWhitespace(s: String): String = s.replace(Regex("\\s+"), " ").trim()

    private fun decodeXmlEntities(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}
