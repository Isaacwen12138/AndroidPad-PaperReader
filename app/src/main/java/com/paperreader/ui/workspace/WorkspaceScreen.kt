package com.paperreader.ui.workspace

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.paperreader.data.local.DocumentEntity
import com.paperreader.data.local.ParseStatus
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.RightPaneTab
import com.paperreader.ui.chat.ChatPanel
import com.paperreader.ui.pdf.PdfPane
import com.paperreader.ui.settings.SettingsDialog
import com.paperreader.ui.translation.TranslationPane
import kotlinx.coroutines.flow.collectLatest

private val PenColorPalette = listOf(
    0xFF1A237E.toInt(), // Deep Ink Blue
    0xFF111827.toInt(), // Charcoal Black
    0xFFDC2626.toInt(), // Academic Red
    0xFF15803D.toInt()  // Forest Green
)

private val HighlighterColorPalette = listOf(
    0x66FFEB3B, // Classic Yellow
    0x5934D399, // Mint Green
    0x5960A5FA, // Sky Blue
    0x59F472B6  // Soft Pink
)

@Composable
fun WorkspaceScreen(
    externalPdfUri: Uri? = null,
    onExternalPdfConsumed: () -> Unit = {},
    viewModel: WorkspaceViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importPdf(uri)
        }
    }

    LaunchedEffect(externalPdfUri) {
        if (externalPdfUri != null) {
            viewModel.importPdf(externalPdfUri)
            onExternalPdfConsumed()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collectLatest { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            WorkspaceTopToolbar(
                state = state,
                onOpenLibrary = { viewModel.setShowLibrary(true) },
                onImportPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                onSelectTool = viewModel::selectTool,
                onSelectColor = viewModel::selectColor,
                onUpdateBrushSize = viewModel::updateBrushSize,
                onUndo = viewModel::undoInk,
                onRedo = viewModel::redoInk,
                onTriggerParse = { viewModel.triggerMinerUParse(force = true) },
                onToggleRightPane = viewModel::toggleRightPaneCollapsed,
                onOpenSettings = { viewModel.setShowSettings(true) }
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val totalWidthPx = with(LocalDensity.current) { maxWidth.toPx() }.coerceAtLeast(1f)

            Row(modifier = Modifier.fillMaxSize()) {
                // Left Pane: PDF + 4-Layer Stylus Annotation
                val leftWeight = if (state.isRightPaneCollapsed) 1f else state.splitRatio
                Box(
                    modifier = Modifier
                        .weight(leftWeight)
                        .fillMaxHeight()
                ) {
                    PdfPane(
                        document = state.activeDocument,
                        currentPageIdx = state.currentPageIdx,
                        pageBitmap = state.pageBitmap,
                        pageSize = state.pageSize,
                        isRenderingPage = state.isRenderingPage,
                        pageStrokes = state.pageStrokes,
                        toolConfig = state.toolConfig,
                        highlightTarget = state.highlightTarget,
                        onImportPdfClick = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                        onPageChange = viewModel::goToPage,
                        onRequestHighResBitmap = viewModel::renderCurrentPage,
                        onStrokeCommitted = viewModel::onStrokeCommitted,
                        onStrokesErased = viewModel::onStrokesErased,
                        onNormalizedTap = viewModel::onPdfNormalizedTap,
                        onLassoCompleted = viewModel::onLassoCompleted
                    )
                }

                // Draggable Divider (30% - 70%) + Right Pane
                if (!state.isRightPaneCollapsed) {
                    DraggableSplitDivider(
                        onDragDeltaPx = { dx ->
                            val newRatio = (state.splitRatio + dx / totalWidthPx).coerceIn(0.30f, 0.70f)
                            viewModel.updateSplitRatio(newRatio)
                        }
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f - state.splitRatio)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.surface)
                    ) {
                        TabRow(selectedTabIndex = state.activeRightTab.ordinal) {
                            RightPaneTab.entries.forEach { tab ->
                                Tab(
                                    selected = state.activeRightTab == tab,
                                    onClick = { viewModel.selectRightTab(tab) },
                                    text = {
                                        Text(
                                            text = tab.label,
                                            fontWeight = if (state.activeRightTab == tab) FontWeight.Bold else FontWeight.Normal
                                        )
                                    }
                                )
                            }
                        }

                        when (state.activeRightTab) {
                            RightPaneTab.TRANSLATION -> {
                                TranslationPane(
                                    parseStatus = state.activeDocument?.parseStatus ?: ParseStatus.PENDING,
                                    pageBlocks = state.pageBlocks,
                                    streamingTranslations = state.streamingTranslations,
                                    scrollToBlockId = state.scrollToBlockId,
                                    scrollTriggerSeq = state.scrollTriggerSeq,
                                    isTranslating = state.isTranslating,
                                    onBlockClicked = viewModel::onTranslationBlockClicked,
                                    onRetranslatePage = viewModel::retranslateCurrentPage
                                )
                            }

                            RightPaneTab.QA_CHAT -> {
                                ChatPanel(
                                    messages = state.chatMessages,
                                    toolCallStatus = state.toolCallStatus,
                                    isSending = state.isSendingChat,
                                    lassoAttachment = state.lassoAttachment,
                                    onSendQuestion = viewModel::sendChatQuestion,
                                    onClearLassoAttachment = viewModel::clearLassoAttachment,
                                    onClearChat = viewModel::clearChatHistory,
                                    onCitationPageClick = viewModel::onChatCitationClicked
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.showSettingsDialog) {
        SettingsDialog(
            initialConfig = state.settings,
            onDismiss = { viewModel.setShowSettings(false) },
            onSave = viewModel::saveSettings
        )
    }

    if (state.showLibrarySheet) {
        DocumentLibraryDialog(
            documents = state.documents,
            activeDocHash = state.activeDocument?.docHash,
            onSelectDocument = viewModel::openDocument,
            onImportNew = {
                viewModel.setShowLibrary(false)
                pdfPickerLauncher.launch(arrayOf("application/pdf"))
            },
            onDismiss = { viewModel.setShowLibrary(false) }
        )
    }
}

@Composable
private fun WorkspaceTopToolbar(
    state: WorkspaceUiState,
    onOpenLibrary: () -> Unit,
    onImportPdf: () -> Unit,
    onSelectTool: (InkTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onUpdateBrushSize: (Float) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onTriggerParse: () -> Unit,
    onToggleRightPane: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Library & Import
                IconButton(onClick = onOpenLibrary) {
                    Icon(Icons.Default.FolderOpen, contentDescription = "论文库")
                }
                IconButton(onClick = onImportPdf) {
                    Icon(Icons.Default.UploadFile, contentDescription = "导入 PDF")
                }

                // Active Document Title
                Text(
                    text = state.activeDocument?.title ?: "PaperReader AI",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(150.dp)
                )

                VerticalDivider(modifier = Modifier.height(26.dp))

                // Stylus Tool Buttons: PEN / HIGHLIGHTER / ERASER / AI LASSO
                StylusToolChip(
                    selected = state.toolConfig.tool == InkTool.PEN,
                    icon = Icons.Default.Edit,
                    label = "钢笔",
                    onClick = { onSelectTool(InkTool.PEN) }
                )
                StylusToolChip(
                    selected = state.toolConfig.tool == InkTool.HIGHLIGHTER,
                    icon = Icons.Default.BorderColor,
                    label = "荧光笔",
                    onClick = { onSelectTool(InkTool.HIGHLIGHTER) }
                )
                StylusToolChip(
                    selected = state.toolConfig.tool == InkTool.ERASER,
                    icon = Icons.Default.CleaningServices,
                    label = "橡皮",
                    onClick = { onSelectTool(InkTool.ERASER) }
                )
                StylusToolChip(
                    selected = state.toolConfig.tool == InkTool.LASSO,
                    icon = Icons.Default.CropFree,
                    label = "AI套索",
                    onClick = { onSelectTool(InkTool.LASSO) }
                )

                // Color Swatches (for Pen / Highlighter)
                if (state.toolConfig.tool == InkTool.PEN || state.toolConfig.tool == InkTool.HIGHLIGHTER) {
                    val palette = if (state.toolConfig.tool == InkTool.HIGHLIGHTER) {
                        HighlighterColorPalette
                    } else {
                        PenColorPalette
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    ) {
                        palette.forEach { argb ->
                            val isSelected = state.toolConfig.activeColorArgb == argb
                            Box(
                                modifier = Modifier
                                    .size(if (isSelected) 24.dp else 20.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(
                                        width = if (isSelected) 2.5.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                                        shape = CircleShape
                                    )
                                    .clickable { onSelectColor(argb) }
                            )
                        }
                    }

                    // Stroke Width Slider
                    val valueRange = if (state.toolConfig.tool == InkTool.HIGHLIGHTER) {
                        0.012f..0.040f
                    } else {
                        0.0018f..0.009f
                    }
                    Slider(
                        value = state.toolConfig.activeNormalizedSize.coerceIn(valueRange.start, valueRange.endInclusive),
                        onValueChange = onUpdateBrushSize,
                        valueRange = valueRange,
                        modifier = Modifier.width(86.dp)
                    )
                }

                // Undo / Redo
                IconButton(onClick = onUndo, enabled = state.canUndo) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销")
                }
                IconButton(onClick = onRedo, enabled = state.canRedo) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "重做")
                }

                VerticalDivider(modifier = Modifier.height(26.dp))

                // MinerU Parse Status Indicator
                if (state.activeDocument != null) {
                    ParseStatusChip(
                        status = state.activeDocument.parseStatus,
                        onClick = onTriggerParse
                    )
                }

                // Collapse / Expand Right Pane
                IconButton(onClick = onToggleRightPane) {
                    Icon(
                        imageVector = if (state.isRightPaneCollapsed) Icons.Default.OpenInFull else Icons.Default.CloseFullscreen,
                        contentDescription = if (state.isRightPaneCollapsed) "展开右侧译文/问答栏" else "收起右侧栏"
                    )
                }

                // Settings
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "API 设置")
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun StylusToolChip(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(17.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ParseStatusChip(status: String, onClick: () -> Unit) {
    val (bg, text, fg) = when (status) {
        ParseStatus.DONE -> Triple(Color(0xFFDCFCE7), "已解析", Color(0xFF166534))
        ParseStatus.PARSING -> Triple(Color(0xFFDBEAFE), "解析中…", Color(0xFF1E40AF))
        ParseStatus.FAILED -> Triple(Color(0xFFFEE2E2), "解析失败·重试", Color(0xFF991B1B))
        else -> Triple(Color(0xFFF1F5F9), "MinerU 解析", Color(0xFF334155))
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bg,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = status != ParseStatus.PARSING, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            when (status) {
                ParseStatus.PARSING -> CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 2.dp,
                    color = fg
                )
                ParseStatus.DONE -> Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(14.dp), tint = fg)
                ParseStatus.FAILED -> Icon(Icons.Default.ErrorOutline, null, modifier = Modifier.size(14.dp), tint = fg)
                else -> Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(14.dp), tint = fg)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = fg
            )
            if (status == ParseStatus.DONE) {
                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(13.dp), tint = fg.copy(alpha = 0.7f))
            }
        }
    }
}

@Composable
private fun DraggableSplitDivider(onDragDeltaPx: (Float) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(12.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, dragAmount ->
                    change.consume()
                    onDragDeltaPx(dragAmount)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outline)
        )
    }
}

@Composable
private fun DocumentLibraryDialog(
    documents: List<DocumentEntity>,
    activeDocHash: String?,
    onSelectDocument: (DocumentEntity) -> Unit,
    onImportNew: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本地论文库 (${documents.size})") },
        text = {
            if (documents.isEmpty()) {
                Text("尚未导入任何论文 PDF，点击下方按钮导入。")
            } else {
                LazyColumn(
                    modifier = Modifier.height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(documents, key = { it.docHash }) { doc ->
                        val selected = doc.docHash == activeDocHash
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectDocument(doc) }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Default.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = doc.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "共 ${doc.pageCount} 页 · 上次读至第 ${doc.lastReadPage + 1} 页 · 状态: ${doc.parseStatus}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onImportNew) {
                Text("导入新 PDF")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}
