package com.paperreader.ui.whiteboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.paperreader.data.local.WhiteboardItemEntity
import com.paperreader.data.local.WhiteboardStrokeEntity
import com.paperreader.domain.model.InkToolConfig

@Composable
fun WhiteboardPane(
    docHash: String,
    items: List<WhiteboardItemEntity>,
    strokes: List<WhiteboardStrokeEntity>,
    toolConfig: InkToolConfig,
    canUndo: Boolean,
    canRedo: Boolean,
    isFullscreen: Boolean,
    onStrokeCommitted: (WhiteboardStrokeEntity) -> Unit,
    onStrokesReplaced: (List<String>, List<WhiteboardStrokeEntity>) -> Unit,
    onStrokesErased: (List<String>) -> Unit,
    onItemUpdated: (WhiteboardItemEntity) -> Unit,
    onItemDeleted: (String) -> Unit,
    onJumpToPdfPage: (Int) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    var whiteboardViewRef by remember { mutableStateOf<InfiniteWhiteboardView?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFFFAFBFD))
    ) {
        // Whiteboard mini header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "无界白板",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF0F172A)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${items.size} 张摘录卡片",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF64748B)
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onUndo,
                    enabled = canUndo,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "白板撤销",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onRedo,
                    enabled = canRedo,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "白板重做",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = { whiteboardViewRef?.recenterView() },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Default.CenterFocusStrong,
                        contentDescription = "居中定位",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onToggleFullscreen,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        if (isFullscreen) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                        contentDescription = if (isFullscreen) "退出全屏" else "全屏白板",
                        tint = Color(0xFF2563EB),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        HorizontalDivider(color = Color(0xFFE2E8F0))

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    InfiniteWhiteboardView(ctx).apply {
                        whiteboardViewRef = this
                        this.onStrokeCommitted = onStrokeCommitted
                        this.onStrokesReplaced = onStrokesReplaced
                        this.onStrokesErased = onStrokesErased
                        this.onItemUpdated = onItemUpdated
                        this.onItemDeleted = onItemDeleted
                        this.onJumpToPdfPage = onJumpToPdfPage
                    }
                },
                update = { view ->
                    view.onStrokeCommitted = onStrokeCommitted
                    view.onStrokesReplaced = onStrokesReplaced
                    view.onStrokesErased = onStrokesErased
                    view.onItemUpdated = onItemUpdated
                    view.onItemDeleted = onItemDeleted
                    view.onJumpToPdfPage = onJumpToPdfPage
                    view.updateState(
                        docHash = docHash,
                        newItems = items,
                        newStrokes = strokes,
                        config = toolConfig
                    )
                }
            )

            if (items.isEmpty() && strokes.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color.White.copy(alpha = 0.92f),
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 18.dp)
                ) {
                    Text(
                        text = "提示：用「选区」圈选左侧原文可一键贴到白板；触控笔直接书写，单指拖动画布/卡片，双指缩放",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF475569),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}
