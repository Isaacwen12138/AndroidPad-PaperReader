package com.paperreader.data.remote

import android.content.Context
import com.paperreader.data.local.BlockType
import com.paperreader.data.local.PaperBlockEntity
import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.domain.model.SettingsConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

data class MinerUParseResult(
    val batchId: String,
    val blocks: List<PaperBlockEntity>
)

@Singleton
class MinerUClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    /**
     * 完整执行 MinerU v4 异步解析管线：
     * 1. POST /api/v4/file-urls/batch 申请预签名上传 URL 与 batch_id
     * 2. PUT 原始 PDF 字节流至预签名 URL（不附带 Content-Type 以避免 OSS 签名冲突）
     * 3. 轮询 GET /api/v4/extract-results/batch/{batch_id}
     * 4. 下载 full_zip_url，解压 content_list.json 与提取出的图片至应用私有目录
     */
    suspend fun parsePdf(
        docHash: String,
        pdfFile: File,
        settings: SettingsConfig,
        onTaskCreated: suspend (String) -> Unit = {}
    ): MinerUParseResult = withContext(Dispatchers.IO) {
        require(settings.isMinerUConfigured) { "请先在设置页配置 MinerU API Endpoint 与 Token" }

        val baseUrl = settings.mineruBaseUrl.trimEnd('/')
        val token = settings.mineruToken.trim()

        // Step 1: Request pre-signed upload URL
        val requestBodyJson = buildJsonObject {
            put("enable_formula", JsonPrimitive(true))
            put("enable_table", JsonPrimitive(true))
            put("model_version", JsonPrimitive(settings.mineruModelVersion.ifBlank { "vlm" }))
            put(
                "files",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("name", JsonPrimitive(pdfFile.name.ifBlank { "$docHash.pdf" }))
                            put("data_id", JsonPrimitive(docHash.take(32)))
                        }
                    )
                }
            )
        }.toString()

        val batchReq = Request.Builder()
            .url("$baseUrl/api/v4/file-urls/batch")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(requestBodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val (batchId, uploadUrl) = okHttpClient.newCall(batchReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("MinerU 申请上传链接失败 (${resp.code}): $bodyStr")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            if (code != 0) {
                throw IOException("MinerU 返回错误 ($code): ${root["msg"]?.jsonPrimitive?.contentOrNull}")
            }
            val data = root["data"]?.jsonObject ?: throw IOException("MinerU 响应缺少 data 字段")
            val id = data["batch_id"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("MinerU 响应缺少 batch_id")
            val urls = data["file_urls"]?.jsonArray
            val url = urls?.firstOrNull()?.jsonPrimitive?.contentOrNull
                ?: throw IOException("MinerU 响应缺少 file_urls")
            id to url
        }

        onTaskCreated(batchId)

        // Step 2: Upload raw PDF bytes via PUT without custom Content-Type header
        val rawBody = object : RequestBody() {
            override fun contentType() = null
            override fun contentLength(): Long = pdfFile.length()
            override fun writeTo(sink: BufferedSink) {
                pdfFile.source().use { source -> sink.writeAll(source) }
            }
        }
        val putReq = Request.Builder()
            .url(uploadUrl)
            .put(rawBody)
            .build()

        okHttpClient.newCall(putReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("PDF 上传至 MinerU 存储失败 (${resp.code}): ${resp.body?.string()}")
            }
        }

        // Step 3 & 4: Poll batch status and download result
        pollAndDownloadBatch(docHash = docHash, batchId = batchId, settings = settings)
    }

    /**
     * 断点续传：继续轮询已创建的 batchId 并在完成后下载解压，避免暂停后重复上传 PDF。
     */
    suspend fun pollAndDownloadBatch(
        docHash: String,
        batchId: String,
        settings: SettingsConfig
    ): MinerUParseResult = withContext(Dispatchers.IO) {
        require(settings.isMinerUConfigured) { "请先在设置页配置 MinerU API Endpoint 与 Token" }
        val baseUrl = settings.mineruBaseUrl.trimEnd('/')
        val token = settings.mineruToken.trim()

        var fullZipUrl: String? = null
        val maxAttempts = 180 // up to ~9 minutes at 3s interval
        for (attempt in 0 until maxAttempts) {
            if (attempt > 0) delay(3000L)
            val pollReq = Request.Builder()
                .url("$baseUrl/api/v4/extract-results/batch/$batchId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            val pollState = okHttpClient.newCall(pollReq).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("MinerU 轮询状态失败 (${resp.code}): $bodyStr")
                }
                val root = json.parseToJsonElement(bodyStr).jsonObject
                val data = root["data"]?.jsonObject ?: return@use null
                val results = data["extract_result"]?.jsonArray ?: return@use null
                results.firstOrNull()?.jsonObject
            } ?: continue

            val state = pollState["state"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            when (state) {
                "done" -> {
                    fullZipUrl = pollState["full_zip_url"]?.jsonPrimitive?.contentOrNull
                    break
                }
                "failed" -> {
                    val errMsg = pollState["err_msg"]?.jsonPrimitive?.contentOrNull ?: "未知解析错误"
                    throw IOException("MinerU 解析失败: $errMsg")
                }
                else -> Unit // waiting-file, pending, running, converting
            }
        }

        val zipUrl = fullZipUrl ?: throw IOException("MinerU 解析超时，未获取到结果压缩包")

        // Step 4: Download ZIP & extract JSON + images
        val paperDir = File(context.filesDir, "papers/$docHash").apply { mkdirs() }
        val imagesDir = File(paperDir, "images").apply { mkdirs() }
        val zipFile = File(paperDir, "mineru_result.zip")

        val downloadReq = Request.Builder().url(zipUrl).get().build()
        okHttpClient.newCall(downloadReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("下载 MinerU 解析结果 ZIP 失败 (${resp.code})")
            }
            resp.body?.byteStream()?.use { input ->
                FileOutputStream(zipFile).use { output -> input.copyTo(output) }
            } ?: throw IOException("MinerU ZIP 响应体为空")
        }

        var contentListJsonText: String? = null
        var fallbackJsonText: String? = null

        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val entryName = entry.name.replace('\\', '/')
                    val lower = entryName.lowercase()
                    when {
                        lower.endsWith("_content_list.json") || lower.endsWith("content_list.json") -> {
                            contentListJsonText = zis.readBytes().toString(Charsets.UTF_8)
                        }
                        lower.endsWith(".json") && !lower.contains("layout") && fallbackJsonText == null -> {
                            fallbackJsonText = zis.readBytes().toString(Charsets.UTF_8)
                        }
                        lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") -> {
                            val fileName = entryName.substringAfterLast('/')
                            if (fileName.isNotBlank()) {
                                File(imagesDir, fileName).writeBytes(zis.readBytes())
                            }
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        zipFile.delete()

        val targetJson = contentListJsonText ?: fallbackJsonText
            ?: throw IOException("MinerU 结果包中未找到 content_list.json")

        val blocks = MinerUContentParser.parseContentListJson(
            docHash = docHash,
            jsonText = targetJson,
            imageUrlPrefix = "https://appassets.androidplatform.net/papers/$docHash/images/"
        )

        MinerUParseResult(batchId = batchId, blocks = blocks)
    }
}

