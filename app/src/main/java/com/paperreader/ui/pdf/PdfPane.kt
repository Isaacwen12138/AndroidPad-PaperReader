package com.paperreader.ui.pdf

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CenterFocusWeak
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.paperreader.data.local.DocumentEntity
import com.paperreader.data.local.InkStrokeEntity
import com.paperreader.domain.model.HighlightTarget
import com.paperreader.domain.model.InkToolConfig
import com.paperreader.domain.model.LassoAttachment
import com.paperreader.domain.model.NormalizedBBox
import kotlin.math.roundToInt

@Composable
fun PdfPane(
    document: DocumentEntity?,
    currentPageIdx: Int,
    pageBitmaps: Map<Int, Bitmap>,
    pageSizes: Map<Int, PdfPageSize>,
    docStrokes: List<InkStrokeEntity>,
    toolConfig: InkToolConfig,
    highlightTarget: HighlightTarget?,
    scrollTargetPage: Int,
    scrollTargetNormY: Float,
    scrollRequestToken: Long,
    onImportPdfClick: () -> Unit,
    onJumpToPage: (Int) -> Unit,
    onVisiblePagesChanged: (centerPage: Int, renderPages: List<Int>, targetWidthPx: Int) -> Unit,
    onStrokeCommitted: (InkStrokeEntity) -> Unit,
    onStrokesErased: (List<String>) -> Unit,
    onStrokesReplaced: (List<String>, List<InkStrokeEntity>) -> Unit,
    onNormalizedTap: (pageIdx: Int, nx: Float, ny: Float) -> Unit,
    onLassoCompleted: (pageIdx: Int, bbox: NormalizedBBox) -> Unit,
    pendingSelection: LassoAttachment? = null,
    snippetTranslationText: String? = null,
    isTranslatingSnippet: Boolean = false,
    onTranslateSelection: () -> Unit = {},
    onPinSelectionToWhiteboard: () -> Unit = {},
    onAskAiSelection: () -> Unit = {},
    onDismissSelection: () -> Unit = {},
    onDismissSnippetTranslation: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var barrelEraserActive by remember { mutableStateOf(false) }
    val viewHolder = remember { arrayOfNulls<PdfAnnotationSurfaceView>(1) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFFE6EAF0))
    ) {
        if (document == null) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Description,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                )
                Text(
                    text = "请先从论文库选择或导入一篇 PDF 论文",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium
                )
                Button(onClick = onImportPdfClick) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("导入本地 PDF")
                }
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PdfAnnotationSurfaceView(ctx).also { view ->
                        viewHolder[0] = view
                    }
                },
                update = { view ->
                    viewHolder[0] = view
                    view.onStrokeCommitted = onStrokeCommitted
                    view.onStrokesErased = onStrokesErased
                    view.onStrokesReplaced = onStrokesReplaced
                    view.onNormalizedTap = onNormalizedTap
                    view.onLassoCompleted = onLassoCompleted
                    view.onVisiblePagesChanged = onVisiblePagesChanged
                    view.onZoomScaleChanged = { scale -> zoomScale = scale }
                    view.onBarrelEraserActiveChanged = { active -> barrelEraserActive = active }

                    view.updateToolConfig(toolConfig)
                    view.updateDocumentState(
                        docHash = document.docHash,
                        pageCount = document.pageCount,
                        pageSizes = pageSizes,
                        bitmaps = pageBitmaps,
                        initialPageIdx = currentPageIdx
                    )
                    view.updatePersistedStrokes(docStrokes)
                    view.updateHighlightTarget(highlightTarget)
                    view.scrollToPageIfRequested(scrollTargetPage, scrollTargetNormY, scrollRequestToken)
                }
            )

            // Stylus barrel button active indicator pill
            if (barrelEraserActive) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xFFDC2626).copy(alpha = 0.92f),
                    shadowElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.CleaningServices,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "侧键橡皮擦已激活（松开恢复当前笔）",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Floating 3-Action Bar when user finishes a PDF selection
            if (pendingSelection != null) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 14.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 8.dp,
                    shadowElevation = 8.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "已选 P.${pendingSelection.pageIdx + 1}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        FilledTonalButton(onClick = onTranslateSelection) {
                            Icon(Icons.Default.Translate, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("翻译此段", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(onClick = onPinSelectionToWhiteboard) {
                            Icon(Icons.Default.DashboardCustomize, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("贴到白板", style = MaterialTheme.typography.labelMedium)
                        }
                        FilledTonalButton(onClick = onAskAiSelection) {
                            Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("问 AI", style = MaterialTheme.typography.labelMedium)
                        }
                        IconButton(onClick = onDismissSelection, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "取消选区", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Floating Snippet Translation Result Card
            if (snippetTranslationText != null || isTranslatingSnippet) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = 68.dp)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 8.dp,
                    shadowElevation = 8.dp
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Default.Translate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (isTranslatingSnippet) "片段翻译中…" else "自选片段译文",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (isTranslatingSnippet) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            }
                            TextButton(onClick = onDismissSnippetTranslation) {
                                Text("关闭", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            text = snippetTranslationText.orEmpty().ifBlank { "正在识别并翻译所选内容…" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                        )
                    }
                }
            }

            // Bottom compact page indicator + quick jump + zoom pill
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp),
                shape = RoundedCornerShape(24.dp),
                tonalElevation = 6.dp,
                shadowElevation = 4.dp,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { onJumpToPage((currentPageIdx - 1).coerceAtLeast(0)) },
                        enabled = currentPageIdx > 0
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "跳至上一页")
                    }
                    Text(
                        text = "${currentPageIdx + 1} / ${document.pageCount}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = { onJumpToPage((currentPageIdx + 1).coerceAtMost(document.pageCount - 1)) },
                        enabled = currentPageIdx < document.pageCount - 1
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "跳至下一页")
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "${(zoomScale * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (zoomScale > 1.05f) {
                        IconButton(onClick = { viewHolder[0]?.resetZoom() }) {
                            Icon(
                                Icons.Default.CenterFocusWeak,
                                contentDescription = "重置缩放",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
