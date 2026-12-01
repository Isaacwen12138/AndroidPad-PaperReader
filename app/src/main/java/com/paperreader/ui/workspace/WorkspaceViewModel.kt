package com.paperreader.ui.workspace

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.paperreader.data.local.ChatMessageEntity
import com.paperreader.data.local.DocumentEntity
import com.paperreader.data.local.InkStrokeEntity
import com.paperreader.data.local.PaperBlockEntity
import com.paperreader.data.local.ParseStatus
import com.paperreader.data.local.SettingsDataStore
import com.paperreader.data.repository.AiRepository
import com.paperreader.data.repository.DocumentRepository
import com.paperreader.data.repository.InkRepository
import com.paperreader.domain.model.HighlightTarget
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.InkToolConfig
import com.paperreader.domain.model.LassoAttachment
import com.paperreader.domain.model.NormalizedBBox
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

data class WorkspaceUiState(
    val documents: List<DocumentEntity> = emptyList(),
    val activeDocument: DocumentEntity? = null,
    val currentPageIdx: Int = 0,
    val pageBitmap: Bitmap? = null,
    val pageSize: PdfPageSize = PdfPageSize(595f, 842f),
    val isRenderingPage: Boolean = false,
    val pageBlocks: List<PaperBlockEntity> = emptyList(),
    val pageStrokes: List<InkStrokeEntity> = emptyList(),
    val streamingTranslations: Map<String, String> = emptyMap(),
    val isTranslating: Boolean = false,
    val toolConfig: InkToolConfig = InkToolConfig(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val splitRatio: Float = 0.55f,
    val isRightPaneCollapsed: Boolean = false,
    val activeRightTab: RightPaneTab = RightPaneTab.TRANSLATION,
    val highlightTarget: HighlightTarget? = null,
    val scrollToBlockId: String? = null,
    val scrollTriggerSeq: Long = 0L,
    val chatMessages: List<ChatMessageEntity> = emptyList(),
    val toolCallStatus: String? = null,
    val isSendingChat: Boolean = false,
    val lassoAttachment: LassoAttachment? = null,
    val settings: SettingsConfig = SettingsConfig(),
    val showSettingsDialog: Boolean = false,
    val showLibrarySheet: Boolean = false
)

@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val documentRepository: DocumentRepository,
    private val inkRepository: InkRepository,
    private val aiRepository: AiRepository,
    private val pdfPageRenderer: PdfPageRenderer,
    private val settingsDataStore: SettingsDataStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(WorkspaceUiState())
    val uiState: StateFlow<WorkspaceUiState> = _uiState.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    private var docObserveJob: Job? = null
    private var pageObserveJob: Job? = null
    private var chatObserveJob: Job? = null
    private var renderJob: Job? = null
    private var parseJob: Job? = null
    private var translateJob: Job? = null

    init {
        viewModelScope.launch {
            settingsDataStore.settingsFlow.collectLatest { cfg ->
                _uiState.update { it.copy(settings = cfg) }
            }
        }
        viewModelScope.launch {
            documentRepository.observeAllDocuments().collectLatest { docs ->
                _uiState.update { it.copy(documents = docs) }
                if (_uiState.value.activeDocument == null && docs.isNotEmpty()) {
                    openDocument(docs.first())
                }
            }
        }
    }

    fun importPdf(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                documentRepository.importPdf(uri)
            }.onSuccess { doc ->
                openDocument(doc)
                if (doc.parseStatus != ParseStatus.DONE) {
                    triggerMinerUParse(force = false)
                }
            }.onFailure { err ->
                _snackbarEvents.tryEmit("导入 PDF 失败: ${err.message}")
            }
        }
    }

    fun openDocument(doc: DocumentEntity) {
        val prevHash = _uiState.value.activeDocument?.docHash
        if (prevHash == doc.docHash && _uiState.value.pageBitmap != null) {
            _uiState.update { it.copy(showLibrarySheet = false) }
            return
        }

        val targetPage = doc.lastReadPage.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        _uiState.update {
            it.copy(
                activeDocument = doc,
                currentPageIdx = targetPage,
                pageBitmap = null,
                pageBlocks = emptyList(),
                pageStrokes = emptyList(),
                streamingTranslations = emptyMap(),
                highlightTarget = null,
                lassoAttachment = null,
                showLibrarySheet = false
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

        chatObserveJob?.cancel()
        chatObserveJob = viewModelScope.launch {
            aiRepository.observeChatMessages(doc.docHash).collectLatest { msgs ->
                _uiState.update { it.copy(chatMessages = msgs) }
            }
        }

        switchToPage(doc.docHash, targetPage)
    }

    fun goToPage(pageIdx: Int) {
        val doc = _uiState.value.activeDocument ?: return
        val clamped = pageIdx.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        if (clamped == _uiState.value.currentPageIdx) return
        switchToPage(doc.docHash, clamped)
    }

    private fun switchToPage(docHash: String, pageIdx: Int) {
        _uiState.update {
            it.copy(
                currentPageIdx = pageIdx,
                pageBitmap = null,
                streamingTranslations = emptyMap(),
                canUndo = inkRepository.canUndo(docHash, pageIdx),
                canRedo = inkRepository.canRedo(docHash, pageIdx)
            )
        }

        viewModelScope.launch {
            documentRepository.updateLastReadPage(docHash, pageIdx)
        }

        pageObserveJob?.cancel()
        pageObserveJob = viewModelScope.launch {
            launch {
                documentRepository.observePageBlocks(docHash, pageIdx).collectLatest { blocks ->
                    _uiState.update { it.copy(pageBlocks = blocks) }
                }
            }
            launch {
                inkRepository.observePageStrokes(docHash, pageIdx).collectLatest { strokes ->
                    _uiState.update {
                        it.copy(
                            pageStrokes = strokes,
                            canUndo = inkRepository.canUndo(docHash, pageIdx),
                            canRedo = inkRepository.canRedo(docHash, pageIdx)
                        )
                    }
                }
            }
        }

        renderCurrentPage(targetWidthPx = 1280)

        if (_uiState.value.activeDocument?.parseStatus == ParseStatus.DONE) {
            schedulePageTranslation(docHash, pageIdx)
        }
    }

    fun renderCurrentPage(targetWidthPx: Int) {
        val doc = _uiState.value.activeDocument ?: return
        val pageIdx = _uiState.value.currentPageIdx
        val file = File(doc.fileUri)
        if (!file.exists()) return

        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            _uiState.update { it.copy(isRenderingPage = true) }
            runCatching {
                pdfPageRenderer.renderPage(file, pageIdx, targetWidthPx)
            }.onSuccess { (bmp, size) ->
                _uiState.update {
                    it.copy(
                        pageBitmap = bmp,
                        pageSize = size,
                        isRenderingPage = false
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isRenderingPage = false) }
                _snackbarEvents.tryEmit("页面渲染失败: ${err.message}")
            }
        }
    }

    fun triggerMinerUParse(force: Boolean = true) {
        val doc = _uiState.value.activeDocument ?: return
        parseJob?.cancel()
        parseJob = viewModelScope.launch {
            val result = documentRepository.parseDocumentWithMinerU(doc.docHash, force = force)
            result.onSuccess { count ->
                _snackbarEvents.tryEmit("MinerU 解析完成，共提取 $count 个结构化块")
                schedulePageTranslation(doc.docHash, _uiState.value.currentPageIdx)
            }.onFailure { err ->
                _snackbarEvents.tryEmit(err.message ?: "MinerU 解析失败")
            }
        }
    }

    /**
     * 逐页确定性翻译 + 第 N+1 页后台静默预翻译
     */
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

            // 当前页完成后静默预翻译第 N+1 页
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

    // --- Ink & Tool controls ---

    fun selectTool(tool: InkTool) {
        _uiState.update { it.copy(toolConfig = it.toolConfig.copy(tool = tool)) }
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
                    canUndo = inkRepository.canUndo(entity.docHash, entity.pageIdx),
                    canRedo = inkRepository.canRedo(entity.docHash, entity.pageIdx)
                )
            }
        }
    }

    fun onStrokesErased(strokeIds: List<String>) {
        val doc = _uiState.value.activeDocument ?: return
        val pageIdx = _uiState.value.currentPageIdx
        viewModelScope.launch {
            inkRepository.eraseStrokes(doc.docHash, pageIdx, strokeIds)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(doc.docHash, pageIdx),
                    canRedo = inkRepository.canRedo(doc.docHash, pageIdx)
                )
            }
        }
    }

    fun undoInk() {
        val doc = _uiState.value.activeDocument ?: return
        val pageIdx = _uiState.value.currentPageIdx
        viewModelScope.launch {
            inkRepository.undo(doc.docHash, pageIdx)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(doc.docHash, pageIdx),
                    canRedo = inkRepository.canRedo(doc.docHash, pageIdx)
                )
            }
        }
    }

    fun redoInk() {
        val doc = _uiState.value.activeDocument ?: return
        val pageIdx = _uiState.value.currentPageIdx
        viewModelScope.launch {
            inkRepository.redo(doc.docHash, pageIdx)
            _uiState.update {
                it.copy(
                    canUndo = inkRepository.canUndo(doc.docHash, pageIdx),
                    canRedo = inkRepository.canRedo(doc.docHash, pageIdx)
                )
            }
        }
    }

    // --- Bidirectional PDF <-> Translation / Chat Linking ---

    /**
     * 点击左侧 PDF -> 归一化坐标命中 PaperBlock.bbox -> 右侧滚动并高亮对应 blockId
     */
    fun onPdfNormalizedTap(nx: Float, ny: Float) {
        val blocks = _uiState.value.pageBlocks
        if (blocks.isEmpty()) return

        val hit = blocks
            .mapNotNull { block ->
                val bbox = NormalizedBBox.parseJson(block.bboxJson) ?: return@mapNotNull null
                if (bbox.contains(nx, ny)) block to bbox else null
            }
            .minByOrNull { (_, bbox) -> bbox.area() }
            ?: return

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

    /**
     * 点击右侧译文段落 -> 左侧跳转至对应页并在 bbox 绘制脉冲高亮框
     */
    fun onTranslationBlockClicked(blockId: String) {
        viewModelScope.launch {
            val block = documentRepository.getBlockById(blockId) ?: return@launch
            val bbox = NormalizedBBox.parseJson(block.bboxJson) ?: return@launch
            if (block.pageIdx != _uiState.value.currentPageIdx) {
                switchToPage(block.docHash, block.pageIdx)
            }
            _uiState.update {
                it.copy(
                    highlightTarget = HighlightTarget(
                        blockId = block.blockId,
                        pageIdx = block.pageIdx,
                        bbox = bbox
                    )
                )
            }
        }
    }

    /**
     * 点击 AI 回答中的 [Page X] 溯源标签 -> 左侧跳转至对应页并脉冲高亮
     */
    fun onChatCitationClicked(pageIdx0Based: Int, blockId: String?) {
        val doc = _uiState.value.activeDocument ?: return
        viewModelScope.launch {
            val safePage = pageIdx0Based.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
            if (safePage != _uiState.value.currentPageIdx) {
                switchToPage(doc.docHash, safePage)
            }
            val block = if (!blockId.isNullOrBlank()) {
                documentRepository.getBlockById(blockId)
            } else {
                documentRepository.getPageBlocks(doc.docHash, safePage).firstOrNull()
            }
            val bbox = NormalizedBBox.parseJson(block?.bboxJson)
            if (block != null && bbox != null) {
                _uiState.update {
                    it.copy(
                        highlightTarget = HighlightTarget(
                            blockId = block.blockId,
                            pageIdx = block.pageIdx,
                            bbox = bbox
                        )
                    )
                }
            }
        }
    }

    // --- AI Lasso & Q&A ---

    /**
     * 触控笔 AI 套索圈选完成：裁切高清 Bitmap + 匹配范围内 PaperBlock 文本 -> 一键送入右侧问答输入框
     */
    fun onLassoCompleted(bbox: NormalizedBBox) {
        val doc = _uiState.value.activeDocument ?: return
        val pageIdx = _uiState.value.currentPageIdx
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
                val overlapping = _uiState.value.pageBlocks.filter { block ->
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
                        lassoAttachment = attachment,
                        isRightPaneCollapsed = false,
                        activeRightTab = RightPaneTab.QA_CHAT
                    )
                }
                _snackbarEvents.tryEmit("已将圈选区域裁切并附加到 AI 问答输入框")
            }.onFailure { err ->
                _snackbarEvents.tryEmit("AI 套索裁切失败: ${err.message}")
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

    // --- Layout & Settings UI state ---

    fun updateSplitRatio(newRatio: Float) {
        _uiState.update { it.copy(splitRatio = newRatio.coerceIn(0.30f, 0.70f)) }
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

    fun setShowLibrary(show: Boolean) {
        _uiState.update { it.copy(showLibrarySheet = show) }
    }

    fun saveSettings(config: SettingsConfig) {
        viewModelScope.launch {
            settingsDataStore.updateSettings(config)
            _snackbarEvents.tryEmit("配置已保存")
        }
    }
}
