package com.paperreader.ui.workspace

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.paperreader.data.local.ChatMessageEntity
import com.paperreader.data.local.CollectionEntity
import com.paperreader.data.local.DocumentEntity
import com.paperreader.data.local.InkStrokeEntity
import com.paperreader.data.local.PaperBlockEntity
import com.paperreader.data.local.ParseStatus
import com.paperreader.data.local.SettingsDataStore
import com.paperreader.data.local.WhiteboardItemEntity
import com.paperreader.data.local.WhiteboardStrokeEntity
import com.paperreader.data.remote.OnlineSearchSource
import com.paperreader.data.remote.OpenAiClient
import com.paperreader.data.repository.AiRepository
import com.paperreader.data.repository.DocumentRepository
import com.paperreader.data.repository.InkRepository
import com.paperreader.data.repository.WhiteboardRepository
import com.paperreader.domain.model.EraserMode
import com.paperreader.domain.model.HighlightTarget
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.InkToolConfig
import com.paperreader.domain.model.LassoAttachment
import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.domain.model.OnlinePaperItem
import com.paperreader.domain.model.RightPaneTab
import com.paperreader.domain.model.SettingsConfig
import com.paperreader.ui.pdf.PdfPageRenderer
import com.paperreader.ui.pdf.PdfPageSize
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject

enum class AppScreen {
    LIBRARY,
    READER
}

sealed interface LibraryFilter {
    data object All : LibraryFilter
    data object Starred : LibraryFilter
    data object Uncategorized : LibraryFilter
    data class ByCollection(val collectionId: String) : LibraryFilter
}

enum class LibrarySortOrder(val label: String) {
    RECENT_READ("最近阅读"),
    DATE_ADDED("添加时间"),
    TITLE("标题 A-Z"),
    YEAR("年份降序")
}

