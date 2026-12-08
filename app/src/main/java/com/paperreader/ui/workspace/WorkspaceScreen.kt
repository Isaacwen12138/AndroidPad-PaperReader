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
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.PlayArrow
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
import com.paperreader.data.local.WhiteboardItemEntity
import com.paperreader.data.local.WhiteboardStrokeEntity
import com.paperreader.domain.model.EraserMode
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.RightPaneTab
import com.paperreader.ui.chat.ChatPanel
import com.paperreader.ui.library.LibraryScreen
import com.paperreader.ui.library.OnlinePaperSearchDialog
import com.paperreader.ui.pdf.PdfPane
import com.paperreader.ui.settings.SettingsDialog
import com.paperreader.ui.translation.TranslationPane
import com.paperreader.ui.whiteboard.WhiteboardPane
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

    // 论文阅读界面按系统返回键：先退出全屏白板，再回到论文库，而不是直接退出 App
    BackHandler(enabled = state.currentScreen == AppScreen.READER) {
        if (state.isWhiteboardFullscreen) {
            viewModel.toggleWhiteboardFullscreen()
        } else {
            viewModel.backToLibrary()
        }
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
                    onSelectEraserMode = viewModel::setEraserMode,
                    onSelectColor = viewModel::selectColor,
                    onUpdateBrushSize = viewModel::updateBrushSize,
                    onUndo = viewModel::undoInk,
                    onRedo = viewModel::redoInk,
                    onParseChipClick = viewModel::onParseChipClicked,
                    onOpenWhiteboardQuick = viewModel::openWhiteboardQuick,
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
                    onStrokesReplaced = viewModel::onStrokesReplaced,
                    onNormalizedTap = viewModel::onPdfNormalizedTap,
                    onLassoCompleted = viewModel::onLassoCompleted,
                    onTranslateSelection = viewModel::translatePendingSelection,
                    onPinSelectionToWhiteboard = viewModel::pinPendingSelectionToWhiteboard,
                    onAskAiSelection = viewModel::sendPendingSelectionToChat,
                    onDismissSelection = viewModel::dismissPendingSelection,
                    onDismissSnippetTranslation = viewModel::dismissSnippetTranslation,
                    onAdjustSplitRatioDelta = viewModel::adjustSplitRatioByDelta,
                    onSelectRightTab = viewModel::selectRightTab,
                    onTranslationBlockClicked = viewModel::onTranslationBlockClicked,
                    onRetranslatePage = viewModel::retranslateCurrentPage,
                    onSendQuestion = viewModel::sendChatQuestion,
                    onClearLassoAttachment = viewModel::clearLassoAttachment,
                    onClearChat = viewModel::clearChatHistory,
                    onCitationPageClick = viewModel::onChatCitationClicked,
                    onWbStrokeCommitted = viewModel::onWhiteboardStrokeCommitted,
                    onWbStrokesReplaced = viewModel::onWhiteboardStrokesReplaced,
                    onWbStrokesErased = viewModel::onWhiteboardStrokesErased,
                    onWbItemUpdated = viewModel::onWhiteboardItemUpdated,
                    onWbItemDeleted = viewModel::onWhiteboardItemDeleted,
                    onWbUndo = viewModel::undoWhiteboard,
                    onWbRedo = viewModel::redoWhiteboard,
                    onToggleWbFullscreen = viewModel::toggleWhiteboardFullscreen,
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
    onStrokesReplaced: (List<String>, List<com.paperreader.data.local.InkStrokeEntity>) -> Unit,
    onNormalizedTap: (pageIdx: Int, nx: Float, ny: Float) -> Unit,
    onLassoCompleted: (pageIdx: Int, bbox: com.paperreader.domain.model.NormalizedBBox) -> Unit,
    onTranslateSelection: () -> Unit,
    onPinSelectionToWhiteboard: () -> Unit,
    onAskAiSelection: () -> Unit,
    onDismissSelection: () -> Unit,
    onDismissSnippetTranslation: () -> Unit,
    onAdjustSplitRatioDelta: (Float) -> Unit,
    onSelectRightTab: (RightPaneTab) -> Unit,
    onTranslationBlockClicked: (String) -> Unit,
    onRetranslatePage: () -> Unit,
    onSendQuestion: (String) -> Unit,
    onClearLassoAttachment: () -> Unit,
    onClearChat: () -> Unit,
    onCitationPageClick: (Int, String?) -> Unit,
    onWbStrokeCommitted: (WhiteboardStrokeEntity) -> Unit,
    onWbStrokesReplaced: (List<String>, List<WhiteboardStrokeEntity>) -> Unit,
    onWbStrokesErased: (List<String>) -> Unit,
    onWbItemUpdated: (WhiteboardItemEntity) -> Unit,
    onWbItemDeleted: (String) -> Unit,
    onWbUndo: () -> Unit,
    onWbRedo: () -> Unit,
    onToggleWbFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (state.isWhiteboardFullscreen && state.activeDocument != null) {
        WhiteboardPane(
            docHash = state.activeDocument.docHash,
            items = state.whiteboardItems,
            strokes = state.whiteboardStrokes,
            toolConfig = state.toolConfig,
            canUndo = state.canUndoWhiteboard,
            canRedo = state.canRedoWhiteboard,
            isFullscreen = true,
            onStrokeCommitted = onWbStrokeCommitted,
            onStrokesReplaced = onWbStrokesReplaced,
            onStrokesErased = onWbStrokesErased,
            onItemUpdated = onWbItemUpdated,
            onItemDeleted = onWbItemDeleted,
            onJumpToPdfPage = { pageIdx ->
                onToggleWbFullscreen()
                onJumpToPage(pageIdx)
            },
            onUndo = onWbUndo,
            onRedo = onWbRedo,
            onToggleFullscreen = onToggleWbFullscreen,
            modifier = modifier.fillMaxSize()
        )
        return
    }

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
                    onStrokesReplaced = onStrokesReplaced,
                    onNormalizedTap = onNormalizedTap,
                    onLassoCompleted = onLassoCompleted,
                    pendingSelection = state.pendingSelection,
                    snippetTranslationText = state.snippetTranslationText,
                    isTranslatingSnippet = state.isTranslatingSnippet,
                    onTranslateSelection = onTranslateSelection,
                    onPinSelectionToWhiteboard = onPinSelectionToWhiteboard,
                    onAskAiSelection = onAskAiSelection,
                    onDismissSelection = onDismissSelection,
                    onDismissSnippetTranslation = onDismissSnippetTranslation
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

                    RightPaneTab.WHITEBOARD -> {
                        WhiteboardPane(
                            docHash = state.activeDocument?.docHash.orEmpty(),
                            items = state.whiteboardItems,
                            strokes = state.whiteboardStrokes,
                            toolConfig = state.toolConfig,
                            canUndo = state.canUndoWhiteboard,
                            canRedo = state.canRedoWhiteboard,
                            isFullscreen = false,
                            onStrokeCommitted = onWbStrokeCommitted,
                            onStrokesReplaced = onWbStrokesReplaced,
                            onStrokesErased = onWbStrokesErased,
                            onItemUpdated = onWbItemUpdated,
                            onItemDeleted = onWbItemDeleted,
                            onJumpToPdfPage = onJumpToPage,
                            onUndo = onWbUndo,
                            onRedo = onWbRedo,
                            onToggleFullscreen = onToggleWbFullscreen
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
    onSelectEraserMode: (EraserMode) -> Unit,
    onSelectColor: (Int) -> Unit,
    onUpdateBrushSize: (Float) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onParseChipClick: () -> Unit,
    onOpenWhiteboardQuick: () -> Unit,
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
                    label = "选区",
                    onClick = { onSelectTool(InkTool.LASSO) }
                )

                // Eraser Mode Toggle (Partial vs Whole Stroke)
                if (state.toolConfig.tool == InkTool.ERASER) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EraserMode.entries.forEach { mode ->
                            val selected = state.toolConfig.eraserMode == mode
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelectEraserMode(mode) }
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                // Color Swatches & Brush Size Slider (finer pen floor: 0.0005f..0.0080f)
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
                        0.009f..0.036f
                    } else {
                        0.0005f..0.0080f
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

                // Quick Whiteboard Launch / Fullscreen Toggle (Scheme C)
                StylusToolChip(
                    selected = state.activeRightTab == RightPaneTab.WHITEBOARD || state.isWhiteboardFullscreen,
                    icon = Icons.Default.DashboardCustomize,
                    label = if (state.isWhiteboardFullscreen) "退出白板" else "白板",
                    onClick = onOpenWhiteboardQuick
                )

                // MinerU Parse Status Pill (Manual start + Pause + Resume)
                if (state.activeDocument != null) {
                    ParseStatusChip(
                        status = state.activeDocument.parseStatus,
                        onClick = onParseChipClick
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
        ParseStatus.PARSING -> Triple(Color(0xFFDBEAFE), "解析中·点此暂停", Color(0xFF1E40AF))
        ParseStatus.PAUSED -> Triple(Color(0xFFFEF3C7), "已暂停·点此继续", Color(0xFF92400E))
        ParseStatus.FAILED -> Triple(Color(0xFFFEE2E2), "解析失败·重试", Color(0xFF991B1B))
        else -> Triple(Color(0xFFF1F5F9), "MinerU 解析", Color(0xFF334155))
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bg,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            when (status) {
                ParseStatus.PARSING -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 2.dp,
                        color = fg
                    )
                    Icon(Icons.Default.PauseCircleOutline, null, modifier = Modifier.size(14.dp), tint = fg)
                }
                ParseStatus.PAUSED -> Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(14.dp), tint = fg)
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
