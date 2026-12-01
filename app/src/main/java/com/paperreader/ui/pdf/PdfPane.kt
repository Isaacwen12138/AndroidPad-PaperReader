package com.paperreader.ui.pdf

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CenterFocusWeak
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.paperreader.domain.model.NormalizedBBox
import kotlin.math.roundToInt

@Composable
fun PdfPane(
    document: DocumentEntity?,
    currentPageIdx: Int,
    pageBitmap: Bitmap?,
    pageSize: PdfPageSize,
    isRenderingPage: Boolean,
    pageStrokes: List<InkStrokeEntity>,
    toolConfig: InkToolConfig,
    highlightTarget: HighlightTarget?,
    onImportPdfClick: () -> Unit,
    onPageChange: (Int) -> Unit,
    onRequestHighResBitmap: (Int) -> Unit,
    onStrokeCommitted: (InkStrokeEntity) -> Unit,
    onStrokesErased: (List<String>) -> Unit,
    onNormalizedTap: (Float, Float) -> Unit,
    onLassoCompleted: (NormalizedBBox) -> Unit,
    modifier: Modifier = Modifier
) {
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var surfaceRef by remember { mutableFloatStateOf(0f) }
    val viewHolder = remember { arrayOfNulls<PdfAnnotationSurfaceView>(1) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFFECEFF4))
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
                    text = "导入学术论文 PDF 开始双栏精读与手写批注",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "支持触控笔原页书写/荧光笔/橡皮擦/AI套索，手掌防误触",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    view.onNormalizedTap = onNormalizedTap
                    view.onPageSwipeDelta = { delta ->
                        val next = (currentPageIdx + delta).coerceIn(0, (document.pageCount - 1).coerceAtLeast(0))
                        if (next != currentPageIdx) onPageChange(next)
                    }
                    view.onLassoCompleted = onLassoCompleted
                    view.onZoomScaleChanged = { scale -> zoomScale = scale }
                    view.onRequestHighResBitmap = onRequestHighResBitmap

                    view.updateToolConfig(toolConfig)
                    view.updatePageContent(
                        docHash = document.docHash,
                        pageIdx = currentPageIdx,
                        bitmap = pageBitmap,
                        pageWidthPt = pageSize.widthPt,
                        pageHeightPt = pageSize.heightPt
                    )
                    view.updatePersistedStrokes(pageStrokes)
                    view.updateHighlightTarget(highlightTarget)
                }
            )

            if (isRenderingPage && pageBitmap == null) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }

            // Bottom floating page navigator & zoom pill
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp),
                shape = RoundedCornerShape(24.dp),
                tonalElevation = 6.dp,
                shadowElevation = 4.dp,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { onPageChange((currentPageIdx - 1).coerceAtLeast(0)) },
                        enabled = currentPageIdx > 0
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一页")
                    }
                    Text(
                        text = "${currentPageIdx + 1} / ${document.pageCount}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = { onPageChange((currentPageIdx + 1).coerceAtMost(document.pageCount - 1)) },
                        enabled = currentPageIdx < document.pageCount - 1
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一页")
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${(zoomScale * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (zoomScale > 1.05f) {
                        IconButton(onClick = {
                            viewHolder[0]?.resetZoom()
                            surfaceRef += 1f
                        }) {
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
