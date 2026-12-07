package com.paperreader.ui.chat

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.paperreader.data.local.ChatMessageEntity
import com.paperreader.domain.model.LassoAttachment
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

@Serializable
private data class JsPageCitation(
    val page1Based: Int,
    val blockId: String
)

@Serializable
private data class JsChatMessage(
    val messageId: String,
    val role: String,
    val content: String,
    val imageUrl: String?,
    val citedBlockIds: List<String>,
    val pageCitations: List<JsPageCitation>
)

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatPanel(
    messages: List<ChatMessageEntity>,
    toolCallStatus: String?,
    isSending: Boolean,
    lassoAttachment: LassoAttachment?,
    onSendQuestion: (String) -> Unit,
    onClearLassoAttachment: () -> Unit,
    onClearChat: () -> Unit,
    onCitationPageClick: (pageIdx0Based: Int, blockId: String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by remember { mutableStateOf("") }
    var webViewReady by remember { mutableStateOf(false) }
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val json = remember { Json { encodeDefaults = true } }
    val context = LocalContext.current
    val papersRootPath = remember(context) {
        File(context.filesDir, "papers").absolutePath.replace('\\', '/').trimEnd('/') + "/"
    }

    LaunchedEffect(webViewReady, messages) {
        if (!webViewReady) return@LaunchedEffect
        val wv = webViewHolder[0] ?: return@LaunchedEffect
        val jsPayload = messages.map { msg ->
            val citedIds = parseCitedIds(msg.citedBlockIdsJson)
            val citations = extractPageCitations(msg.content, citedIds).map { (p1, bid) ->
                JsPageCitation(page1Based = p1, blockId = bid.orEmpty())
            }
            val imgUrl = msg.imageAttachmentPath?.replace('\\', '/')?.let { path ->
                if (path.startsWith(papersRootPath)) {
                    "https://appassets.androidplatform.net/papers/" + path.removePrefix(papersRootPath)
                } else null
            }
            JsChatMessage(
                messageId = msg.messageId,
                role = msg.role,
                content = msg.content,
                imageUrl = imgUrl,
                citedBlockIds = citedIds,
                pageCitations = citations
            )
        }
        val jsonStr = json.encodeToString(jsPayload)
        wv.evaluateJavascript("window.renderChatMessages($jsonStr);", null)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "论文深度问答（Markdown + 公式渲染 + 溯源跳转）",
                    style = MaterialTheme.typography.labelLarge
                )
            }
            IconButton(onClick = onClearChat, enabled = messages.isNotEmpty() && !isSending) {
                Icon(Icons.Default.DeleteSweep, contentDescription = "清空对话", modifier = Modifier.size(20.dp))
            }
        }
        HorizontalDivider()

        // Messages area: Empty suggestions or Markdown+KaTeX WebView
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val papersDir = File(ctx.filesDir, "papers").apply { mkdirs() }
                    val assetLoader = WebViewAssetLoader.Builder()
                        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx))
                        .addPathHandler("/papers/", WebViewAssetLoader.InternalStoragePathHandler(ctx, papersDir))
                        .build()

                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.builtInZoomControls = false

                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun onCitationClicked(page1Based: Int, blockId: String) {
                                    mainHandler.post {
                                        onCitationPageClick(
                                            (page1Based - 1).coerceAtLeast(0),
                                            blockId.takeIf { it.isNotBlank() }
                                        )
                                    }
                                }
                            },
                            "AndroidChatBridge"
                        )

                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest
                            ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                webViewReady = true
                            }
                        }

                        loadUrl("https://appassets.androidplatform.net/assets/viewer/chat.html")
                        webViewHolder[0] = this
                    }
                },
                update = { wv ->
                    webViewHolder[0] = wv
                }
            )

            if (messages.isEmpty()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "直接提问论文细节，或使用顶部「AI 套索」圈选公式/图表提问",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "总结这篇论文的核心创新与贡献",
                            "推导并解释论文的关键数学公式",
                            "主要实验结论与消融实验结果如何？"
                        ).forEach { prompt ->
                            AssistChip(
                                onClick = { onSendQuestion(prompt) },
                                label = { Text(prompt) }
                            )
                        }
                    }
                }
            }
        }

        // Live Tool Calling status bar
        if (!toolCallStatus.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        text = toolCallStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        // AI Lasso Attachment Preview
        if (lassoAttachment != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                tonalElevation = 2.dp,
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val previewBmp = remember(lassoAttachment.imagePath) {
                                runCatching { BitmapFactory.decodeFile(lassoAttachment.imagePath) }.getOrNull()
                            }
                            if (previewBmp != null) {
                                Image(
                                    bitmap = previewBmp.asImageBitmap(),
                                    contentDescription = "圈选截图",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Column {
                                Text(
                                    text = "已附加第 ${lassoAttachment.pageIdx + 1} 页 AI 套索区域",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = lassoAttachment.matchedText.take(60).ifBlank { "包含高清区域截图" },
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = onClearLassoAttachment) {
                            Icon(Icons.Default.Close, contentDescription = "移除选区", modifier = Modifier.size(18.dp))
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("解释我圈选的公式/推导", "分析这个图表的结论", "翻译并拆解这段内容").forEach { quick ->
                            AssistChip(
                                onClick = { onSendQuestion(quick) },
                                label = { Text(quick, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // Input area (automatically lifted above soft keyboard by imePadding)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("输入问题，例如：引用的 [12] 是什么？") },
                maxLines = 3,
                shape = RoundedCornerShape(14.dp)
            )
            IconButton(
                onClick = {
                    val q = inputText.trim()
                    if (q.isNotEmpty() && !isSending) {
                        inputText = ""
                        onSendQuestion(q)
                    }
                },
                enabled = inputText.isNotBlank() && !isSending
            ) {
                if (isSending) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "发送",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

private fun parseCitedIds(citedBlockIdsJson: String?): List<String> {
    if (citedBlockIdsJson.isNullOrBlank()) return emptyList()
    return runCatching {
        Json.parseToJsonElement(citedBlockIdsJson).jsonArray.map { it.jsonPrimitive.content }
    }.getOrDefault(emptyList())
}

private fun extractPageCitations(content: String, citedBlockIds: List<String>): List<Pair<Int, String?>> {
    val explicitPages = Regex("""\[Page\s+(\d+)]""", RegexOption.IGNORE_CASE)
        .findAll(content)
        .mapNotNull { it.groupValues[1].toIntOrNull() }
        .distinct()
        .toList()

    if (explicitPages.isNotEmpty()) {
        return explicitPages.map { p1 ->
            val matchedBlock = citedBlockIds.firstOrNull { it.contains("_${p1 - 1}_") }
            p1 to matchedBlock
        }
    }

    val seen = linkedSetOf<Int>()
    val result = mutableListOf<Pair<Int, String?>>()
    for (bid in citedBlockIds) {
        val parts = bid.split("_")
        if (parts.size >= 3) {
            val pageIdx = parts[parts.size - 2].toIntOrNull() ?: continue
            val p1 = pageIdx + 1
            if (seen.add(p1)) {
                result.add(p1 to bid)
            }
        }
    }
    return result.take(6)
}