/**
 * 纯函数 MinerU JSON 解析器（便于独立单元测试）
 */
object MinerUContentParser {

    private val parserJson = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseContentListJson(
        docHash: String,
        jsonText: String,
        imageUrlPrefix: String = ""
    ): List<PaperBlockEntity> {
        val rootElement = parserJson.parseToJsonElement(jsonText)
        val array: JsonArray = when (rootElement) {
            is JsonArray -> rootElement
            is JsonObject -> rootElement["content_list"]?.jsonArray
                ?: rootElement["blocks"]?.jsonArray
                ?: return emptyList()
            else -> return emptyList()
        }

        val pageCounters = mutableMapOf<Int, Int>()
        val result = mutableListOf<PaperBlockEntity>()

        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val pageIdx = obj["page_idx"]?.jsonPrimitive?.intOrNull ?: 0
            val rawType = obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
            val textLevel = obj["text_level"]?.jsonPrimitive?.intOrNull ?: 0

            val normalizedType = when {
                rawType == "title" || textLevel > 0 -> BlockType.TITLE
                rawType == "equation" || rawType == "interline_equation" -> BlockType.EQUATION
                rawType == "table" -> BlockType.TABLE
                rawType == "image" || rawType == "figure" -> BlockType.IMAGE
                else -> BlockType.TEXT
            }

            val rawContent = extractContent(obj, normalizedType, imageUrlPrefix)
            if (rawContent.isBlank()) continue

            val bboxCoords = obj["bbox"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull }.orEmpty()
            val bbox = NormalizedBBox.fromMinerU1000(bboxCoords)

            val orderIdx = pageCounters.getOrDefault(pageIdx, 0)
            pageCounters[pageIdx] = orderIdx + 1

            result.add(
                PaperBlockEntity(
                    blockId = "${docHash}_${pageIdx}_${orderIdx}",
                    docHash = docHash,
                    pageIdx = pageIdx,
                    orderIdx = orderIdx,
                    type = normalizedType,
                    bboxJson = bbox.toJsonArrayString(),
                    rawContent = rawContent,
                    translatedContent = null
                )
            )
        }
        return result
    }

    private fun extractContent(
        obj: JsonObject,
        normalizedType: String,
        imageUrlPrefix: String
    ): String {
        return when (normalizedType) {
            BlockType.EQUATION -> {
                val text = obj["text"]?.jsonPrimitive?.contentOrNull
                    ?: obj["latex"]?.jsonPrimitive?.contentOrNull
                    ?: ""
                val trimmed = text.trim()
                if (trimmed.isEmpty()) "" else if (trimmed.startsWith("$$")) trimmed else "$$\n$trimmed\n$$"
            }
            BlockType.TABLE -> {
                val caption = joinCaption(obj["table_caption"])
                val body = obj["table_body"]?.jsonPrimitive?.contentOrNull
                    ?: obj["text"]?.jsonPrimitive?.contentOrNull
                    ?: ""
                val footnote = joinCaption(obj["table_footnote"])
                listOf(caption, body, footnote).filter { it.isNotBlank() }.joinToString("\n\n")
            }
            BlockType.IMAGE -> {
                val imgPath = obj["img_path"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val fileName = imgPath.replace('\\', '/').substringAfterLast('/')
                val caption = joinCaption(obj["image_caption"])
                val mdImage = if (fileName.isNotBlank()) {
                    "![${caption.ifBlank { "Figure" }}](${imageUrlPrefix}$fileName)"
                } else {
                    ""
                }
                listOf(mdImage, caption).filter { it.isNotBlank() }.joinToString("\n\n")
            }
            BlockType.TITLE -> {
                val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val level = (obj["text_level"]?.jsonPrimitive?.intOrNull ?: 2).coerceIn(1, 4)
                if (text.isBlank()) "" else "${"#".repeat(level)} $text"
            }
            else -> {
                obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            }
        }
    }

    private fun joinCaption(element: kotlinx.serialization.json.JsonElement?): String {
        if (element == null) return ""
        return when (element) {
            is JsonArray -> element.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            is JsonPrimitive -> element.contentOrNull.orEmpty().trim()
            else -> ""
        }
    }
}
