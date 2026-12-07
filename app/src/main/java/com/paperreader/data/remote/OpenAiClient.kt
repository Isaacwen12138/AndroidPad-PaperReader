package com.paperreader.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

data class ToolCallInvocation(
    val id: String,
    val name: String,
    val argumentsJson: String
)

data class ChatCompletionResult(
    val content: String,
    val toolCalls: List<ToolCallInvocation>
)

@Singleton
class OpenAiClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildEndpoint(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        return if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
    }

    private fun buildModelsEndpoint(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
            .removeSuffix("/chat/completions")
            .trimEnd('/')
        return if (clean.endsWith("/models")) clean else "$clean/models"
    }

    /**
     * 调用 OpenAI 兼容 GET /models 自动拉取当前 Endpoint 支持的模型列表
     */
    suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(baseUrl.isNotBlank() && apiKey.isNotBlank()) { "请先填写 Base URL 和 API Key" }
                val request = Request.Builder()
                    .url(buildModelsEndpoint(baseUrl))
                    .header("Authorization", "Bearer ${apiKey.trim()}")
                    .header("Accept", "application/json")
                    .get()
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw IOException("获取模型列表失败 (HTTP ${response.code}): ${bodyStr.take(200)}")
                    }
                    val root = json.parseToJsonElement(bodyStr)
                    val modelsArray = when (root) {
                        is JsonObject -> root["data"]?.jsonArray ?: root["models"]?.jsonArray
                        is JsonArray -> root
                        else -> null
                    } ?: throw IOException("模型列表响应格式不支持")

                    modelsArray.mapNotNull { elem ->
                        when (elem) {
                            is JsonObject -> elem["id"]?.jsonPrimitive?.contentOrNull
                                ?: elem["name"]?.jsonPrimitive?.contentOrNull
                            is JsonPrimitive -> elem.contentOrNull
                            else -> null
                        }?.trim()?.takeIf { it.isNotEmpty() }
                    }.distinct().sorted()
                }
            }
        }

    /**
     * SSE 流式文本生成（用于学术逐段翻译）
     */
    fun streamChatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: JsonArray,
        temperature: Double = 0.2
    ): Flow<String> = callbackFlow {
        val payload = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("messages", messages)
            put("temperature", JsonPrimitive(temperature))
            put("stream", JsonPrimitive(true))
        }.toString()

        val request = Request.Builder()
            .url(buildEndpoint(baseUrl))
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Accept", "text/event-stream")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        val factory = EventSources.createFactory(okHttpClient)
        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val trimmed = data.trim()
                if (trimmed == "[DONE]") {
                    close()
                    return
                }
                if (trimmed.isEmpty()) return
                runCatching {
                    val obj = json.parseToJsonElement(trimmed).jsonObject
                    val delta = obj["choices"]?.jsonArray
                        ?.firstOrNull()?.jsonObject
                        ?.get("delta")?.jsonObject
                        ?.get("content")?.jsonPrimitive?.contentOrNull
                    if (!delta.isNullOrEmpty()) {
                        trySend(delta)
                    }
                }
            }

            override fun onClosed(eventSource: EventSource) {
                close()
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val code = response?.code
                val errBody = runCatching { response?.body?.string() }.getOrNull()
                val err = t ?: IOException("SSE 请求失败 (HTTP $code): ${errBody.orEmpty()}")
                close(err)
            }
        }

        val eventSource = factory.newEventSource(request, listener)
        awaitClose {
            eventSource.cancel()
        }
    }

    /**
     * 同步/非流式 Chat Completion（支持 JSON 术语表提取与 Function Calling Agent Loop）
     */
    suspend fun chatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: JsonArray,
        tools: JsonArray? = null,
        temperature: Double = 0.2
    ): ChatCompletionResult = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("model", JsonPrimitive(model))
            put("messages", messages)
            put("temperature", JsonPrimitive(temperature))
            put("stream", JsonPrimitive(false))
            if (tools != null && tools.isNotEmpty()) {
                put("tools", tools)
                put("tool_choice", JsonPrimitive("auto"))
            }
        }.toString()

        val request = Request.Builder()
            .url(buildEndpoint(baseUrl))
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("模型 API 请求失败 (HTTP ${response.code}): $bodyStr")
            }
            val root = json.parseToJsonElement(bodyStr).jsonObject
            val message = root["choices"]?.jsonArray
                ?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject
                ?: throw IOException("模型响应缺少 choices[0].message")

            val content = message["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val toolCallsArray = message["tool_calls"]?.jsonArray
            val toolCalls = toolCallsArray?.mapNotNull { elem ->
                val tc = elem as? JsonObject ?: return@mapNotNull null
                val id = tc["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val fn = tc["function"]?.jsonObject ?: return@mapNotNull null
                val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val args = fn["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
                ToolCallInvocation(id = id, name = name, argumentsJson = args)
            }.orEmpty()

            ChatCompletionResult(content = content, toolCalls = toolCalls)
        }
    }
}