data class WorkspaceUiState(
    // App navigation: default to Zotero-style Library screen!
    val currentScreen: AppScreen = AppScreen.LIBRARY,

    // Zotero-style Library state
    val collections: List<CollectionEntity> = emptyList(),
    val documents: List<DocumentEntity> = emptyList(),
    val libraryFilter: LibraryFilter = LibraryFilter.All,
    val selectedTagFilter: String? = null,
    val librarySearchQuery: String = "",
    val librarySortOrder: LibrarySortOrder = LibrarySortOrder.RECENT_READ,
    val inspectedDocHash: String? = null,

    // Active Reader state
    val activeDocument: DocumentEntity? = null,
    val currentPageIdx: Int = 0,
    val pageBitmaps: Map<Int, Bitmap> = emptyMap(),
    val pageSizes: Map<Int, PdfPageSize> = emptyMap(),
    val pageBlocks: List<PaperBlockEntity> = emptyList(),
    val docStrokes: List<InkStrokeEntity> = emptyList(),
    val streamingTranslations: Map<String, String> = emptyMap(),
    val isTranslating: Boolean = false,
    val toolConfig: InkToolConfig = InkToolConfig(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,

    // Dual-pane layout (supports left/right swap + 30%-70% drag divider + collapse)
    val splitRatio: Float = 0.55f,
    val isPaneSwapped: Boolean = false,
    val isRightPaneCollapsed: Boolean = false,
    val activeRightTab: RightPaneTab = RightPaneTab.TRANSLATION,

    // Programmatic scroll & bidirectional highlight linking
    val highlightTarget: HighlightTarget? = null,
    val scrollToBlockId: String? = null,
    val scrollTriggerSeq: Long = 0L,
    val scrollTargetPage: Int = 0,
    val scrollTargetNormY: Float = 0f,
    val scrollRequestToken: Long = 0L,

    // AI Q&A & Unified Selection state
    val chatMessages: List<ChatMessageEntity> = emptyList(),
    val toolCallStatus: String? = null,
    val isSendingChat: Boolean = false,
    val lassoAttachment: LassoAttachment? = null,
    val pendingSelection: LassoAttachment? = null,
    val snippetTranslationText: String? = null,
    val isTranslatingSnippet: Boolean = false,

    // Infinite Whiteboard state (Scheme C)
    val whiteboardItems: List<WhiteboardItemEntity> = emptyList(),
    val whiteboardStrokes: List<WhiteboardStrokeEntity> = emptyList(),
    val canUndoWhiteboard: Boolean = false,
    val canRedoWhiteboard: Boolean = false,
    val isWhiteboardFullscreen: Boolean = false,

    // Online Search & Metadata Auto-Enrich
    val showOnlineSearchDialog: Boolean = false,
    val onlineSearchQuery: String = "",
    val onlineSearchSource: OnlineSearchSource = OnlineSearchSource.ALL,
    val onlineSearchResults: List<OnlinePaperItem> = emptyList(),
    val isSearchingOnline: Boolean = false,
    val downloadingPaperId: String? = null,
    val enrichingMetadataDocHash: String? = null,

    // Settings
    val settings: SettingsConfig = SettingsConfig(),
    val showSettingsDialog: Boolean = false
)

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val documentRepository: DocumentRepository,
    private val inkRepository: InkRepository,
    private val whiteboardRepository: WhiteboardRepository,
    private val aiRepository: AiRepository,
    private val openAiClient: OpenAiClient,
    private val pdfPageRenderer: PdfPageRenderer,
    private val settingsDataStore: SettingsDataStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(WorkspaceUiState())
    val uiState: StateFlow<WorkspaceUiState> = _uiState.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private var docObserveJob: Job? = null
    private var strokesObserveJob: Job? = null
    private var wbItemsObserveJob: Job? = null
    private var wbStrokesObserveJob: Job? = null
    private var pageBlocksObserveJob: Job? = null
    private var chatObserveJob: Job? = null
    private var renderPagesJob: Job? = null
    private var prefetchSizesJob: Job? = null
    private var parseJob: Job? = null
    private var translateJob: Job? = null
    private var snippetTranslateJob: Job? = null

    private var lastRenderedWidthPx: Int = 0

    init {
        viewModelScope.launch {
            settingsDataStore.settingsFlow.collectLatest { cfg ->
                _uiState.update { it.copy(settings = cfg) }
            }
        }
        viewModelScope.launch {
            settingsDataStore.isPaneSwappedFlow.collectLatest { swapped ->
                _uiState.update { it.copy(isPaneSwapped = swapped) }
            }
        }
        viewModelScope.launch {
            documentRepository.observeAllCollections().collectLatest { cols ->
                _uiState.update { it.copy(collections = cols) }
            }
        }
        viewModelScope.launch {
            documentRepository.observeAllDocuments().collectLatest { docs ->
                _uiState.update { state ->
                    val inspected = state.inspectedDocHash?.takeIf { hash -> docs.any { it.docHash == hash } }
                        ?: docs.firstOrNull()?.docHash
                    state.copy(documents = docs, inspectedDocHash = inspected)
                }
            }
        }
    }

    // --- Zotero Library Operations ---

    fun setLibraryFilter(filter: LibraryFilter) {
        _uiState.update { it.copy(libraryFilter = filter) }
    }

    fun setSelectedTagFilter(tag: String?) {
        _uiState.update { state ->
            state.copy(selectedTagFilter = if (state.selectedTagFilter == tag) null else tag)
        }
    }

    fun setLibrarySearchQuery(query: String) {
        _uiState.update { it.copy(librarySearchQuery = query) }
    }

    fun setLibrarySortOrder(order: LibrarySortOrder) {
        _uiState.update { it.copy(librarySortOrder = order) }
    }

    fun selectInspectedDocument(docHash: String?) {
        _uiState.update { it.copy(inspectedDocHash = docHash) }
    }

    fun createCollection(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val col = documentRepository.createCollection(name)
            _uiState.update { it.copy(libraryFilter = LibraryFilter.ByCollection(col.collectionId)) }
            _snackbarEvents.tryEmit("已创建文件夹「${col.name}」")
        }
    }

    fun renameCollection(collectionId: String, newName: String) {
        viewModelScope.launch {
            documentRepository.renameCollection(collectionId, newName)
        }
    }

    fun deleteCollection(collectionId: String) {
        viewModelScope.launch {
            documentRepository.deleteCollection(collectionId)
            _uiState.update { state ->
                val filter = state.libraryFilter
                val resetFilter = if (filter is LibraryFilter.ByCollection && filter.collectionId == collectionId) {
                    LibraryFilter.All
                } else filter
                state.copy(libraryFilter = resetFilter)
            }
            _snackbarEvents.tryEmit("已删除文件夹（文献已移至未分类）")
        }
    }

    fun toggleStarred(doc: DocumentEntity) {
        viewModelScope.launch {
            documentRepository.toggleStarred(doc.docHash, !doc.isStarred)
        }
    }

    fun assignToCollection(docHash: String, collectionId: String?) {
        viewModelScope.launch {
            documentRepository.assignToCollection(docHash, collectionId)
        }
    }

    fun updateDocumentMetadata(
        docHash: String,
        title: String,
        authors: String,
        venue: String,
        year: String,
        doi: String,
        tags: List<String>,
        collectionId: String?,
        notes: String
    ) {
        viewModelScope.launch {
            documentRepository.updateDocumentMetadata(
                docHash = docHash,
                title = title,
                authors = authors,
                venue = venue,
                year = year,
                doi = doi,
                tags = tags,
                collectionId = collectionId,
                notes = notes
            )
            _snackbarEvents.tryEmit("文献元数据已保存")
        }
    }

    fun deleteDocument(docHash: String) {
        viewModelScope.launch {
            if (_uiState.value.activeDocument?.docHash == docHash) {
                backToLibrary()
                _uiState.update { it.copy(activeDocument = null, pageBitmaps = emptyMap()) }
            }
            documentRepository.deleteDocument(docHash)
            _snackbarEvents.tryEmit("已删除论文及相关批注")
        }
    }

    fun importPdf(uri: Uri, openImmediately: Boolean = false) {
        val targetCollectionId = (_uiState.value.libraryFilter as? LibraryFilter.ByCollection)?.collectionId
        viewModelScope.launch {
            runCatching {
                documentRepository.importPdf(uri, targetCollectionId = targetCollectionId)
            }.onSuccess { doc ->
                _uiState.update { it.copy(inspectedDocHash = doc.docHash) }
                if (openImmediately) {
                    openDocument(doc)
                } else {
                    _snackbarEvents.tryEmit("已导入《${doc.title}》（共 ${doc.pageCount} 页）")
                }
                if (doc.authors.isBlank() || doc.year.isBlank()) {
                    viewModelScope.launch {
                        documentRepository.autoEnrichMetadata(doc.docHash)
                    }
                }
            }.onFailure { err ->
                _snackbarEvents.tryEmit("导入 PDF 失败: ${err.message}")
            }
        }
    }

    fun backToLibrary() {
        _uiState.update { it.copy(currentScreen = AppScreen.LIBRARY) }
    }

    // --- Open Document in Reader ---

    fun openDocument(doc: DocumentEntity) {
        val sameDoc = _uiState.value.activeDocument?.docHash == doc.docHash &&
            _uiState.value.pageBitmaps.isNotEmpty()
        if (sameDoc) {
            _uiState.update { it.copy(currentScreen = AppScreen.READER) }
            return
        }

        val targetPage = doc.lastReadPage.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        lastRenderedWidthPx = 0

        _uiState.update {
            it.copy(
                currentScreen = AppScreen.READER,
                activeDocument = doc,
                currentPageIdx = targetPage,
                pageBitmaps = emptyMap(),
                pageSizes = emptyMap(),
                pageBlocks = emptyList(),
                docStrokes = emptyList(),
                streamingTranslations = emptyMap(),
                highlightTarget = null,
                lassoAttachment = null,
                pendingSelection = null,
                snippetTranslationText = null,
                isTranslatingSnippet = false,
                isWhiteboardFullscreen = false,
                whiteboardItems = emptyList(),
                whiteboardStrokes = emptyList(),
                canUndo = inkRepository.canUndo(doc.docHash),
                canRedo = inkRepository.canRedo(doc.docHash),
                canUndoWhiteboard = whiteboardRepository.canUndo(doc.docHash),
                canRedoWhiteboard = whiteboardRepository.canRedo(doc.docHash),
                scrollTargetPage = targetPage,
                scrollTargetNormY = 0f,
                scrollRequestToken = System.currentTimeMillis()
            )
        }

        docObserveJob?.cancel()
        docObserveJob = viewModelScope.launch {
            documentRepository.observeDocument(doc.docHash).collectLatest { fresh ->
                if (fresh != null) {
                    val justFinishedParse = _uiState.value.activeDocument?.parseStatus != ParseStatus.DONE &&
                        fresh.parseStatus == ParseStatus.DONE
                    _uiState.update { it.copy(activeDocument = fresh) }
                    if (justFinishedParse) {
                        schedulePageTranslation(fresh.docHash, _uiState.value.currentPageIdx)
                    }
                }
            }
        }

        strokesObserveJob?.cancel()
        strokesObserveJob = viewModelScope.launch {
            inkRepository.observeDocStrokes(doc.docHash).collectLatest { allStrokes ->
                _uiState.update {
                    it.copy(
                        docStrokes = allStrokes,
                        canUndo = inkRepository.canUndo(doc.docHash),
                        canRedo = inkRepository.canRedo(doc.docHash)
                    )
                }
            }
        }

        chatObserveJob?.cancel()
        chatObserveJob = viewModelScope.launch {
            aiRepository.observeChatMessages(doc.docHash).collectLatest { msgs ->
                _uiState.update { it.copy(chatMessages = msgs) }
            }
        }

        wbItemsObserveJob?.cancel()
        wbItemsObserveJob = viewModelScope.launch {
            whiteboardRepository.observeItems(doc.docHash).collectLatest { wbItems ->
                _uiState.update { it.copy(whiteboardItems = wbItems) }
            }
        }

        wbStrokesObserveJob?.cancel()
        wbStrokesObserveJob = viewModelScope.launch {
            whiteboardRepository.observeStrokes(doc.docHash).collectLatest { wbStrokes ->
                _uiState.update {
                    it.copy(
                        whiteboardStrokes = wbStrokes,
                        canUndoWhiteboard = whiteboardRepository.canUndo(doc.docHash),
                        canRedoWhiteboard = whiteboardRepository.canRedo(doc.docHash)
                    )
                }
            }
        }

        // Preload page aspect ratios asynchronously for smooth multi-page vertical layout
        prefetchSizesJob?.cancel()
        prefetchSizesJob = viewModelScope.launch {
            val pdfFile = File(doc.fileUri)
            if (!pdfFile.exists()) return@launch
            val loaded = mutableMapOf<Int, PdfPageSize>()
            val limit = doc.pageCount.coerceAtMost(200)
            for (p in 0 until limit) {
                runCatching {
                    loaded[p] = pdfPageRenderer.getPageSize(pdfFile, p)
                }
                if (p == targetPage || p % 10 == 9 || p == limit - 1) {
                    _uiState.update { it.copy(pageSizes = it.pageSizes + loaded) }
                }
            }
        }

        observePageBlocksFor(doc.docHash, targetPage)
        renderPages(
            doc = doc,
            pages = listOf(targetPage, targetPage + 1, targetPage - 1)
                .filter { it in 0 until doc.pageCount }
                .distinct(),
            targetWidthPx = 1280
        )

        if (doc.parseStatus == ParseStatus.DONE) {
            schedulePageTranslation(doc.docHash, targetPage)
        }
    }

    /**
     * 连续纵向滚动时由 PdfAnnotationSurfaceView 回调当前中心页与可见缓冲页列表
     */
    fun onVisiblePagesChanged(centerPage: Int, renderPages: List<Int>, targetWidthPx: Int) {
        val doc = _uiState.value.activeDocument ?: return
        val safeCenter = centerPage.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))

        if (safeCenter != _uiState.value.currentPageIdx) {
            _uiState.update {
                it.copy(
                    currentPageIdx = safeCenter,
                    streamingTranslations = emptyMap()
                )
            }
            viewModelScope.launch {
                documentRepository.updateLastReadPage(doc.docHash, safeCenter)
            }
            observePageBlocksFor(doc.docHash, safeCenter)
            if (doc.parseStatus == ParseStatus.DONE) {
                schedulePageTranslation(doc.docHash, safeCenter)
            }
        }

        renderPages(doc = doc, pages = renderPages, targetWidthPx = targetWidthPx)
    }

    fun jumpToPage(pageIdx: Int, normalizedY: Float = 0f) {
        val doc = _uiState.value.activeDocument ?: return
        val clamped = pageIdx.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        _uiState.update {
            it.copy(
                currentPageIdx = clamped,
                scrollTargetPage = clamped,
                scrollTargetNormY = normalizedY,
                scrollRequestToken = System.currentTimeMillis()
            )
        }
        viewModelScope.launch {
            documentRepository.updateLastReadPage(doc.docHash, clamped)
        }
        observePageBlocksFor(doc.docHash, clamped)
        if (doc.parseStatus == ParseStatus.DONE) {
            schedulePageTranslation(doc.docHash, clamped)
        }
    }

    private fun observePageBlocksFor(docHash: String, pageIdx: Int) {
        pageBlocksObserveJob?.cancel()
        pageBlocksObserveJob = viewModelScope.launch {
            documentRepository.observePageBlocks(docHash, pageIdx).collectLatest { blocks ->
                _uiState.update { it.copy(pageBlocks = blocks) }
            }
        }
    }

    private fun renderPages(doc: DocumentEntity, pages: List<Int>, targetWidthPx: Int) {
        val file = File(doc.fileUri)
        if (!file.exists() || pages.isEmpty()) return

        val widthChangedSignificantly = kotlin.math.abs(targetWidthPx - lastRenderedWidthPx) >= 240
        val existingBitmaps = _uiState.value.pageBitmaps
        val pagesToRender = if (widthChangedSignificantly) {
            pages
        } else {
            pages.filter { idx -> existingBitmaps[idx]?.isRecycled != false }
        }
        if (pagesToRender.isEmpty()) return

        renderPagesJob?.cancel()
        renderPagesJob = viewModelScope.launch {
            lastRenderedWidthPx = targetWidthPx
            for (p in pagesToRender) {
                if (p !in 0 until doc.pageCount) continue
                runCatching {
                    pdfPageRenderer.renderPage(file, p, targetWidthPx)
                }.onSuccess { (bmp, size) ->
                    _uiState.update { state ->
                        // Keep bitmaps near currently visible range to control memory usage
                        val keepSet = (pages + listOf(p)).toSet()
                        val pruned = state.pageBitmaps.filterKeys { k ->
                            k in keepSet || kotlin.math.abs(k - state.currentPageIdx) <= 3
                        } + (p to bmp)
                        state.copy(
                            pageBitmaps = pruned,
                            pageSizes = state.pageSizes + (p to size)
                        )
                    }
                }
            }
        }
    }

    fun onParseChipClicked() {
        val doc = _uiState.value.activeDocument ?: return
        when (doc.parseStatus) {
            ParseStatus.PARSING -> pauseMinerUParse()
            ParseStatus.PAUSED -> triggerMinerUParseForDoc(doc.docHash, force = false)
            ParseStatus.DONE -> triggerMinerUParseForDoc(doc.docHash, force = true)
            else -> triggerMinerUParseForDoc(doc.docHash, force = false)
        }
    }

    fun pauseMinerUParse() {
        val doc = _uiState.value.activeDocument ?: return
        parseJob?.cancel()
        parseJob = null
        viewModelScope.launch {
            documentRepository.pauseMinerUParse(doc.docHash)
            _snackbarEvents.tryEmit("已暂停 MinerU 解析，随时可点击继续")
        }
    }

    fun triggerMinerUParse(force: Boolean = true) {
        val doc = _uiState.value.activeDocument ?: return
        triggerMinerUParseForDoc(doc.docHash, force = force)
    }

    private fun triggerMinerUParseForDoc(docHash: String, force: Boolean) {
        parseJob?.cancel()
        parseJob = viewModelScope.launch {
            val result = documentRepository.parseDocumentWithMinerU(docHash, force = force)
            result.onSuccess { count ->
                _snackbarEvents.tryEmit("MinerU 解析完成，共提取 $count 个结构化块")
                if (_uiState.value.activeDocument?.docHash == docHash) {
                    schedulePageTranslation(docHash, _uiState.value.currentPageIdx)
                }
            }.onFailure { err ->
                _snackbarEvents.tryEmit(err.message ?: "MinerU 解析失败")
            }
        }
    }

    fun schedulePageTranslation(docHash: String, pageIdx: Int) {
        val doc = _uiState.value.activeDocument ?: return
        if (!_uiState.value.settings.isTranslateConfigured) return

        translateJob?.cancel()
        translateJob = viewModelScope.launch {
            _uiState.update { it.copy(isTranslating = true) }
            try {
                aiRepository.translatePageIfNeeded(
                    docHash = docHash,
                    pageIdx = pageIdx,
                    onBlockStreaming = { blockId, partial ->
                        _uiState.update { state ->
                            state.copy(streamingTranslations = state.streamingTranslations + (blockId to partial))
                        }
                    },
                    onBlockCompleted = { blockId, _ ->
                        _uiState.update { state ->
                            state.copy(streamingTranslations = state.streamingTranslations - blockId)
                        }
                    }
                )
            } finally {
                _uiState.update { it.copy(isTranslating = false) }
            }

            val nextPage = pageIdx + 1
            if (nextPage < doc.pageCount) {
                runCatching {
                    aiRepository.translatePageIfNeeded(docHash = docHash, pageIdx = nextPage)
                }
            }
        }
    }

    fun retranslateCurrentPage() {
        val doc = _uiState.value.activeDocument ?: return
        if (!_uiState.value.settings.isTranslateConfigured) {
            _snackbarEvents.tryEmit("请先在设置页配置翻译模型 API Key")
            _uiState.update { it.copy(showSettingsDialog = true) }
            return
        }
        schedulePageTranslation(doc.docHash, _uiState.value.currentPageIdx)
    }

    // --- Ink & Tool Controls ---

    fun selectTool(tool: InkTool) {
        _uiState.update { it.copy(toolConfig = it.toolConfig.copy(tool = tool)) }
    }

    fun setEraserMode(mode: EraserMode) {
        _uiState.update { it.copy(toolConfig = it.toolConfig.copy(eraserMode = mode)) }
    }

    fun selectColor(colorArgb: Int) {
        _uiState.update { state ->
            val cfg = state.toolConfig
            val updated = if (cfg.tool == InkTool.HIGHLIGHTER) {
                cfg.copy(highlighterColorArgb = colorArgb)
            } else {
                cfg.copy(penColorArgb = colorArgb)
            }
            state.copy(toolConfig = updated)
        }
    }

    fun updateBrushSize(normalizedSize: Float) {
        _uiState.update { state ->
            val cfg = state.toolConfig
            val updated = when (cfg.tool) {
                InkTool.HIGHLIGHTER -> cfg.copy(highlighterSizeNormalized = normalizedSize)
                InkTool.ERASER -> cfg.copy(eraserRadiusNormalized = normalizedSize)
                else -> cfg.copy(penSizeNormalized = normalizedSize)
            }
            state.copy(toolConfig = updated)
        }
    }

    fun onStrokeCommitted(entity: InkStrokeEntity) {
        viewModelScope.launch {
            inkRepository.saveStroke(entity)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(entity.docHash),
                    canRedo = inkRepository.canRedo(entity.docHash)
                )
            }
        }
    }

    fun onStrokesErased(strokeIds: List<String>) {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            inkRepository.eraseStrokes(doc.docHash, strokeIds)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(doc.docHash),
                    canRedo = inkRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    fun onStrokesReplaced(removedIds: List<String>, addedStrokes: List<InkStrokeEntity>) {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            inkRepository.replaceStrokes(doc.docHash, removedIds, addedStrokes)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(doc.docHash),
                    canRedo = inkRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    fun undoInk() {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            inkRepository.undo(doc.docHash)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(doc.docHash),
                    canRedo = inkRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    fun redoInk() {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            inkRepository.redo(doc.docHash)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(doc.docHash),
                    canRedo = inkRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    // --- Bidirectional PDF <-> Translation / Chat Linking ---

    fun onPdfNormalizedTap(pageIdx: Int, nx: Float, ny: Float) {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            if (pageIdx != _uiState.value.currentPageIdx) {
                _uiState.update { it.copy(currentPageIdx = pageIdx) }
                observePageBlocksFor(doc.docHash, pageIdx)
            }
            val blocks = documentRepository.getPageBlocks(doc.docHash, pageIdx)
            val hit = blocks
                .mapNotNull { block ->
                    val bbox = NormalizedBBox.parseJson(block.bboxJson) ?: return@mapNotNull null
                    if (bbox.contains(nx, ny)) block to bbox else null
                }
                .minByOrNull { (_, bbox) -> bbox.area() }
                ?: return@launch

            val (block, bbox) = hit
            _uiState.update {
                it.copy(
                    isRightPaneCollapsed = false,
                    activeRightTab = RightPaneTab.TRANSLATION,
                    scrollToBlockId = block.blockId,
                    scrollTriggerSeq = System.currentTimeMillis(),
                    highlightTarget = HighlightTarget(
                        blockId = block.blockId,
                        pageIdx = block.pageIdx,
                        bbox = bbox
                    )
                )
            }
        }
    }

    fun onTranslationBlockClicked(blockId: String) {
        viewModelScope.launch {
            val block = documentRepository.getBlockById(blockId) ?: return@launch
            val bbox = NormalizedBBox.parseJson(block.bboxJson) ?: return@launch
            _uiState.update {
                it.copy(
                    currentPageIdx = block.pageIdx,
                    scrollTargetPage = block.pageIdx,
                    scrollTargetNormY = bbox.y0,
                    scrollRequestToken = System.currentTimeMillis(),
                    highlightTarget = HighlightTarget(
                        blockId = block.blockId,
                        pageIdx = block.pageIdx,
                        bbox = bbox
                    )
                )
            }
        }
    }

    fun onChatCitationClicked(pageIdx0Based: Int, blockId: String?) {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            val safePage = pageIdx0Based.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
            val block = if (!blockId.isNullOrBlank()) {
                documentRepository.getBlockById(blockId)
            } else {
                documentRepository.getPageBlocks(doc.docHash, safePage).firstOrNull()
            }
            val bbox = NormalizedBBox.parseJson(block?.bboxJson)
            _uiState.update {
                it.copy(
                    currentPageIdx = safePage,
                    scrollTargetPage = safePage,
                    scrollTargetNormY = bbox?.y0 ?: 0f,
                    scrollRequestToken = System.currentTimeMillis(),
                    highlightTarget = if (block != null && bbox != null) {
                        HighlightTarget(blockId = block.blockId, pageIdx = block.pageIdx, bbox = bbox)
                    } else null
                )
            }
            observePageBlocksFor(doc.docHash, safePage)
        }
    }

    // --- AI Lasso & Q&A ---

    fun onLassoCompleted(pageIdx: Int, bbox: NormalizedBBox) {
        val doc = _uiState.value.activeDocument ?: return
        val pdfFile = File(doc.fileUri)
        if (!pdfFile.exists()) return

        viewModelScope.launch {
            runCatching {
                val cropped = pdfPageRenderer.renderRegionBitmap(pdfFile, pageIdx, bbox)
                val outFile = withContext(Dispatchers.IO) {
                    val dir = File(appContext.filesDir, "papers/${doc.docHash}/lasso").apply { mkdirs() }
                    val file = File(dir, "lasso_p${pageIdx}_${System.currentTimeMillis()}.png")
                    FileOutputStream(file).use { fos ->
                        cropped.compress(Bitmap.CompressFormat.PNG, 95, fos)
                    }
                    cropped.recycle()
                    file
                }
                val pageBlocks = documentRepository.getPageBlocks(doc.docHash, pageIdx)
                val overlapping = pageBlocks.filter { block ->
                    NormalizedBBox.parseJson(block.bboxJson)?.intersects(bbox) == true
                }
                LassoAttachment(
                    docHash = doc.docHash,
                    pageIdx = pageIdx,
                    bbox = bbox,
                    imagePath = outFile.absolutePath,
                    matchedText = overlapping.joinToString("\n") { it.rawContent },
                    matchedBlockIds = overlapping.map { it.blockId }
                )
            }.onSuccess { attachment ->
                _uiState.update {
                    it.copy(
                        pendingSelection = attachment,
                        snippetTranslationText = null,
                        isTranslatingSnippet = false
                    )
                }
            }.onFailure { err ->
                _snackbarEvents.tryEmit("选区裁切失败: ${err.message}")
            }
        }
    }

    fun dismissPendingSelection() {
        _uiState.update { it.copy(pendingSelection = null) }
    }

    fun dismissSnippetTranslation() {
        snippetTranslateJob?.cancel()
        _uiState.update { it.copy(snippetTranslationText = null, isTranslatingSnippet = false) }
    }

    fun sendPendingSelectionToChat() {
        val sel = _uiState.value.pendingSelection ?: return
        _uiState.update {
            it.copy(
                pendingSelection = null,
                lassoAttachment = sel,
                isRightPaneCollapsed = false,
                isWhiteboardFullscreen = false,
                activeRightTab = RightPaneTab.QA_CHAT
            )
        }
        _snackbarEvents.tryEmit("已将第 ${sel.pageIdx + 1} 页选区附加至 AI 问答输入框")
    }

    fun translatePendingSelection() {
        val sel = _uiState.value.pendingSelection ?: return
        val doc = _uiState.value.activeDocument ?: return
        snippetTranslateJob?.cancel()
        _uiState.update {
            it.copy(
                pendingSelection = null,
                snippetTranslationText = "",
                isTranslatingSnippet = true
            )
        }
        snippetTranslateJob = viewModelScope.launch {
            val result = aiRepository.translateSnippet(
                docHash = doc.docHash,
                rawText = sel.matchedText,
                imagePath = sel.imagePath,
                onStreaming = { partial ->
                    _uiState.update { it.copy(snippetTranslationText = partial) }
                }
            )
            _uiState.update { it.copy(isTranslatingSnippet = false) }
            result.onFailure { err ->
                _uiState.update { it.copy(snippetTranslationText = null) }
                _snackbarEvents.tryEmit("片段翻译失败: ${err.message}")
            }
        }
    }

    fun pinPendingSelectionToWhiteboard() {
        val sel = _uiState.value.pendingSelection ?: return
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            val (cardW, cardH) = withContext(Dispatchers.IO) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(sel.imagePath, opts)
                val w = opts.outWidth.coerceAtLeast(1)
                val h = opts.outHeight.coerceAtLeast(1)
                val baseW = 420f
                val aspect = (h.toFloat() / w.toFloat()).coerceIn(0.25f, 2.8f)
                baseW to (baseW * aspect)
            }
            val existing = _uiState.value.whiteboardItems
            val offsetY = existing.maxOfOrNull { it.worldY + it.worldHeight + 36f } ?: 40f
            whiteboardRepository.addExcerptCard(
                docHash = doc.docHash,
                pageIdx = sel.pageIdx,
                bboxJson = sel.bbox.toJsonArrayString(),
                imagePath = sel.imagePath,
                worldX = 40f,
                worldY = offsetY,
                worldWidth = cardW,
                worldHeight = cardH
            )
            _uiState.update {
                it.copy(
                    pendingSelection = null,
                    isRightPaneCollapsed = false,
                    activeRightTab = RightPaneTab.WHITEBOARD
                )
            }
            _snackbarEvents.tryEmit("已贴到无界白板，可自由拖拽卡片与手写批注")
        }
    }

    // --- Infinite Whiteboard Actions ---

    fun openWhiteboardQuick() {
        _uiState.update { state ->
            if (state.activeRightTab == RightPaneTab.WHITEBOARD && !state.isRightPaneCollapsed) {
                state.copy(isWhiteboardFullscreen = !state.isWhiteboardFullscreen)
            } else {
                state.copy(
                    activeRightTab = RightPaneTab.WHITEBOARD,
                    isRightPaneCollapsed = false
                )
            }
        }
    }

    fun toggleWhiteboardFullscreen() {
        _uiState.update { it.copy(isWhiteboardFullscreen = !it.isWhiteboardFullscreen) }
    }

    fun onWhiteboardStrokeCommitted(entity: WhiteboardStrokeEntity) {
        viewModelScope.launch {
            whiteboardRepository.saveStroke(entity)
            _uiState.update {
                it.copy(
                    canUndoWhiteboard = whiteboardRepository.canUndo(entity.docHash),
                    canRedoWhiteboard = whiteboardRepository.canRedo(entity.docHash)
                )
            }
        }
    }

    fun onWhiteboardStrokesReplaced(removedIds: List<String>, added: List<WhiteboardStrokeEntity>) {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            whiteboardRepository.replaceStrokes(doc.docHash, removedIds, added)
            _uiState.update {
                it.copy(
                    canUndoWhiteboard = whiteboardRepository.canUndo(doc.docHash),
                    canRedoWhiteboard = whiteboardRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    fun onWhiteboardStrokesErased(strokeIds: List<String>) {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            whiteboardRepository.eraseStrokes(doc.docHash, strokeIds)
            _uiState.update {
                it.copy(
                    canUndoWhiteboard = whiteboardRepository.canUndo(doc.docHash),
                    canRedoWhiteboard = whiteboardRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    fun onWhiteboardItemUpdated(item: WhiteboardItemEntity) {
        viewModelScope.launch {
            whiteboardRepository.updateItem(item)
        }
    }

    fun onWhiteboardItemDeleted(itemId: String) {
        viewModelScope.launch {
            whiteboardRepository.deleteItem(itemId)
        }
    }

    fun undoWhiteboard() {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            whiteboardRepository.undo(doc.docHash)
            _uiState.update {
                it.copy(
                    canUndoWhiteboard = whiteboardRepository.canUndo(doc.docHash),
                    canRedoWhiteboard = whiteboardRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    fun redoWhiteboard() {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            whiteboardRepository.redo(doc.docHash)
            _uiState.update {
                it.copy(
                    canUndoWhiteboard = whiteboardRepository.canUndo(doc.docHash),
                    canRedoWhiteboard = whiteboardRepository.canRedo(doc.docHash)
                )
            }
        }
    }

    fun clearLassoAttachment() {
        _uiState.update { it.copy(lassoAttachment = null) }
    }

    fun sendChatQuestion(question: String) {
        val doc = _uiState.value.activeDocument ?: return
        if (!_uiState.value.settings.isChatConfigured) {
            _snackbarEvents.tryEmit("请先在设置页配置问答模型 API Key")
            _uiState.update { it.copy(showSettingsDialog = true) }
            return
        }

        val attachment = _uiState.value.lassoAttachment
        _uiState.update {
            it.copy(
                isSendingChat = true,
                lassoAttachment = null,
                toolCallStatus = "正在分析问题…"
            )
        }

        viewModelScope.launch {
            val result = aiRepository.askQuestion(
                docHash = doc.docHash,
                currentPageIdx = _uiState.value.currentPageIdx,
                question = question,
                lassoAttachment = attachment,
                onToolStatus = { status ->
                    _uiState.update { it.copy(toolCallStatus = status) }
                }
            )
            _uiState.update { it.copy(isSendingChat = false, toolCallStatus = null) }
            result.onFailure { err ->
                _snackbarEvents.tryEmit("AI 问答失败: ${err.message}")
            }
        }
    }

    fun clearChatHistory() {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            aiRepository.clearChat(doc.docHash)
        }
    }

    // --- Layout & Settings Controls ---

    fun updateSplitRatio(newRatio: Float) {
        _uiState.update { it.copy(splitRatio = newRatio.coerceIn(0.22f, 0.78f)) }
    }

    fun adjustSplitRatioByDelta(deltaRatio: Float) {
        _uiState.update { state ->
            state.copy(splitRatio = (state.splitRatio + deltaRatio).coerceIn(0.22f, 0.78f))
        }
    }

    fun toggleSwapPanes() {
        val next = !_uiState.value.isPaneSwapped
        _uiState.update { it.copy(isPaneSwapped = next) }
        viewModelScope.launch {
            settingsDataStore.setPaneSwapped(next)
        }
    }

    fun toggleRightPaneCollapsed() {
        _uiState.update { it.copy(isRightPaneCollapsed = !it.isRightPaneCollapsed) }
    }

    fun selectRightTab(tab: RightPaneTab) {
        _uiState.update { it.copy(activeRightTab = tab, isRightPaneCollapsed = false) }
    }

    fun setShowSettings(show: Boolean) {
        _uiState.update { it.copy(showSettingsDialog = show) }
    }

    fun saveSettings(config: SettingsConfig) {
        viewModelScope.launch {
            settingsDataStore.updateSettings(config)
            _snackbarEvents.tryEmit("配置已保存")
        }
    }

    fun switchEndpointProfile(profileId: String) {
        viewModelScope.launch {
            settingsDataStore.switchActiveProfile(profileId)
            val targetName = _uiState.value.settings.profiles.firstOrNull { it.id == profileId }?.name.orEmpty()
            if (targetName.isNotBlank()) {
                _snackbarEvents.tryEmit("已切换 Endpoint 至「$targetName」")
            }
        }
    }

    suspend fun fetchModelsForEndpoint(baseUrl: String, apiKey: String): Result<List<String>> {
        return openAiClient.fetchModels(baseUrl, apiKey)
    }

    // --- Online Paper Search (arXiv / Semantic Scholar / CrossRef) & Auto Metadata ---

    fun setShowOnlineSearch(show: Boolean) {
        _uiState.update { it.copy(showOnlineSearchDialog = show) }
    }

    fun updateOnlineSearchQuery(query: String) {
        _uiState.update { it.copy(onlineSearchQuery = query) }
    }

    fun updateOnlineSearchSource(source: OnlineSearchSource) {
        _uiState.update { it.copy(onlineSearchSource = source) }
        if (_uiState.value.onlineSearchQuery.isNotBlank()) {
            searchOnlinePapers()
        }
    }

    fun searchOnlinePapers() {
        val q = _uiState.value.onlineSearchQuery.trim()
        if (q.isEmpty()) return
        val src = _uiState.value.onlineSearchSource
        viewModelScope.launch {
            _uiState.update { it.copy(isSearchingOnline = true) }
            runCatching {
                documentRepository.searchOnlinePapers(q, src)
            }.onSuccess { list ->
                _uiState.update { it.copy(onlineSearchResults = list, isSearchingOnline = false) }
                if (list.isEmpty()) {
                    _snackbarEvents.tryEmit("未找到匹配论文，可换英文关键词或点击在 Google Scholar 打开")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isSearchingOnline = false) }
                _snackbarEvents.tryEmit("在线搜索失败: ${err.message}")
            }
        }
    }

    fun downloadOnlinePaper(item: OnlinePaperItem, openImmediately: Boolean) {
        val targetColId = (_uiState.value.libraryFilter as? LibraryFilter.ByCollection)?.collectionId
        viewModelScope.launch {
            _uiState.update { it.copy(downloadingPaperId = item.id) }
            runCatching {
                documentRepository.downloadAndImportOnlinePaper(item, targetCollectionId = targetColId)
            }.onSuccess { doc ->
                _uiState.update {
                    it.copy(
                        downloadingPaperId = null,
                        inspectedDocHash = doc.docHash,
                        showOnlineSearchDialog = !openImmediately && it.showOnlineSearchDialog
                    )
                }
                if (openImmediately) {
                    openDocument(doc)
                } else {
                    _snackbarEvents.tryEmit("已下载《${doc.title}》并加入论文库")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(downloadingPaperId = null) }
                _snackbarEvents.tryEmit("下载失败: ${err.message}")
            }
        }
    }

    fun autoEnrichMetadata(docHash: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(enrichingMetadataDocHash = docHash) }
            val result = documentRepository.autoEnrichMetadata(docHash)
            _uiState.update { it.copy(enrichingMetadataDocHash = null) }
            result.onSuccess { updated ->
                _snackbarEvents.tryEmit("已自动补全《${updated.title}》元信息")
            }.onFailure { err ->
                _snackbarEvents.tryEmit(err.message ?: "联网获取元信息失败")
            }
        }
    }
}
