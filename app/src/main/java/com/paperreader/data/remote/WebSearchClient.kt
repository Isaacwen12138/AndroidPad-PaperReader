package com.paperreader.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

data class WebSearchHit(
    val title: String,
    val snippet: String,
    val url: String,
    val source: String
)

/**
 * 免 API Key 联网搜索客户端（供 AI 问答 Agent 的 web_search 工具调用）：
 * 并发聚合 DuckDuckGo + Wikipedia + OpenAlex 开放免费接口，无需任何 Key。
 */
@Singleton
class WebSearchClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    private val userAgent = "PaperReaderAI/1.3 (Android; Academic Research Assistant)"

    suspend fun search(query: String, maxResults: Int = 8): List<WebSearchHit> =
        withContext(Dispatchers.IO) {
            val cleanQuery = query.trim()
            if (cleanQuery.isBlank()) return@withContext emptyList()

            val hasCjk = cleanQuery.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }

            coroutineScope {
                val ddgHtmlTask = async { runCatching { searchDuckDuckGoHtml(cleanQuery) }.getOrDefault(emptyList()) }
                val ddgInstantTask = async { runCatching { searchDuckDuckGoInstant(cleanQuery) }.getOrDefault(emptyList()) }
                val wikiTask = async {
                    runCatching {
                        val lang = if (hasCjk) "zh" else "en"
                        searchWikipedia(cleanQuery, lang)
                    }.getOrDefault(emptyList())
                }
                val openAlexTask = async { runCatching { searchOpenAlexBrief(cleanQuery) }.getOrDefault(emptyList()) }

                val merged = buildList {
                    addAll(ddgInstantTask.await())
                    addAll(ddgHtmlTask.await())
                    addAll(wikiTask.await())
                    addAll(openAlexTask.await())
                }

                val seen = HashSet<String>()
                merged.filter { hit ->
                    val key = hit.title.lowercase().trim()
                    key.isNotEmpty() && seen.add(key)
                }.take(maxResults)
            }
        }

    private fun searchDuckDuckGoInstant(query: String): List<WebSearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
        val req = Request.Builder().url(url).header("User-Agent", userAgent).get().build()
        return okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(body).jsonObject
            val hits = mutableListOf<WebSearchHit>()

            val heading = root["Heading"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val abstractText = root["AbstractText"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val abstractUrl = root["AbstractURL"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (abstractText.isNotBlank()) {
                hits.add(
                    WebSearchHit(
                        title = heading.ifBlank { query },
                        snippet = abstractText.take(450),
                        url = abstractUrl,
                        source = "DuckDuckGo"
                    )
                )
            }

            val related = root["RelatedTopics"]?.jsonArray.orEmpty()
            for (el in related.take(4)) {
                val obj = el.jsonObject
                val text = obj["Text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val firstUrl = obj["FirstURL"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (text.isNotBlank()) {
                    hits.add(
                        WebSearchHit(
                            title = text.substringBefore(" - ").take(90),
                            snippet = text.take(300),
                            url = firstUrl,
                            source = "DuckDuckGo"
                        )
                    )
                }
            }
            hits
        }
    }

    private fun searchDuckDuckGoHtml(query: String): List<WebSearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://html.duckduckgo.com/html/?q=$encoded"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
            .get()
            .build()

        return okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val html = resp.body?.string().orEmpty()
            val titleRegex = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
            val snippetRegex = Regex("""<a[^>]*class="result__snippet"[^>]*>(.*?)</a>|<div[^>]*class="result__snippet"[^>]*>(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)

            val titles = titleRegex.findAll(html).toList()
            val snippets = snippetRegex.findAll(html).toList()

            titles.take(5).mapIndexedNotNull { idx, match ->
                val rawHref = match.groupValues[1]
                val cleanTitle = stripHtml(match.groupValues[2])
                val rawSnip = snippets.getOrNull(idx)?.let { m ->
                    m.groupValues[1].ifBlank { m.groupValues[2] }
                }.orEmpty()
                val cleanSnip = stripHtml(rawSnip)
                if (cleanTitle.isBlank()) return@mapIndexedNotNull null
                WebSearchHit(
                    title = cleanTitle.take(120),
                    snippet = cleanSnip.take(320),
                    url = rawHref,
                    source = "Web"
                )
            }
        }
    }

    private fun searchWikipedia(query: String, lang: String): List<WebSearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=3&format=json&utf8=1"
        val req = Request.Builder().url(url).header("User-Agent", userAgent).get().build()
        return okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(body).jsonObject
            val results = root["query"]?.jsonObject?.get("search")?.jsonArray.orEmpty()
            results.mapNotNull { el ->
                val obj = el.jsonObject
                val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val snippet = stripHtml(obj["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty())
                if (title.isBlank()) return@mapNotNull null
                val wikiUrl = "https://$lang.wikipedia.org/wiki/${URLEncoder.encode(title.replace(' ', '_'), "UTF-8")}"
                WebSearchHit(
                    title = title,
                    snippet = snippet.take(320),
                    url = wikiUrl,
                    source = "Wikipedia"
                )
            }
        }
    }

    private fun searchOpenAlexBrief(query: String): List<WebSearchHit> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.openalex.org/works?search=$encoded&per-page=3&select=title,publication_year,doi,primary_location"
        val req = Request.Builder().url(url).header("User-Agent", userAgent).get().build()
        return okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(body).jsonObject
            val results = root["results"]?.jsonArray.orEmpty()
            results.mapNotNull { el ->
                val obj = el.jsonObject
                val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (title.isBlank()) return@mapNotNull null
                val year = obj["publication_year"]?.jsonPrimitive?.intOrNull?.toString().orEmpty()
                val doi = obj["doi"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val venue = obj["primary_location"]?.jsonObject
                    ?.get("source")?.jsonObject
                    ?.get("display_name")?.jsonPrimitive?.contentOrNull.orEmpty()
                WebSearchHit(
                    title = title,
                    snippet = listOfNotNull(
                        venue.takeIf { it.isNotBlank() },
                        year.takeIf { it.isNotBlank() }?.let { "Year: $it" },
                        doi.takeIf { it.isNotBlank() }
                    ).joinToString(" · "),
                    url = doi,
                    source = "OpenAlex"
                )
            }
        }
    }

    private fun stripHtml(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
