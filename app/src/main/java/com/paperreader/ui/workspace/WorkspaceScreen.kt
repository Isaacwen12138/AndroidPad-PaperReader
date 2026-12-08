package com.paperreader.ui.workspace

import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import com.paperreader.data.local.ParseStatus
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.RightPaneTab
import com.paperreader.ui.chat.ChatPanel
import com.paperreader.ui.library.LibraryScreen
import com.paperreader.ui.library.OnlinePaperSearchDialog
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
            val openNow = state.currentScreen == AppScreen.READER
            viewModel.importPdf(uri, openImmediately = openNow)
        }
    }

    LaunchedEffect(externalPdfUri) {
        if (externalPdfUri != null) {
            viewModel.importPdf(externalPdfUri, openImmediately = true)
            onExternalPdfConsumed()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collectLatest { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // 论文阅读界面按系统返回键 / 侧滑返回时回到论文库，而不是直接退出 App
    BackHandler(enabled = state.currentScreen == AppScreen.READER) {
        viewModel.backToLibrary()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (state.currentScreen == AppScreen.READER) {
                ReaderTopToolbar(
                    state = state,
                    onBackToLibrary = viewModel::backToLibrary,
                    onSelectTool = viewModel::selectTool,
                    onSelectColor = viewModel::selectColor,
                    onUpdateBrushSize = viewModel::updateBrushSize,
                    onUndo = viewModel::undoInk,
                    onRedo = viewModel::redoInk,
                    onTriggerParse = { viewModel.triggerMinerUParse(force = true) },
                    onSwitchEndpointProfile = viewModel::switchEndpointProfile,
                    onSwapPanes = viewModel::toggleSwapPanes,
                    onToggleRightPane = viewModel::toggleRightPaneCollapsed,
                    onOpenSettings = { viewModel.setShowSettings(true) }
                )
            }
        }
    ) { innerPadding ->
        when (state.currentScreen) {
            AppScreen.LIBRARY -> {
                LibraryScreen(
                    state = state,
                    onImportPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                    onOpenOnlineSearch = { viewModel.setShowOnlineSearch(true) },
                    onOpenDocument = viewModel::openDocument,
                    onSelectInspected = viewModel::selectInspectedDocument,
                    onFilterChange = viewModel::setLibraryFilter,
                    onTagFilterClick = viewModel::setSelectedTagFilter,
                    onSearchQueryChange = viewModel::setLibrarySearchQuery,
                    onSortOrderChange = viewModel::setLibrarySortOrder,
                    onCreateCollection = viewModel::createCollection,
                    onRenameCollection = viewModel::renameCollection,
                    onDeleteCollection = viewModel::deleteCollection,
                    onToggleStarred = viewModel::toggleStarred,
                    onSaveMetadata = viewModel::updateDocumentMetadata,
                    onAutoEnrichMetadata = viewModel::autoEnrichMetadata,
                    onDeleteDocument = viewModel::deleteDocument,
                    onSwitchEndpointProfile = viewModel::switchEndpointProfile,
                    onOpenSettings = { viewModel.setShowSettings(true) },
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppScreen.READER -> {
                ReaderDualPaneContent(
                    state = state,
                    onImportPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                    onJumpToPage = { pageIdx -> viewModel.jumpToPage(pageIdx) },
                    onVisiblePagesChanged = viewModel::onVisiblePagesChanged,
                    onStrokeCommitted = viewModel::onStrokeCommitted,
                    onStrokesErased = viewModel::onStrokesErased,
                    onNormalizedTap = viewModel::onPdfNormalizedTap,
                    onLassoCompleted = viewModel::onLassoCompleted,
                    onAdjustSplitRatioDelta = viewModel::adjustSplitRatioByDelta,
                    onSelectRightTab = viewModel::selectRightTab,
                    onTranslationBlockClicked = viewModel::onTranslationBlockClicked,
                    onRetranslatePage = viewModel::retranslateCurrentPage,
                    onSendQuestion = viewModel::sendChatQuestion,
                    onClearLassoAttachment = viewModel::clearLassoAttachment,
                    onClearChat = viewModel::clearChatHistory,
                    onCitationPageClick = viewModel::onChatCitationClicked,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }
        }
    }

    if (state.showSettingsDialog) {
        SettingsDialog(
            initialConfig = state.settings,
            onFetchModels = viewModel::fetchModelsForEndpoint,
            onDismiss = { viewModel.setShowSettings(false) },
            onSave = viewModel::saveSettings
        )
    }

    if (state.showOnlineSearchDialog) {
        OnlinePaperSearchDialog(
            query = state.onlineSearchQuery,
            source = state.onlineSearchSource,
            results = state.onlineSearchResults,
            isSearching = state.isSearchingOnline,
            downloadingPaperId = state.downloadingPaperId,
            onQueryChange = viewModel::updateOnlineSearchQuery,
            onSourceChange = viewModel::updateOnlineSearchSource,
            onSearch = viewModel::searchOnlinePapers,
            onDownloadAndImport = viewModel::downloadOnlinePaper,
            onDismiss = { viewModel.setShowOnlineSearch(false) }
        )
    }
}

@Composable
private fun ReaderDualPaneContent(
    state: WorkspaceUiState,
    onImportPdf: () -> Unit,
    onJumpToPage: (Int) -> Unit,
    onVisiblePagesChanged: (centerPage: Int, renderPages: List<Int>, targetWidthPx: Int) -> Unit,
    onStrokeCommitted: (com.paperreader.data.local.InkStrokeEntity) -> Unit,
    onStrokesErased: (List<String>) -> Unit,
    onNormalizedTap: (pageIdx: Int, nx: Float, ny: Float) -> Unit,
    onLassoCompleted: (pageIdx: Int, bbox: com.paperreader.domain.model.NormalizedBBox) -> Unit,
    onAdjustSplitRatioDelta: (Float) -> Unit,
    onSelectRightTab: (RightPaneTab) -> Unit,
    onTranslationBlockClicked: (String) -> Unit,
    onRetranslatePage: () -> Unit,
    onSendQuestion: (String) -> Unit,
    onClearLassoAttachment: () -> Unit,
    onClearChat: () -> Unit,
    onCitationPageClick: (Int, String?) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier) {
        val totalWidthPx = with(LocalDensity.current) { maxWidth.toPx() }.coerceAtLeast(1f)

        val pdfSection: @Composable (Modifier) -> Unit = { paneModifier ->
            Box(modifier = paneModifier) {
                PdfPane(
                    document = state.activeDocument,
                    currentPageIdx = state.currentPageIdx,
                    pageBitmaps = state.pageBitmaps,
                    pageSizes = state.pageSizes,
                    docStrokes = state.docStrokes,
                    toolConfig = state.toolConfig,
                    highlightTarget = state.highlightTarget,
                    scrollTargetPage = state.scrollTargetPage,
                    scrollTargetNormY = state.scrollTargetNormY,
                    scrollRequestToken = state.scrollRequestToken,
                    onImportPdfClick = onImportPdf,
                    onJumpToPage = onJumpToPage,
                    onVisiblePagesChanged = onVisiblePagesChanged,
                    onStrokeCommitted = onStrokeCommitted,
                    onStrokesErased = onStrokesErased,
                    onNormalizedTap = onNormalizedTap,
                    onLassoCompleted = onLassoCompleted
                )
            }
        }

        val aiSection: @Composable (Modifier) -> Unit = { paneModifier ->
            Column(
                modifier = paneModifier.background(MaterialTheme.colorScheme.surface)
            ) {
                TabRow(selectedTabIndex = state.activeRightTab.ordinal) {
                    RightPaneTab.entries.forEach { tab ->
                        Tab(
                            selected = state.activeRightTab == tab,
                            onClick = { onSelectRightTab(tab) },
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
                            onBlockClicked = onTranslationBlockClicked,
                            onRetranslatePage = onRetranslatePage
                        )
                    }

                    RightPaneTab.QA_CHAT -> {
                        ChatPanel(
                            messages = state.chatMessages,
                            toolCallStatus = state.toolCallStatus,
                            isSending = state.isSendingChat,
                            lassoAttachment = state.lassoAttachment,
                            onSendQuestion = onSendQuestion,
                            onClearLassoAttachment = onClearLassoAttachment,
                            onClearChat = onClearChat,
                            onCitationPageClick = onCitationPageClick
                        )
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxSize()) {
            if (state.isRightPaneCollapsed) {
                pdfSection(Modifier.fillMaxSize())
            } else if (!state.isPaneSwapped) {
                // Default: Left = PDF, Right = Translation/AI
                pdfSection(
                    Modifier
                        .weight(state.splitRatio)
                        .fillMaxHeight()
                )
                DraggableSplitDivider(
                    onDragDeltaPx = { dx ->
                        onAdjustSplitRatioDelta(dx / totalWidthPx)
                    }
                )
                aiSection(
                    Modifier
                        .weight(1f - state.splitRatio)
                        .fillMaxHeight()
                )
            } else {
                // Swapped: Left = Translation/AI, Right = PDF
                aiSection(
                    Modifier
                        .weight(1f - state.splitRatio)
                        .fillMaxHeight()
                )
                DraggableSplitDivider(
                    onDragDeltaPx = { dx ->
                        onAdjustSplitRatioDelta(-dx / totalWidthPx)
                    }
                )
                pdfSection(
                    Modifier
                        .weight(state.splitRatio)
                        .fillMaxHeight()
                )
            }
        }
    }
}

@Composable
private fun ReaderTopToolbar(
    state: WorkspaceUiState,
    onBackToLibrary: () -> Unit,
    onSelectTool: (InkTool) -> Unit,
    onSelectColor: (Int) -> Unit,
    onUpdateBrushSize: (Float) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onTriggerParse: () -> Unit,
    onSwitchEndpointProfile: (String) -> Unit,
    onSwapPanes: () -> Unit,
    onToggleRightPane: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var showEndpointMenu by remember { mutableStateOf(false) }
    Surface(
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Back to Zotero Library
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onBackToLibrary)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回论文库",
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "论文库",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Active Document Title
                Text(
                    text = state.activeDocument?.title ?: "PaperReader AI",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(140.dp)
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

                // Color Swatches & Brush Size Slider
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

                    val valueRange = if (state.toolConfig.tool == InkTool.HIGHLIGHTER) {
                        0.012f..0.040f
                    } else {
                        0.0018f..0.009f
                    }
                    Slider(
                        value = state.toolConfig.activeNormalizedSize.coerceIn(valueRange.start, valueRange.endInclusive),
                        onValueChange = onUpdateBrushSize,
                        valueRange = valueRange,
                        modifier = Modifier.width(82.dp)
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

                // MinerU Parse Status Pill
                if (state.activeDocument != null) {
                    ParseStatusChip(
                        status = state.activeDocument.parseStatus,
                        onClick = onTriggerParse
                    )
                }

                // Quick Endpoint Switcher Pill
                if (state.settings.profiles.isNotEmpty()) {
                    Box {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { showEndpointMenu = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(15.dp))
                                Text(
                                    text = state.settings.activeProfile?.name ?: "Endpoint",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(15.dp))
                            }
                        }
                        DropdownMenu(
                            expanded = showEndpointMenu,
                            onDismissRequest = { showEndpointMenu = false }
                        ) {
                            state.settings.profiles.forEach { profile ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (profile.id == state.settings.activeProfileId) "✓ ${profile.name}" else profile.name,
                                            fontWeight = if (profile.id == state.settings.activeProfileId) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        onSwitchEndpointProfile(profile.id)
                                        showEndpointMenu = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Swap Left/Right Panes Button
                StylusToolChip(
                    selected = state.isPaneSwapped,
                    icon = Icons.Default.SwapHoriz,
                    label = "互换左右",
                    onClick = onSwapPanes
                )

                // Collapse / Expand AI Pane
                IconButton(onClick = onToggleRightPane) {
                    Icon(
                        imageVector = if (state.isRightPaneCollapsed) Icons.Default.OpenInFull else Icons.Default.CloseFullscreen,
                        contentDescription = if (state.isRightPaneCollapsed) "展开译文/问答栏" else "收起译文/问答栏"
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
    val currentOnDragDelta by rememberUpdatedState(onDragDeltaPx)
    var isDragging by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxHeight()
            .width(16.dp)
            .background(
                if (isDragging) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { isDragging = true },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        currentOnDragDelta(dragAmount)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(5.dp)
                .height(if (isDragging) 64.dp else 48.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(
                    if (isDragging) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline
                )
        )
    }
}
