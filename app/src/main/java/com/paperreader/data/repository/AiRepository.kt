package com.paperreader.data.repository

import com.paperreader.data.local.BlockType
import com.paperreader.data.local.ChatMessageDao
import com.paperreader.data.local.ChatMessageEntity
import com.paperreader.data.local.DocumentDao
import com.paperreader.data.local.PaperBlockDao
import com.paperreader.data.local.PaperBlockEntity
import com.paperreader.data.local.SettingsDataStore
import com.paperreader.data.remote.OpenAiClient
import com.paperreader.domain.agent.PaperQaAgent
import com.paperreader.domain.model.LassoAttachment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AiRepository @Inject constructor(
    private val documentDao: DocumentDao,
    private val paperBlockDao: PaperBlockDao,
    private val chatMessageDao: ChatMessageDao,
    private val settingsDataStore: SettingsDataStore,
    private val openAiClient: OpenAiClient,
    private val paperQaAgent: PaperQaAgent
) {

    fun observeChatMessages(docHash: String): Flow<List<ChatMessageEntity>> =
        chatMessageDao.observeMessages(docHash)

    suspend fun clearChat(docHash: String) {
        chatMessageDao.clearForDoc(docHash)
    }

    /**
     * 术语表提取（Title + Abstract + Introduction -> JSON 存入 DocumentEntity.glossaryJson）
     */
    suspend fun ensureGlossaryExtracted(docHash: String): String? {
        val doc = documentDao.getByHash(docHash) ?: return null
        if (!doc.glossaryJson.isNullOrBlank()) return doc.glossaryJson

        val settings = settingsDataStore.getSettings()
        if (!settings.isTranslateConfigured) return null

        val firstPagesBlocks = paperBlockDao.getBlocksInPageRange(docHash, 0, 2)
            .filter { it.type == BlockType.TITLE || it.type == BlockType.TEXT }
        if (firstPagesBlocks.isEmpty()) return null

        val excerpt = firstPagesBlocks
            .joinToString("\n\n") { it.rawContent }
            .take(4500)

        val messages = buildJsonArray {
            add(
                buildJsonObject {
                    put("role", JsonPrimitive("system"))
                    put(
                        "content",
                        JsonPrimitive(
                            "你是资深计算机与自然科学学术翻译专家。请从给定的论文标题、摘要与引言中提取关键专业术语（10~25 个），" +
                                "输出严格的 JSON 对象，格式为 {\"English Term\": \"中文规范译法\"}，不要输出任何额外解释或 Markdown 代码块。"
                        )
                    )
                }
            )
            add(
                buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("content", JsonPrimitive(excerpt))
                }
            )
        }

        return runCatching {
            val result = openAiClient.chatCompletion(
                baseUrl = settings.translateBaseUrl,
                apiKey = settings.translateApiKey,
                model = settings.translateModel,
                messages = messages,
                temperature = 0.1
            )
            val cleaned = result.content
                .trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            if (cleaned.startsWith("{") && cleaned.endsWith("}")) {
                documentDao.updateGlossary(docHash, cleaned, System.currentTimeMillis())
                cleaned
            } else {
                null
            }
        }.getOrNull()
    }

    /**
     * 确定性逐页流式翻译管线（不走 Tool Calling）：
     * - 仅翻译未缓存的块，命中缓存直接跳过
     * - 跳过 equation 和 image 类型块
     * - 拼接内置学术翻译 Prompt + 术语表 + 上一段上下文，SSE 流式输出并写入 Room
     */
    suspend fun translatePageIfNeeded(
        docHash: String,
        pageIdx: Int,
        onBlockStreaming: (blockId: String, partialTranslation: String) -> Unit = { _, _ -> },
        onBlockCompleted: (blockId: String, finalTranslation: String) -> Unit = { _, _ -> }
    ) {
        val settings = settingsDataStore.getSettings()
        if (!settings.isTranslateConfigured) return

        val blocks = paperBlockDao.getPageBlocks(docHash, pageIdx)
        if (blocks.isEmpty()) return

        val untranslated = blocks.filter { block ->
            block.translatedContent.isNullOrBlank() &&
                block.type != BlockType.EQUATION &&
                block.type != BlockType.IMAGE
        }
        if (untranslated.isEmpty()) return

        val glossaryJson = ensureGlossaryExtracted(docHash).orEmpty()
        var previousOriginal = ""

        for (block in blocks) {
            if (block.type == BlockType.EQUATION || block.type == BlockType.IMAGE) {
                continue
            }
            if (!block.translatedContent.isNullOrBlank()) {
                previousOriginal = block.rawContent.takeLast(400)
                continue
            }

            val messages = buildAcademicTranslationMessages(
                block = block,
                glossaryJson = glossaryJson,
                previousContext = previousOriginal
            )

            val acc = StringBuilder()
            runCatching {
                openAiClient.streamChatCompletion(
                    baseUrl = settings.translateBaseUrl,
                    apiKey = settings.translateApiKey,
                    model = settings.translateModel,
                    messages = messages,
                    temperature = 0.15
                ).collect { chunk ->
                    acc.append(chunk)
                    onBlockStreaming(block.blockId, acc.toString())
                }
            }

            val finalText = acc.toString().trim()
            if (finalText.isNotEmpty()) {
                paperBlockDao.updateTranslation(block.blockId, finalText)
                onBlockCompleted(block.blockId, finalText)
            }
            previousOriginal = block.rawContent.takeLast(400)
        }
    }

    /**
     * 执行论文问答（记录用户消息 -> 调用端侧 Agent Loop -> 持久化 AI 回答与溯源块）
     */
    suspend fun askQuestion(
        docHash: String,
        currentPageIdx: Int,
        question: String,
        lassoAttachment: LassoAttachment?,
        onToolStatus: (String?) -> Unit
    ): Result<ChatMessageEntity> {
        val settings = settingsDataStore.getSettings()
        if (!settings.isChatConfigured) {
            return Result.failure(IllegalStateException("请先在设置页配置问答模型的 BaseURL、API Key 和 Model"))
        }

        val history = chatMessageDao.getMessages(docHash)
        val userMessage = ChatMessageEntity(
            messageId = UUID.randomUUID().toString(),
            docHash = docHash,
            role = "user",
            content = question,
            citedBlockIdsJson = null,
            imageAttachmentPath = lassoAttachment?.imagePath,
            createdAt = System.currentTimeMillis()
        )
        chatMessageDao.insert(userMessage)

        return runCatching {
            val response = paperQaAgent.ask(
                docHash = docHash,
                currentPageIdx = currentPageIdx,
                question = question,
                history = history,
                lassoAttachment = lassoAttachment,
                settings = settings,
                onStatusUpdate = onToolStatus
            )
            val assistantMsg = ChatMessageEntity(
                messageId = UUID.randomUUID().toString(),
                docHash = docHash,
                role = "assistant",
                content = response.answerMarkdown,
                citedBlockIdsJson = response.citedBlockIdsJson,
                imageAttachmentPath = null,
                createdAt = System.currentTimeMillis()
            )
            chatMessageDao.insert(assistantMsg)
            assistantMsg
        }.onFailure {
            onToolStatus(null)
        }
    }

    private fun buildAcademicTranslationMessages(
        block: PaperBlockEntity,
        glossaryJson: String,
        previousContext: String
    ) = buildJsonArray {
        val systemPrompt = buildString {
            appendLine("你是一位顶会（NeurIPS / CVPR / Nature / Science）级别的学术论文英译中专家。")
            appendLine("翻译要求：")
            appendLine("1. 忠实准确、学术措辞地道流畅，直接输出中文译文，不要输出多余寒暄或解释。")
            appendLine("2. 严格保留所有 LaTeX 数学公式（`\$...\$`、`\$\$...\$\$`）、引用编号（如 `[12]`）、Markdown 标题标记（`#`）以及 HTML 表格标签结构（`<table><tr><td>`），只翻译自然语言文字。")
            appendLine("3. 专有名词首次出现可保留英文或严格遵循术语表。")
            if (glossaryJson.isNotBlank()) {
                appendLine("4. 本文术语表：$glossaryJson")
            }
        }
        add(
            buildJsonObject {
                put("role", JsonPrimitive("system"))
                put("content", JsonPrimitive(systemPrompt))
            }
        )
        val userPrompt = buildString {
            if (previousContext.isNotBlank()) {
                appendLine("【上一段参考上下文（仅作衔接参考，请勿重复翻译）】")
                appendLine(previousContext)
                appendLine()
            }
            appendLine("【待翻译内容（类型: ${block.type}）】")
            append(block.rawContent)
        }
        add(
            buildJsonObject {
                put("role", JsonPrimitive("user"))
                put("content", JsonPrimitive(userPrompt))
            }
        )
    }
}
