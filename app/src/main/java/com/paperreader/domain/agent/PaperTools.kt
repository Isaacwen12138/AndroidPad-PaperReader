package com.paperreader.domain.agent

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import com.paperreader.data.local.DocumentDao
import com.paperreader.data.local.PaperBlockDao
import com.paperreader.data.local.searchFullText
import com.paperreader.data.remote.WebSearchClient
import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.ui.pdf.PdfPageRenderer
import dagger.hilt.android.qualifiers.ApplicationContext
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class ToolExecutionOutput(
    val textResult: String,
    val referencedBlockIds: List<String> = emptyList(),
    val base64ImageDataUri: String? = null
)

/**
 * 6 个端侧/联网 Tool 实现：
 * 1. get_outline()
 * 2. search_blocks(query)
 * 3. read_page_blocks(start_page, end_page)  -- 单次强制最多读取 3 页
 * 4. get_reference(ref_id)
 * 5. render_region_image(page_idx, bbox)
 * 6. web_search(query)  -- 免费免 Key 联网检索背景知识与外部文献
 */
@Singleton
class PaperTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val documentDao: DocumentDao,
    private val paperBlockDao: PaperBlockDao,
    private val pdfPageRenderer: PdfPageRenderer,
    private val webSearchClient: WebSearchClient,
    private val json: Json
) {

    fun buildOpenAiToolSchemas(): JsonArray = buildJsonArray {
        add(
            toolDef(
                name = "get_outline",
                description = "获取当前论文的标题、总页数及章节大纲（每个标题附带 1-based 页码与 blockId）。",
                properties = buildJsonObject {},
                required = emptyList()
            )
        )
        add(
            toolDef(
                name = "search_blocks",
                description = "使用本地 FTS5 全文检索在论文所有块中搜索关键词或短语，返回匹配段落、页码与 blockId。",
                properties = buildJsonObject {
                    put(
                        "query",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("检索关键词或短语，建议使用英文学术术语或数字"))
                        }
                    )
                },
                required = listOf("query")
            )
        )
        add(
            toolDef(
                name = "read_page_blocks",
                description = "读取指定页码范围内的结构化段落内容（页码为 1-based，单次调用最多读取 3 页）。",
                properties = buildJsonObject {
                    put(
                        "start_page",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("起始页码（从 1 开始）"))
                        }
                    )
                    put(
                        "end_page",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("结束页码（从 1 开始，最多与 start_page 相差 2）"))
                        }
                    )
                },
                required = listOf("start_page", "end_page")
            )
        )
        add(
            toolDef(
                name = "get_reference",
                description = "根据参考文献编号或作者关键词查找论文末尾 References 中的对应条目（如 ref_id='12'）。",
                properties = buildJsonObject {
                    put(
                        "ref_id",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("参考文献编号（如 '12' 或 '[12]'）或作者名"))
                        }
                    )
                },
                required = listOf("ref_id")
            )
        )
        add(
            toolDef(
                name = "render_region_image",
                description = "裁切论文某一页指定归一化坐标区域的清晰图片，用于观察图表、公式或版面细节。",
                properties = buildJsonObject {
                    put(
                        "page_idx",
                        buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("页码（0-based 索引）"))
                        }
                    )
                    put(
                        "bbox",
                        buildJsonObject {
                            put("type", JsonPrimitive("array"))
                            put("description", JsonPrimitive("[x0, y0, x1, y1] 归一化坐标（0~1）"))
                            put("items", buildJsonObject { put("type", JsonPrimitive("number")) })
                        }
                    )
                },
                required = listOf("page_idx", "bbox")
            )
        )
        add(
            toolDef(
                name = "web_search",
                description = "联网搜索论文之外的学术背景知识、术语定义、前置方法、数据集说明或最新相关文献（免费免 Key 接口）。",
                properties = buildJsonObject {
                    put(
                        "query",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("联网搜索关键词，英文学术术语或中英文短语均可"))
                        }
                    )
                },
                required = listOf("query")
            )
        )
    }

    fun humanStatusFor(toolName: String, argumentsJson: String): String {
        val args = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
        return when (toolName) {
            "get_outline" -> "正在获取论文目录结构…"
            "search_blocks" -> {
                val q = args?.get("query")?.jsonPrimitive?.contentOrNull.orEmpty()
                "正在检索关键词「$q」…"
            }
            "read_page_blocks" -> {
                val s = args?.get("start_page")?.jsonPrimitive?.intOrNull ?: 1
                val e = args?.get("end_page")?.jsonPrimitive?.intOrNull ?: s
                "正在读取第 $s–$e 页内容…"
            }
            "get_reference" -> {
                val refId = args?.get("ref_id")?.jsonPrimitive?.contentOrNull.orEmpty()
                "正在查找参考文献 [$refId]…"
            }
            "render_region_image" -> {
                val p = (args?.get("page_idx")?.jsonPrimitive?.intOrNull ?: 0) + 1
                "正在截取第 $p 页区域图像…"
            }
            "web_search" -> {
                val q = args?.get("query")?.jsonPrimitive?.contentOrNull.orEmpty()
                "正在联网搜索「$q」…"
            }
            else -> "正在执行本地工具 $toolName…"
        }
    }

    suspend fun execute(
        docHash: String,
        toolName: String,
        argumentsJson: String
    ): ToolExecutionOutput {
        val args = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }
            .getOrElse { buildJsonObject {} }

        return when (toolName) {
            "get_outline" -> execGetOutline(docHash)
            "search_blocks" -> execSearchBlocks(
                docHash = docHash,
                query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
            "read_page_blocks" -> {
                val startPage = args["start_page"]?.jsonPrimitive?.intOrNull ?: 1
                val endPage = args["end_page"]?.jsonPrimitive?.intOrNull ?: startPage
                execReadPageBlocks(docHash, startPage, endPage)
            }
            "get_reference" -> execGetReference(
                docHash = docHash,
                refId = args["ref_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
            "render_region_image" -> {
                val pageIdx = args["page_idx"]?.jsonPrimitive?.intOrNull ?: 0
                val coords = args["bbox"]?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull }.orEmpty()
                val bbox = if (coords.size >= 4) NormalizedBBox.fromMinerU1000(coords)
                else NormalizedBBox(0f, 0f, 1f, 1f)
                execRenderRegionImage(docHash, pageIdx, bbox)
            }
            "web_search" -> execWebSearch(
                query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
            else -> ToolExecutionOutput("未知工具: $toolName")
        }
    }

    private suspend fun execGetOutline(docHash: String): ToolExecutionOutput {
        val doc = documentDao.getByHash(docHash)
        val titles = paperBlockDao.getTitleBlocks(docHash)
        if (titles.isEmpty()) {
            val totalBlocks = paperBlockDao.countForDoc(docHash)
            return ToolExecutionOutput(
                textResult = "文档: ${doc?.title ?: docHash}，共 ${doc?.pageCount ?: 0} 页。" +
                    if (totalBlocks == 0) "（MinerU 尚未解析完成，暂无结构化大纲）"
                    else "（未检测到显式标题块，可调用 read_page_blocks(1, 3) 浏览前几页）"
            )
        }
        val sb = StringBuilder()
        sb.appendLine("论文标题: ${doc?.title ?: ""}（共 ${doc?.pageCount ?: 0} 页）")
        sb.appendLine("章节大纲：")
        for (block in titles.take(40)) {
            sb.appendLine("- [Page ${block.pageIdx + 1}] (blockId=${block.blockId}) ${block.rawContent.replace("\n", " ")}")
        }
        return ToolExecutionOutput(
            textResult = sb.toString(),
            referencedBlockIds = titles.take(10).map { it.blockId }
        )
    }

    private suspend fun execSearchBlocks(docHash: String, query: String): ToolExecutionOutput {
        if (query.isBlank()) return ToolExecutionOutput("检索关键词为空")
        val hits = paperBlockDao.searchFullText(docHash, query, limit = 10)
        if (hits.isEmpty()) {
            return ToolExecutionOutput("未在论文中找到与「$query」直接匹配的段落，可尝试换英文同义词或调用 read_page_blocks。")
        }
        val sb = StringBuilder()
        sb.appendLine("检索「$query」共命中 ${hits.size} 个块：")
        for (block in hits) {
            sb.appendLine(
                "[Page ${block.pageIdx + 1}] (blockId=${block.blockId}, type=${block.type}, bbox=${block.bboxJson}):\n" +
                    block.rawContent.take(600)
            )
            sb.appendLine("---")
        }
        return ToolExecutionOutput(
            textResult = sb.toString(),
            referencedBlockIds = hits.map { it.blockId }
        )
    }

    private suspend fun execReadPageBlocks(
        docHash: String,
        startPage1Based: Int,
        endPage1Based: Int
    ): ToolExecutionOutput {
        val doc = documentDao.getByHash(docHash)
        val maxPage = (doc?.pageCount ?: 1).coerceAtLeast(1)
        val clampedStart = startPage1Based.coerceIn(1, maxPage)
        // 强制单次最多读取 3 页
        val clampedEnd = endPage1Based.coerceIn(clampedStart, minOf(clampedStart + 2, maxPage))

        val blocks = paperBlockDao.getBlocksInPageRange(
            docHash = docHash,
            startPage = clampedStart - 1,
            endPage = clampedEnd - 1
        )
        if (blocks.isEmpty()) {
            return ToolExecutionOutput("第 $clampedStart–$clampedEnd 页暂无结构化解析内容（可能尚未完成 MinerU 解析）。")
        }
        val sb = StringBuilder()
        sb.appendLine("第 $clampedStart–$clampedEnd 页内容（单次上限 3 页）：")
        for (block in blocks) {
            sb.appendLine("[Page ${block.pageIdx + 1}] (blockId=${block.blockId}, type=${block.type}, bbox=${block.bboxJson})")
            sb.appendLine(block.rawContent.take(900))
            sb.appendLine()
        }
        return ToolExecutionOutput(
            textResult = sb.toString(),
            referencedBlockIds = blocks.map { it.blockId }
        )
    }

    private suspend fun execGetReference(docHash: String, refId: String): ToolExecutionOutput {
        val cleanId = refId.trim().removePrefix("[").removeSuffix("]").removeSuffix(".")
        if (cleanId.isBlank()) return ToolExecutionOutput("未提供有效的 ref_id")

        val allBlocks = paperBlockDao.getAllBlocks(docHash)
        if (allBlocks.isEmpty()) {
            return ToolExecutionOutput("论文尚未完成 MinerU 结构化解析，无法检索参考文献。")
        }

        // Prioritize blocks after "References" / "Bibliography" heading
        val refHeadingIndex = allBlocks.indexOfLast {
            it.rawContent.contains("references", ignoreCase = true) ||
                it.rawContent.contains("bibliography", ignoreCase = true) ||
                it.rawContent.contains("参考文献")
        }
        val candidateBlocks = if (refHeadingIndex >= 0) {
            allBlocks.subList(refHeadingIndex, allBlocks.size)
        } else {
            allBlocks.takeLast(minOf(40, allBlocks.size))
        }

        val regex = Regex("""(\[\s*${Regex.escape(cleanId)}\s*]|\b${Regex.escape(cleanId)}\.\s+)""")
        val matched = candidateBlocks.filter { regex.containsMatchIn(it.rawContent) }
            .ifEmpty { paperBlockDao.searchFullText(docHash, cleanId, limit = 6) }

        if (matched.isEmpty()) {
            return ToolExecutionOutput("未找到编号为 [$cleanId] 的参考文献条目。")
        }

        val sb = StringBuilder()
        sb.appendLine("参考文献 [$cleanId] 匹配结果：")
        for (block in matched.take(5)) {
            sb.appendLine("[Page ${block.pageIdx + 1}] (blockId=${block.blockId}):")
            sb.appendLine(block.rawContent.take(800))
            sb.appendLine("---")
        }
        return ToolExecutionOutput(
            textResult = sb.toString(),
            referencedBlockIds = matched.take(5).map { it.blockId }
        )
    }

    private suspend fun execRenderRegionImage(
        docHash: String,
        pageIdx: Int,
        bbox: NormalizedBBox
    ): ToolExecutionOutput {
        val doc = documentDao.getByHash(docHash)
            ?: return ToolExecutionOutput("未找到文档 $docHash")
        val pdfFile = File(doc.fileUri)
        if (!pdfFile.exists()) {
            return ToolExecutionOutput("本地 PDF 文件不存在: ${doc.fileUri}")
        }

        val safePage = pageIdx.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        val bitmap = pdfPageRenderer.renderRegionBitmap(pdfFile, safePage, bbox)

        val cropDir = File(context.cacheDir, "tool_crops/$docHash").apply { mkdirs() }
        val outFile = File(cropDir, "p${safePage}_${System.currentTimeMillis()}.png")
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 92, fos)
        }

        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        val dataUri = "data:image/jpeg;base64,$b64"
        bitmap.recycle()

        // Also gather overlapping structured blocks on that page
        val pageBlocks = paperBlockDao.getPageBlocks(docHash, safePage)
        val overlapping = pageBlocks.filter { block ->
            NormalizedBBox.parseJson(block.bboxJson)?.intersects(bbox) == true
        }
        val overlapText = overlapping.joinToString("\n") {
            "[Page ${it.pageIdx + 1}] (${it.blockId}): ${it.rawContent.take(400)}"
        }

        return ToolExecutionOutput(
            textResult = "已成功截取第 ${safePage + 1} 页区域 ${bbox.toJsonArrayString()} 的高清图像（已附带在多模态上下文中）。\n" +
                if (overlapText.isNotBlank()) "该区域命中的解析文本如下：\n$overlapText"
                else "该区域无重叠文本块，请直接查看截取的图像。",
            referencedBlockIds = overlapping.map { it.blockId },
            base64ImageDataUri = dataUri
        )
    }

    private suspend fun execWebSearch(query: String): ToolExecutionOutput {
        if (query.isBlank()) return ToolExecutionOutput("联网搜索关键词为空")
        val hits = webSearchClient.search(query, maxResults = 6)
        if (hits.isEmpty()) {
            return ToolExecutionOutput("联网搜索「$query」暂未返回结果，请尝试精简或更换英文关键词。")
        }
        val sb = StringBuilder()
        sb.appendLine("联网搜索「$query」返回 ${hits.size} 条结果：")
        hits.forEachIndexed { idx, hit ->
            sb.appendLine("${idx + 1}. [${hit.source}] ${hit.title}")
            if (hit.snippet.isNotBlank()) sb.appendLine("   摘要: ${hit.snippet}")
            if (hit.url.isNotBlank()) sb.appendLine("   链接: ${hit.url}")
        }
        return ToolExecutionOutput(textResult = sb.toString())
    }

    private fun toolDef(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String>
    ): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("function"))
        put(
            "function",
            buildJsonObject {
                put("name", JsonPrimitive(name))
                put("description", JsonPrimitive(description))
                put(
                    "parameters",
                    buildJsonObject {
                        put("type", JsonPrimitive("object"))
                        put("properties", properties)
                        put(
                            "required",
                            buildJsonArray {
                                required.forEach { add(JsonPrimitive(it)) }
                            }
                        )
                    }
                )
            }
        )
    }
}
