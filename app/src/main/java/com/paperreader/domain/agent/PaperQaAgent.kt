package com.paperreader.domain.agent

import android.util.Base64
import com.paperreader.data.local.ChatMessageEntity
import com.paperreader.data.local.DocumentDao
import com.paperreader.data.local.PaperBlockDao
import com.paperreader.data.remote.OpenAiClient
import com.paperreader.domain.model.LassoAttachment
import com.paperreader.domain.model.SettingsConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class AgentQaResponse(
    val answerMarkdown: String,
    val citedBlockIdsJson: String?
)

/**
 * 论文问答端侧 Agent Loop：
 * - 强制限制 max_steps = 5，避免死循环与 Token 爆炸
 * - 注册 5 个本地 PDF Tool，实时向 UI 回调当前工具调用状态
 * - 支持 AI 套索裁切图像的多模态输入，并自动提取可点击跳转的 [Page X] 溯源块
 */
@Singleton
class PaperQaAgent @Inject constructor(
    private val openAiClient: OpenAiClient,
    private val paperTools: PaperTools,
    private val documentDao: DocumentDao,
    private val paperBlockDao: PaperBlockDao,
    private val json: Json
) {
    companion object {
        const val MAX_STEPS = 5
    }

    suspend fun ask(
        docHash: String,
        currentPageIdx: Int,
        question: String,
        history: List<ChatMessageEntity>,
        lassoAttachment: LassoAttachment?,
        settings: SettingsConfig,
        onStatusUpdate: (String?) -> Unit
    ): AgentQaResponse {
        require(settings.isChatConfigured) { "请先在设置页配置问答模型（BaseURL / API Key / Model）" }

        val doc = documentDao.getByHash(docHash)
        val systemPrompt = buildString {
            appendLine("你是一位严谨的学术论文阅读助手。用户正在 Android 平板上阅读论文《${doc?.title ?: "未知论文"}》（共 ${doc?.pageCount ?: 0} 页，当前停留在第 ${currentPageIdx + 1} 页）。")
            appendLine("规则：")
            appendLine("1. 优先调用本地工具（get_outline, search_blocks, read_page_blocks, get_reference, render_region_image）精准检索论文原文，禁止凭空编造数据或参考文献；涉及论文之外的前置概念、背景知识或外部文献时，可调用 web_search 联网检索。")
            appendLine("2. 回答使用中文学术表达，公式用 LaTeX（行内 `\$...\$`，行间 `\$\$...\$\$`）。")
            appendLine("3. 凡是引用论文内容、结论、公式或图表，必须在句末使用标准页码标签 `[Page X]`（X 为 1-based 页码，例如 `[Page 3]`），方便用户一键点击跳转原页。")
            if (!doc?.glossaryJson.isNullOrBlank()) {
                appendLine("4. 本文已提取术语表参考：${doc?.glossaryJson?.take(1200)}")
            }
        }

        val conversation = mutableListOf<JsonElement>()
        conversation.add(
            buildJsonObject {
                put("role", JsonPrimitive("system"))
                put("content", JsonPrimitive(systemPrompt))
            }
        )

        // Include recent 6 chat turns for multi-turn continuity
        history.takeLast(6).forEach { msg ->
            if (msg.role == "user" || msg.role == "assistant") {
                conversation.add(
                    buildJsonObject {
                        put("role", JsonPrimitive(msg.role))
                        put("content", JsonPrimitive(msg.content))
                    }
                )
            }
        }

        // Build current user turn (multimodal if AI Lasso image attached)
        val userContentElement: JsonElement = if (lassoAttachment != null) {
            val imageFile = File(lassoAttachment.imagePath)
            val dataUri = if (imageFile.exists()) {
                val b64 = Base64.encodeToString(imageFile.readBytes(), Base64.NO_WRAP)
                "data:image/png;base64,$b64"
            } else null

            val promptText = buildString {
                appendLine(question)
                appendLine()
                appendLine("【用户通过触控笔 AI 套索圈选了第 ${lassoAttachment.pageIdx + 1} 页区域 ${lassoAttachment.bbox.toJsonArrayString()}】")
                if (lassoAttachment.matchedText.isNotBlank()) {
                    appendLine("圈选范围命中的原文解析文本：")
                    appendLine(lassoAttachment.matchedText.take(1500))
                }
            }

            if (dataUri != null) {
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", JsonPrimitive("text"))
                            put("text", JsonPrimitive(promptText))
                        }
                    )
                    add(
                        buildJsonObject {
                            put("type", JsonPrimitive("image_url"))
                            put(
                                "image_url",
                                buildJsonObject {
                                    put("url", JsonPrimitive(dataUri))
                                }
                            )
                        }
                    )
                }
            } else {
                JsonPrimitive(promptText)
            }
        } else {
            JsonPrimitive(question)
        }

        conversation.add(
            buildJsonObject {
                put("role", JsonPrimitive("user"))
                put("content", userContentElement)
            }
        )

        val toolSchemas = paperTools.buildOpenAiToolSchemas()
        val collectedBlockIds = linkedSetOf<String>()
        lassoAttachment?.matchedBlockIds?.let { collectedBlockIds.addAll(it) }

        var finalAnswer = ""

        for (step in 1..MAX_STEPS) {
            onStatusUpdate(if (step == 1) "正在思考并分析问题…" else "正在综合检索结果（第 $step/$MAX_STEPS 步）…")

            val result = openAiClient.chatCompletion(
                baseUrl = settings.chatBaseUrl,
                apiKey = settings.chatApiKey,
                model = settings.chatModel,
                messages = JsonArray(conversation),
                tools = if (step < MAX_STEPS) toolSchemas else null,
                temperature = 0.2
            )

            if (result.toolCalls.isEmpty()) {
                finalAnswer = result.content.ifBlank { "未能生成有效回答，请重试。" }
                break
            }

            // Append assistant message with tool_calls
            conversation.add(
                buildJsonObject {
                    put("role", JsonPrimitive("assistant"))
                    put("content", JsonPrimitive(result.content))
                    put(
                        "tool_calls",
                        buildJsonArray {
                            result.toolCalls.forEach { tc ->
                                add(
                                    buildJsonObject {
                                        put("id", JsonPrimitive(tc.id))
                                        put("type", JsonPrimitive("function"))
                                        put(
                                            "function",
                                            buildJsonObject {
                                                put("name", JsonPrimitive(tc.name))
                                                put("arguments", JsonPrimitive(tc.argumentsJson))
                                            }
                                        )
                                    }
                                )
                            }
                        }
                    )
                }
            )

            // Execute each requested local PDF tool
            val pendingVisionUris = mutableListOf<String>()
            for (tc in result.toolCalls) {
                onStatusUpdate(paperTools.humanStatusFor(tc.name, tc.argumentsJson))
                val output = runCatching {
                    paperTools.execute(docHash, tc.name, tc.argumentsJson)
                }.getOrElse { err ->
                    ToolExecutionOutput("工具 ${tc.name} 执行出错: ${err.message}")
                }
                collectedBlockIds.addAll(output.referencedBlockIds)
                output.base64ImageDataUri?.let { pendingVisionUris.add(it) }

                conversation.add(
                    buildJsonObject {
                        put("role", JsonPrimitive("tool"))
                        put("tool_call_id", JsonPrimitive(tc.id))
                        put("name", JsonPrimitive(tc.name))
                        put("content", JsonPrimitive(output.textResult))
                    }
                )
            }

            // If render_region_image returned a cropped bitmap, inject as multimodal user supplement
            if (pendingVisionUris.isNotEmpty()) {
                conversation.add(
                    buildJsonObject {
                        put("role", JsonPrimitive("user"))
                        put(
                            "content",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("type", JsonPrimitive("text"))
                                        put("text", JsonPrimitive("这是工具 render_region_image 截取的高清图像，请结合图像与文本回答用户问题。"))
                                    }
                                )
                                pendingVisionUris.forEach { uri ->
                                    add(
                                        buildJsonObject {
                                            put("type", JsonPrimitive("image_url"))
                                            put("image_url", buildJsonObject { put("url", JsonPrimitive(uri)) })
                                        }
                                    )
                                }
                            }
                        )
                    }
                )
            }

            // If we hit MAX_STEPS on the last iteration with tool calls still requested, force final summary
            if (step == MAX_STEPS && finalAnswer.isBlank()) {
                finalAnswer = result.content.ifBlank { "已达到最大检索步数限制（$MAX_STEPS 步），请缩小问题范围后重试。" }
            }
        }

        // Also match any explicit [Page X] mentions in finalAnswer to blockIds if collectedBlockIds lacks that page
        val citedPages = Regex("""\[Page\s+(\d+)]""", RegexOption.IGNORE_CASE)
            .findAll(finalAnswer)
            .mapNotNull { it.groupValues[1].toIntOrNull()?.minus(1) }
            .distinct()
            .toList()

        for (pageIdx in citedPages) {
            val hasBlockOnPage = collectedBlockIds.any { it.contains("_${pageIdx}_") }
            if (!hasBlockOnPage) {
                val firstBlock = paperBlockDao.getPageBlocks(docHash, pageIdx).firstOrNull()
                if (firstBlock != null) {
                    collectedBlockIds.add(firstBlock.blockId)
                }
            }
        }

        onStatusUpdate(null)
        val citedJson = if (collectedBlockIds.isNotEmpty()) {
            json.encodeToString(collectedBlockIds.take(20))
        } else null

        return AgentQaResponse(
            answerMarkdown = finalAnswer,
            citedBlockIdsJson = citedJson
        )
    }
}
