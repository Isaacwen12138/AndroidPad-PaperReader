package com.paperreader.ui.translation

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.paperreader.data.local.PaperBlockEntity
import com.paperreader.data.local.ParseStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class JsPaperBlock(
    val blockId: String,
    val type: String,
    val rawContent: String,
    val translatedContent: String?,
    val isStreaming: Boolean
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TranslationPane(
    parseStatus: String,
    pageBlocks: List<PaperBlockEntity>,
    streamingTranslations: Map<String, String>,
    scrollToBlockId: String?,
    scrollTriggerSeq: Long,
    isTranslating: Boolean,
    onBlockClicked: (String) -> Unit,
    onRetranslatePage: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showOriginal by remember { mutableStateOf(true) }
    var webViewReady by remember { mutableStateOf(false) }
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val json = remember { Json { encodeDefaults = true } }

    val emptyMessage = when (parseStatus) {
        ParseStatus.PARSING -> "MinerU 正在后台解析 PDF 版面、公式与表格，请稍候（您可先在左侧阅读与批注）…"
        ParseStatus.FAILED -> "MinerU 解析失败，请检查设置中的 API Token 后点击顶部「重新解析」。"
        ParseStatus.PENDING -> "尚未解析此论文，请在设置中配置 MinerU Token 并点击顶部「解析」。"
        else -> "当前页暂无结构化内容块。"
    }

    // Re-render page blocks when page/blocks/toggle changes
    LaunchedEffect(webViewReady, pageBlocks, showOriginal, emptyMessage) {
        if (!webViewReady) return@LaunchedEffect
        val wv = webViewHolder[0] ?: return@LaunchedEffect
        val payload = pageBlocks.map { block ->
            val stream = streamingTranslations[block.blockId]
            JsPaperBlock(
                blockId = block.blockId,
                type = block.type,
                rawContent = block.rawContent,
                translatedContent = stream ?: block.translatedContent,
                isStreaming = stream != null
            )
        }
        val blocksJson = json.encodeToString(payload)
        val escapedEmpty = json.encodeToString(emptyMessage)
        wv.evaluateJavascript("window.renderPageBlocks($blocksJson, $showOriginal, $escapedEmpty);", null)
    }

    // Incremental streaming updates without full DOM rebuild
    LaunchedEffect(webViewReady, streamingTranslations) {
        if (!webViewReady || streamingTranslations.isEmpty()) return@LaunchedEffect
        val wv = webViewHolder[0] ?: return@LaunchedEffect
        streamingTranslations.forEach { (blockId, partial) ->
            val idJs = json.encodeToString(blockId)
            val textJs = json.encodeToString(partial)
            wv.evaluateJavascript("window.updateBlockStreaming($idJs, $textJs, true);", null)
        }
    }

    // Scroll & highlight target block when clicked on left PDF
    LaunchedEffect(webViewReady, scrollToBlockId, scrollTriggerSeq) {
        if (!webViewReady || scrollToBlockId.isNullOrBlank()) return@LaunchedEffect
        val wv = webViewHolder[0] ?: return@LaunchedEffect
        val idJs = json.encodeToString(scrollToBlockId)
        wv.evaluateJavascript("window.scrollToBlock($idJs);", null)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = showOriginal,
                    onClick = { showOriginal = !showOriginal },
                    label = { Text(if (showOriginal) "双语对照" else "纯译文") }
                )
                if (isTranslating) {
                    Text(
                        text = "AI 逐段流式翻译中…",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            TextButton(onClick = onRetranslatePage, enabled = pageBlocks.isNotEmpty() && !isTranslating) {
                Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("翻译本页")
            }
        }
        HorizontalDivider()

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
                            fun onBlockClicked(blockId: String) {
                                mainHandler.post { onBlockClicked(blockId) }
                            }
                        },
                        "AndroidBridge"
                    )

                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest
                        ): WebResourceResponse? {
                            return assetLoader.shouldInterceptRequest(request.url)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            webViewReady = true
                        }
                    }

                    loadUrl("https://appassets.androidplatform.net/assets/viewer/index.html")
                    webViewHolder[0] = this
                }
            },
            update = { wv ->
                webViewHolder[0] = wv
            }
        )
    }
}
