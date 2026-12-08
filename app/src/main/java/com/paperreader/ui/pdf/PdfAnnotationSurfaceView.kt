package com.paperreader.ui.pdf

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import com.paperreader.data.local.InkStrokeEntity
import com.paperreader.domain.ink.InkCoordinateMapper
import com.paperreader.domain.ink.InkHitTester
import com.paperreader.domain.ink.InkStrokeSerializer
import com.paperreader.domain.ink.InkStrokeSplitter
import com.paperreader.domain.model.EraserMode
import com.paperreader.domain.model.HighlightTarget
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.InkToolConfig
import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.domain.model.NormalizedStrokePoint
import com.paperreader.domain.model.PageTransformState
import com.paperreader.domain.model.PdfDocumentLayout
import com.paperreader.domain.model.RenderableInkStroke
import java.util.UUID
import kotlin.math.abs

private data class ActiveWetStrokeMeta(
    val pageIdx: Int,
    val tool: InkTool,
    val colorArgb: Int,
    val normalizedSize: Float,
    val screenToNormalizedMatrix: Matrix,
    val pageAspectRatio: Float
)

/**
 * 多页连续纵向滚动 + 原页触控笔四层叠加批注核心视图：
 * - Layer 1: Pdfium 连续多页高清画布（自由上下拖动、惯性滚动、双指缩放平移）
 * - Layer 2: 语义高亮层（双栏联动脉冲高亮框）
 * - Layer 3: 干墨层（Dry Ink，先 canvas.concat(inkToScreen) 再调用 CanvasStrokeRenderer.draw，
 *            彻底锁定在 PDF 页面上，任意拖动/缩放零偏移；荧光笔采用 BlendMode.MULTIPLY）
 * - Layer 4: 湿墨层（Jetpack Ink InProgressStrokesView + MotionEventPredictor）
 *
 * 手笔分离 & 触控笔按键橡皮契约：
 * - 仅 TOOL_TYPE_STYLUS / TOOL_TYPE_ERASER 触发书写/即时擦除/AI 套索
 * - 按住触控笔侧键（BUTTON_STYLUS_PRIMARY/SECONDARY/SECONDARY 或 KEYCODE_STYLUS_BUTTON_*）即时切换橡皮擦，
 *   松开即刻恢复当前所选的笔/荧光笔
 * - TOOL_TYPE_FINGER 专职自由上下拖动、平移、双指缩放与点击联动，手掌搭屏完全屏蔽
 */
@SuppressLint("ViewConstructor")
class PdfAnnotationSurfaceView(context: Context) : FrameLayout(context) {

    var onStrokeCommitted: ((InkStrokeEntity) -> Unit)? = null
    var onStrokesErased: ((List<String>) -> Unit)? = null
    var onStrokesReplaced: ((removedIds: List<String>, addedStrokes: List<InkStrokeEntity>) -> Unit)? = null
    var onNormalizedTap: ((pageIdx: Int, nx: Float, ny: Float) -> Unit)? = null
    var onLassoCompleted: ((pageIdx: Int, bbox: NormalizedBBox) -> Unit)? = null
    var onVisiblePagesChanged: ((centerPage: Int, renderPages: List<Int>, targetWidthPx: Int) -> Unit)? = null
    var onZoomScaleChanged: ((Float) -> Unit)? = null
    var onBarrelEraserActiveChanged: ((Boolean) -> Unit)? = null

    private var currentDocHash: String = ""
    private var pageBitmaps: Map<Int, Bitmap> = emptyMap()
    private var toolConfig: InkToolConfig = InkToolConfig()
    private var layout: PdfDocumentLayout = PdfDocumentLayout(
        horizontalMarginPx = dpToPx(14f),
        pageGapPx = dpToPx(14f),
        verticalPaddingPx = dpToPx(16f)
    )

    // Dry strokes grouped by pageIdx in isotropic ink space [0,1000] x [0,1000*aspect]
    private var persistedEntities: List<InkStrokeEntity> = emptyList()
    private val dryStrokesByPage = mutableMapOf<Int, MutableList<RenderableInkStroke>>()

    // Highlight pulse animation state (Layer 2)
    private var activeHighlight: HighlightTarget? = null
    private var highlightPulseAlpha: Float = 0f
    private var highlightAnimator: ValueAnimator? = null

    // Programmatic scroll tracking
    private var lastScrollRequestToken: Long = 0L

    // Active stylus & barrel-button state
    private var activeStylusPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeWetStrokeId: InProgressStrokeId? = null
    private val wetStrokeMetaById = mutableMapOf<InProgressStrokeId, ActiveWetStrokeMeta>()
    private var isHardwareKeyBarrelHeld: Boolean = false
    private var isBarrelEraserUiActive: Boolean = false

    // Instant eraser state
    private var isErasing: Boolean = false
    private var eraserCursorX: Float = -1000f
    private var eraserCursorY: Float = -1000f
    private var showEraserCursor: Boolean = false
    private var lastEraserScreenX: Float = 0f
    private var lastEraserScreenY: Float = 0f
    private val eraserTrailPath = Path()
    private val pendingErasedStrokeIds = linkedSetOf<String>()
    private val pendingAddedStrokes = linkedMapOf<String, InkStrokeEntity>()

    // AI Lasso state
    private var isLassoing: Boolean = false
    private var lassoPageIdx: Int = 0
    private val lassoScreenPoints = mutableListOf<Pair<Float, Float>>()
    private val lassoPath = Path()

    // Layer 1-3 Canvas View + Layer 4 Wet Ink View
    private val baseLayersView = BaseLayersView(context)
    private val inProgressStrokesView = InProgressStrokesView(context)
    private val motionEventPredictor: MotionEventPredictor
    private val canvasStrokeRenderer: CanvasStrokeRenderer = CanvasStrokeRenderer.create()

    // Finger scroll/zoom/fling
    private val overScroller = OverScroller(context)
    private val scaleGestureDetector: ScaleGestureDetector
    private val fingerGestureDetector: GestureDetector
    private var lastNotifiedCenterPage: Int = -1
    private var lastNotifiedRenderRange: IntRange = IntRange.EMPTY
    private var lastNotifiedRenderWidth: Int = 0

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (overScroller.computeScrollOffset()) {
                val (cx, cy) = layout.clampedScroll(
                    overScroller.currX.toFloat(),
                    overScroller.currY.toFloat()
                )
                layout = layout.copy(scrollX = cx, scrollY = cy)
                baseLayersView.invalidate()
                notifyVisiblePagesIfNeeded()
                postOnAnimation(this)
            }
        }
    }

    private val finishedStrokesListener = object : InProgressStrokesFinishedListener {
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
            for ((strokeId, finishedScreenStroke) in strokes) {
                val meta = wetStrokeMetaById.remove(strokeId) ?: continue
                if (currentDocHash.isBlank()) continue

                val normalizedPoints = InkStrokeSerializer.extractNormalizedPointsFromScreenStroke(
                    screenStroke = finishedScreenStroke,
                    screenToNormalizedMatrix = meta.screenToNormalizedMatrix
                )
                if (normalizedPoints.isEmpty()) continue

                val entity = InkStrokeEntity(
                    strokeId = UUID.randomUUID().toString(),
                    docHash = currentDocHash,
                    pageIdx = meta.pageIdx,
                    toolType = if (meta.tool == InkTool.HIGHLIGHTER) InkTool.HIGHLIGHTER.name else InkTool.PEN.name,
                    colorArgb = meta.colorArgb,
                    brushSize = meta.normalizedSize,
                    strokeDataBlob = InkStrokeSerializer.serializePoints(normalizedPoints),
                    createdAt = System.currentTimeMillis()
                )

                InkStrokeSerializer.toRenderableStroke(entity, meta.pageAspectRatio)?.let { renderable ->
                    dryStrokesByPage.getOrPut(meta.pageIdx) { mutableListOf() }.add(renderable)
                }
                baseLayersView.invalidate()
                onStrokeCommitted?.invoke(entity)
            }

            inProgressStrokesView.removeFinishedStrokes(strokes.keys)
        }
    }

    init {
        setBackgroundColor(Color.parseColor("#E6EAF0"))
        clipChildren = true
        isFocusable = true
        isFocusableInTouchMode = true

        addView(baseLayersView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(inProgressStrokesView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        inProgressStrokesView.addFinishedStrokesListener(finishedStrokesListener)
        motionEventPredictor = MotionEventPredictor.newInstance(this)

        scaleGestureDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    overScroller.forceFinished(true)
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val oldScale = layout.zoomScale
                    val newScale = (oldScale * detector.scaleFactor)
                        .coerceIn(PageTransformState.MIN_ZOOM, PageTransformState.MAX_ZOOM)
                    if (abs(newScale - oldScale) < 0.001f) return false

                    val focusX = detector.focusX
                    val focusY = detector.focusY
                    val ratio = newScale / oldScale

                    val centerX = layout.viewportWidthPx * 0.5f
                    val newScrollX = (layout.scrollX + (focusX - centerX)) * ratio - (focusX - centerX)
                    val newScrollY = (layout.scrollY + focusY) * ratio - focusY
                    val (cx, cy) = layout.clampedScroll(newScrollX, newScrollY, newScale)

                    layout = layout.copy(zoomScale = newScale, scrollX = cx, scrollY = cy)
                    baseLayersView.invalidate()
                    onZoomScaleChanged?.invoke(newScale)
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    notifyVisiblePagesIfNeeded(forceRenderRequest = true)
                }
            }
        )

        fingerGestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean {
                    overScroller.forceFinished(true)
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (scaleGestureDetector.isInProgress) return false
                    val (cx, cy) = layout.clampedScroll(
                        layout.scrollX + distanceX,
                        layout.scrollY + distanceY
                    )
                    layout = layout.copy(scrollX = cx, scrollY = cy)
                    baseLayersView.invalidate()
                    notifyVisiblePagesIfNeeded()
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (scaleGestureDetector.isInProgress) return false
                    overScroller.forceFinished(true)
                    val maxX = layout.maxScrollX().toInt()
                    val maxY = layout.maxScrollY().toInt()
                    overScroller.fling(
                        layout.scrollX.toInt(),
                        layout.scrollY.toInt(),
                        (-velocityX).toInt(),
                        (-velocityY).toInt(),
                        -maxX,
                        maxX,
                        0,
                        maxY
                    )
                    postOnAnimation(flingRunnable)
                    return true
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    val pageIdx = layout.findPageAtScreenPoint(e.x, e.y) ?: return false
                    val (nx, ny) = InkCoordinateMapper.mapPointWithMatrix(
                        e.x,
                        e.y,
                        layout.buildScreenToNormalizedMatrix(pageIdx)
                    )
                    if (nx in 0f..1f && ny in 0f..1f) {
                        onNormalizedTap?.invoke(pageIdx, nx, ny)
                        return true
                    }
                    return false
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    overScroller.forceFinished(true)
                    val oldScale = layout.zoomScale
                    val targetScale = if (oldScale > 1.35f) 1f else 2.0f
                    val ratio = targetScale / oldScale
                    val centerX = layout.viewportWidthPx * 0.5f
                    val rawX = if (targetScale == 1f) 0f else (layout.scrollX + (e.x - centerX)) * ratio - (e.x - centerX)
                    val rawY = (layout.scrollY + e.y) * ratio - e.y
                    val (cx, cy) = layout.clampedScroll(rawX, rawY, targetScale)
                    layout = layout.copy(zoomScale = targetScale, scrollX = cx, scrollY = cy)
                    baseLayersView.invalidate()
                    onZoomScaleChanged?.invoke(targetScale)
                    notifyVisiblePagesIfNeeded(forceRenderRequest = true)
                    return true
                }
            }
        )
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val updated = layout.copy(viewportWidthPx = w.toFloat(), viewportHeightPx = h.toFloat())
            val (cx, cy) = updated.clampedScroll(updated.scrollX, updated.scrollY)
            layout = updated.copy(scrollX = cx, scrollY = cy)
            baseLayersView.invalidate()
            notifyVisiblePagesIfNeeded(forceRenderRequest = true)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(flingRunnable)
        overScroller.forceFinished(true)
        highlightAnimator?.cancel()
        inProgressStrokesView.removeFinishedStrokesListener(finishedStrokesListener)
        super.onDetachedFromWindow()
    }

    fun updateDocumentState(
        docHash: String,
        pageCount: Int,
        pageSizes: Map<Int, PdfPageSize>,
        bitmaps: Map<Int, Bitmap>,
        initialPageIdx: Int
    ) {
        val docChanged = docHash != currentDocHash
        val sizesChanged = pageSizes != layout.pageSizes || pageCount != layout.pageCount

        currentDocHash = docHash
        pageBitmaps = bitmaps

        if (docChanged) {
            overScroller.forceFinished(true)
            inProgressStrokesView.cancelUnfinishedStrokes()
            wetStrokeMetaById.clear()
            activeWetStrokeId = null
            activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
            isErasing = false
            isLassoing = false
            lassoPath.reset()
            eraserTrailPath.reset()
            lastNotifiedCenterPage = -1
            lastNotifiedRenderRange = IntRange.EMPTY
            lastNotifiedRenderWidth = 0

            val newLayout = layout.copy(
                pageCount = pageCount,
                pageSizes = pageSizes,
                zoomScale = 1f,
                scrollX = 0f,
                scrollY = 0f
            )
            val initY = newLayout.targetScrollYForPage(initialPageIdx, 0f)
            layout = newLayout.copy(scrollY = initY)
            onZoomScaleChanged?.invoke(1f)
            rebuildAllDryStrokes()
            notifyVisiblePagesIfNeeded(forceRenderRequest = true)
        } else if (sizesChanged) {
            val updated = layout.copy(pageCount = pageCount, pageSizes = pageSizes)
            val (cx, cy) = updated.clampedScroll(updated.scrollX, updated.scrollY)
            layout = updated.copy(scrollX = cx, scrollY = cy)
            rebuildAllDryStrokes()
            notifyVisiblePagesIfNeeded()
        }

        baseLayersView.invalidate()
    }

    fun updatePersistedStrokes(entities: List<InkStrokeEntity>) {
        if (entities == persistedEntities) return
        persistedEntities = entities
        rebuildAllDryStrokes()
        baseLayersView.invalidate()
    }

    fun updateToolConfig(config: InkToolConfig) {
        toolConfig = config
    }

    fun updateHighlightTarget(target: HighlightTarget?) {
        val sameTrigger = target != null &&
            activeHighlight?.blockId == target.blockId &&
            activeHighlight?.triggerTimestamp == target.triggerTimestamp
        if (sameTrigger) return

        activeHighlight = target
        highlightAnimator?.cancel()
        if (target == null) {
            highlightPulseAlpha = 0f
            baseLayersView.invalidate()
            return
        }

        highlightAnimator = ValueAnimator.ofFloat(0.25f, 1f, 0.35f, 0.95f, 0.45f).apply {
            duration = 2200L
            addUpdateListener { anim ->
                highlightPulseAlpha = anim.animatedValue as Float
                baseLayersView.invalidate()
            }
            start()
        }
    }

    fun scrollToPageIfRequested(pageIdx: Int, normalizedY: Float, requestToken: Long) {
        if (requestToken == 0L || requestToken == lastScrollRequestToken) return
        lastScrollRequestToken = requestToken
        overScroller.forceFinished(true)
        val targetY = layout.targetScrollYForPage(pageIdx, normalizedY)
        layout = layout.copy(scrollY = targetY)
        baseLayersView.invalidate()
        notifyVisiblePagesIfNeeded(forceRenderRequest = true)
    }

    fun resetZoom() {
        overScroller.forceFinished(true)
        val centerPage = layout.centerPageIndex()
        val updated = layout.copy(zoomScale = 1f, scrollX = 0f)
        val targetY = updated.targetScrollYForPage(centerPage, 0f)
        layout = updated.copy(scrollY = targetY)
        baseLayersView.invalidate()
        onZoomScaleChanged?.invoke(1f)
        notifyVisiblePagesIfNeeded(forceRenderRequest = true)
    }

    private fun rebuildAllDryStrokes() {
        dryStrokesByPage.clear()
        for (entity in persistedEntities) {
            if (entity.docHash != currentDocHash) continue
            val aspect = layout.pageAspectRatio(entity.pageIdx)
            InkStrokeSerializer.toRenderableStroke(entity, aspect)?.let { renderable ->
                dryStrokesByPage.getOrPut(entity.pageIdx) { mutableListOf() }.add(renderable)
            }
        }
    }

    private fun notifyVisiblePagesIfNeeded(forceRenderRequest: Boolean = false) {
        if (layout.pageCount <= 0 || layout.viewportWidthPx <= 0f) return
        val centerPage = layout.centerPageIndex()
        val renderRange = layout.visiblePageRange(bufferPages = 1)
        val desiredWidth = (layout.basePageWidth() * layout.zoomScale * 1.45f)
            .toInt()
            .coerceIn(800, 2400)

        val widthDelta = abs(desiredWidth - lastNotifiedRenderWidth)
        if (forceRenderRequest ||
            centerPage != lastNotifiedCenterPage ||
            renderRange != lastNotifiedRenderRange ||
            widthDelta >= 220
        ) {
            lastNotifiedCenterPage = centerPage
            lastNotifiedRenderRange = renderRange
            lastNotifiedRenderWidth = desiredWidth
            onVisiblePagesChanged?.invoke(centerPage, renderRange.toList(), desiredWidth)
        }
    }

    // --- Stylus barrel button detection (vivo Pencil / S-Pen / standard Android Stylus) ---

    private fun isStylusBarrelButtonPressed(event: MotionEvent): Boolean {
        val state = event.buttonState
        val motionButtonHeld = (state and (
            MotionEvent.BUTTON_STYLUS_PRIMARY or
                MotionEvent.BUTTON_STYLUS_SECONDARY or
                MotionEvent.BUTTON_SECONDARY
            )) != 0
        return motionButtonHeld || isHardwareKeyBarrelHeld
    }

    private fun isStylusButtonKeyCode(keyCode: Int): Boolean {
        // API 34+ KEYCODE_STYLUS_BUTTON_PRIMARY(311)..TAIL(314)
        return keyCode in 311..314
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isStylusButtonKeyCode(event.keyCode)) {
            val held = event.action == KeyEvent.ACTION_DOWN
            if (isHardwareKeyBarrelHeld != held) {
                isHardwareKeyBarrelHeld = held
                updateBarrelEraserUiState(held)
                if (!held && showEraserCursor && !isErasing) {
                    showEraserCursor = false
                    baseLayersView.invalidate()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.pointerCount > 0) {
            val tt = event.getToolType(0)
            if (tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER) {
                val barrelPressed = tt == MotionEvent.TOOL_TYPE_ERASER || isStylusBarrelButtonPressed(event)
                updateBarrelEraserUiState(barrelPressed)
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER,
                    MotionEvent.ACTION_HOVER_MOVE,
                    MotionEvent.ACTION_BUTTON_PRESS,
                    MotionEvent.ACTION_BUTTON_RELEASE -> {
                        if (barrelPressed || toolConfig.tool == InkTool.ERASER) {
                            showEraserCursor = true
                            eraserCursorX = event.x
                            eraserCursorY = event.y
                        } else {
                            showEraserCursor = false
                        }
                        baseLayersView.invalidate()
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        showEraserCursor = false
                        updateBarrelEraserUiState(false)
                        baseLayersView.invalidate()
                    }
                }
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun updateBarrelEraserUiState(active: Boolean) {
        if (isBarrelEraserUiActive != active) {
            isBarrelEraserUiActive = active
            onBarrelEraserActiveChanged?.invoke(active)
        }
    }

    // --- Core Hand vs Stylus Touch Routing ---

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        val toolType = if (actionIndex in 0 until event.pointerCount) {
            event.getToolType(actionIndex)
        } else {
            MotionEvent.TOOL_TYPE_UNKNOWN
        }

        val hasActiveStylus = activeStylusPointerId != MotionEvent.INVALID_POINTER_ID &&
            event.findPointerIndex(activeStylusPointerId) >= 0

        if (toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER ||
            hasActiveStylus
        ) {
            return handleStylusEvent(event)
        }

        if (toolType == MotionEvent.TOOL_TYPE_FINGER) {
            return handleFingerEvent(event)
        }

        // Strict palm rejection
        return true
    }

    private fun handleFingerEvent(event: MotionEvent): Boolean {
        var handled = scaleGestureDetector.onTouchEvent(event)
        if (!scaleGestureDetector.isInProgress) {
            handled = fingerGestureDetector.onTouchEvent(event) || handled
        }
        return handled || true
    }

    private fun handleStylusEvent(event: MotionEvent): Boolean {
        motionEventPredictor.record(event)
        val action = event.actionMasked
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val pointerToolType = event.getToolType(actionIndex)

        val barrelHeld = pointerToolType == MotionEvent.TOOL_TYPE_ERASER || isStylusBarrelButtonPressed(event)
        updateBarrelEraserUiState(barrelHeld)

        // Seamless mid-move switching when user presses or releases the stylus barrel button!
        if (action == MotionEvent.ACTION_MOVE) {
            if (barrelHeld && activeWetStrokeId != null) {
                // User pressed barrel button mid-stroke -> finalize/cancel wet stroke & switch to instant eraser
                activeWetStrokeId?.let { id ->
                    inProgressStrokesView.cancelStroke(id, event)
                    wetStrokeMetaById.remove(id)
                }
                activeWetStrokeId = null
                val ptrIdx = event.findPointerIndex(activeStylusPointerId).coerceAtLeast(0)
                beginInstantErase(event.getX(ptrIdx), event.getY(ptrIdx))
                return true
            }
            if (!barrelHeld && isErasing && toolConfig.tool != InkTool.ERASER) {
                // User released barrel button mid-drag -> finish erase batch immediately
                finishInstantErase()
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }
        }

        val effectiveTool = if (barrelHeld) InkTool.ERASER else toolConfig.tool

        return when {
            isErasing -> handleEraserStylus(event, action, actionIndex, pointerId)
            isLassoing -> handleLassoStylus(event, action, actionIndex, pointerId)
            activeWetStrokeId != null -> handleWetInkStylus(event, action, pointerId, effectiveTool)
            effectiveTool == InkTool.ERASER -> handleEraserStylus(event, action, actionIndex, pointerId)
            effectiveTool == InkTool.LASSO -> handleLassoStylus(event, action, actionIndex, pointerId)
            else -> handleWetInkStylus(event, action, pointerId, effectiveTool)
        }
    }

    private fun handleWetInkStylus(
        event: MotionEvent,
        action: Int,
        pointerId: Int,
        tool: InkTool
    ): Boolean {
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (activeStylusPointerId != MotionEvent.INVALID_POINTER_ID) return true
                val idx = event.findPointerIndex(pointerId)
                if (idx < 0) return true
                val sx = event.getX(idx)
                val sy = event.getY(idx)
                val targetPage = layout.findPageAtScreenPoint(sx, sy) ?: return true
                val pageRect = layout.pageRect(targetPage)

                overScroller.forceFinished(true)
                activeStylusPointerId = pointerId

                val colorArgb = if (tool == InkTool.HIGHLIGHTER) {
                    toolConfig.highlighterColorArgb
                } else {
                    toolConfig.penColorArgb
                }
                val normalizedSize = if (tool == InkTool.HIGHLIGHTER) {
                    toolConfig.highlighterSizeNormalized
                } else {
                    toolConfig.penSizeNormalized
                }

                val wetBrush = InkStrokeSerializer.createScreenWetBrush(
                    tool = tool,
                    colorArgb = colorArgb,
                    normalizedBrushSize = normalizedSize,
                    pageDisplayWidth = pageRect.width()
                )
                val strokeId = inProgressStrokesView.startStroke(
                    event = event,
                    pointerId = pointerId,
                    brush = wetBrush
                )
                activeWetStrokeId = strokeId
                wetStrokeMetaById[strokeId] = ActiveWetStrokeMeta(
                    pageIdx = targetPage,
                    tool = tool,
                    colorArgb = colorArgb,
                    normalizedSize = normalizedSize,
                    screenToNormalizedMatrix = layout.buildScreenToNormalizedMatrix(targetPage),
                    pageAspectRatio = layout.pageAspectRatio(targetPage)
                )
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val strokeId = activeWetStrokeId ?: return true
                val ptrId = activeStylusPointerId
                if (ptrId == MotionEvent.INVALID_POINTER_ID || event.findPointerIndex(ptrId) < 0) return true
                val prediction = motionEventPredictor.predict()
                try {
                    inProgressStrokesView.addToStroke(event, ptrId, strokeId, prediction)
                } finally {
                    prediction?.recycle()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId != activeStylusPointerId) return true
                val strokeId = activeWetStrokeId
                if (strokeId != null) {
                    val isCanceled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        (event.flags and MotionEvent.FLAG_CANCELED) != 0
                    if (isCanceled) {
                        inProgressStrokesView.cancelStroke(strokeId, event)
                        wetStrokeMetaById.remove(strokeId)
                    } else {
                        inProgressStrokesView.finishStroke(event, pointerId, strokeId)
                    }
                }
                activeWetStrokeId = null
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                activeWetStrokeId?.let { id ->
                    inProgressStrokesView.cancelStroke(id, event)
                    wetStrokeMetaById.remove(id)
                }
                activeWetStrokeId = null
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }
        }
        return true
    }

    private fun beginInstantErase(sx: Float, sy: Float) {
        overScroller.forceFinished(true)
        isErasing = true
        showEraserCursor = true
        eraserCursorX = sx
        eraserCursorY = sy
        lastEraserScreenX = sx
        lastEraserScreenY = sy
        pendingErasedStrokeIds.clear()
        pendingAddedStrokes.clear()
        eraserTrailPath.reset()
        eraserTrailPath.moveTo(sx, sy)
        sweepEraseSegmentScreen(sx, sy, sx, sy)
        baseLayersView.invalidate()
    }

    private fun finishInstantErase() {
        if (isErasing && (pendingErasedStrokeIds.isNotEmpty() || pendingAddedStrokes.isNotEmpty())) {
            if (pendingAddedStrokes.isNotEmpty()) {
                onStrokesReplaced?.invoke(
                    pendingErasedStrokeIds.toList(),
                    pendingAddedStrokes.values.toList()
                )
            } else {
                onStrokesErased?.invoke(pendingErasedStrokeIds.toList())
            }
        }
        pendingErasedStrokeIds.clear()
        pendingAddedStrokes.clear()
        isErasing = false
        showEraserCursor = false
        eraserTrailPath.reset()
        baseLayersView.invalidate()
    }

    private fun handleEraserStylus(
        event: MotionEvent,
        action: Int,
        actionIndex: Int,
        pointerId: Int
    ): Boolean {
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (activeStylusPointerId != MotionEvent.INVALID_POINTER_ID) return true
                activeStylusPointerId = pointerId
                beginInstantErase(event.getX(actionIndex), event.getY(actionIndex))
            }

            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = event.findPointerIndex(activeStylusPointerId)
                if (!isErasing || ptrIdx < 0) return true

                // Process all batched historical points for ultra-responsive instant erasing
                for (h in 0 until event.historySize) {
                    val hx = event.getHistoricalX(ptrIdx, h)
                    val hy = event.getHistoricalY(ptrIdx, h)
                    eraserTrailPath.lineTo(hx, hy)
                    sweepEraseSegmentScreen(lastEraserScreenX, lastEraserScreenY, hx, hy)
                    lastEraserScreenX = hx
                    lastEraserScreenY = hy
                }

                val sx = event.getX(ptrIdx)
                val sy = event.getY(ptrIdx)
                eraserTrailPath.lineTo(sx, sy)
                eraserCursorX = sx
                eraserCursorY = sy
                sweepEraseSegmentScreen(lastEraserScreenX, lastEraserScreenY, sx, sy)
                lastEraserScreenX = sx
                lastEraserScreenY = sy
                baseLayersView.invalidate()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                finishInstantErase()
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                updateBarrelEraserUiState(false)
            }
        }
        return true
    }

    /**
     * 即时几何碰撞擦除：
     * - EraserMode.PARTIAL（默认）：调用 InkStrokeSplitter 对命中的笔迹按橡皮轨迹精准切分（擦哪里哪里消失）
     * - EraserMode.WHOLE_STROKE：整条笔迹碰撞即移除
     */
    private fun sweepEraseSegmentScreen(startSx: Float, startSy: Float, endSx: Float, endSy: Float) {
        val eraserRadiusInk = InkCoordinateMapper.normalizedBrushSizeToInkSpace(toolConfig.eraserRadiusNormalized)
        val visiblePages = layout.visiblePageRange(bufferPages = 0)
        for (pageIdx in visiblePages) {
            val pageStrokes = dryStrokesByPage[pageIdx]
            if (pageStrokes.isNullOrEmpty()) continue

            val screenToInk = layout.buildScreenToInkMatrix(pageIdx)
            val (sInkX, sInkY) = InkCoordinateMapper.mapPointWithMatrix(startSx, startSy, screenToInk)
            val (eInkX, eInkY) = InkCoordinateMapper.mapPointWithMatrix(endSx, endSy, screenToInk)

            if (toolConfig.eraserMode == EraserMode.WHOLE_STROKE) {
                val hits = InkHitTester.findHitStrokeIds(
                    strokes = pageStrokes,
                    startInkX = sInkX,
                    startInkY = sInkY,
                    endInkX = eInkX,
                    endInkY = eInkY,
                    eraserRadiusInk = eraserRadiusInk
                )
                if (hits.isNotEmpty()) {
                    val hitSet = hits.toSet()
                    for (id in hitSet) {
                        if (pendingAddedStrokes.remove(id) == null) {
                            pendingErasedStrokeIds.add(id)
                        }
                    }
                    pageStrokes.removeAll { it.entity.strokeId in hitSet }
                }
            } else {
                val aspect = layout.pageAspectRatio(pageIdx)
                val updatedList = mutableListOf<RenderableInkStroke>()
                var pageModified = false

                for (item in pageStrokes) {
                    val normPts = InkStrokeSerializer.deserializePoints(item.entity.strokeDataBlob)
                    if (normPts.isEmpty()) continue
                    val inkPts = normPts.map { pt ->
                        val (ix, iy) = InkCoordinateMapper.normalizedToInkSpace(pt.x, pt.y, aspect)
                        pt.copy(x = ix, y = iy)
                    }
                    val fragments = InkStrokeSplitter.splitStrokeByEraserSegment(
                        points = inkPts,
                        segStartX = sInkX,
                        segStartY = sInkY,
                        segEndX = eInkX,
                        segEndY = eInkY,
                        eraserRadius = eraserRadiusInk
                    )
                    if (fragments == null) {
                        updatedList.add(item)
                    } else {
                        pageModified = true
                        val origId = item.entity.strokeId
                        if (pendingAddedStrokes.remove(origId) == null) {
                            pendingErasedStrokeIds.add(origId)
                        }
                        for (fragInkPts in fragments) {
                            val fragNormPts = fragInkPts.map { pt ->
                                val (nx, ny) = InkCoordinateMapper.inkSpaceToNormalized(pt.x, pt.y, aspect)
                                NormalizedStrokePoint(
                                    x = nx,
                                    y = ny,
                                    pressure = pt.pressure,
                                    tiltRadians = pt.tiltRadians,
                                    orientationRadians = pt.orientationRadians,
                                    elapsedTimeMillis = pt.elapsedTimeMillis
                                )
                            }
                            val newEntity = item.entity.copy(
                                strokeId = UUID.randomUUID().toString(),
                                strokeDataBlob = InkStrokeSerializer.serializePoints(fragNormPts),
                                createdAt = System.currentTimeMillis()
                            )
                            InkStrokeSerializer.toRenderableStroke(newEntity, aspect)?.let { renderable ->
                                pendingAddedStrokes[newEntity.strokeId] = newEntity
                                updatedList.add(renderable)
                            }
                        }
                    }
                }
                if (pageModified) {
                    pageStrokes.clear()
                    pageStrokes.addAll(updatedList)
                }
            }
        }
    }

    private fun handleLassoStylus(
        event: MotionEvent,
        action: Int,
        actionIndex: Int,
        pointerId: Int
    ): Boolean {
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (activeStylusPointerId != MotionEvent.INVALID_POINTER_ID) return true
                val sx = event.getX(actionIndex)
                val sy = event.getY(actionIndex)
                val targetPage = layout.findPageAtScreenPoint(sx, sy) ?: return true

                overScroller.forceFinished(true)
                activeStylusPointerId = pointerId
                isLassoing = true
                lassoPageIdx = targetPage
                lassoScreenPoints.clear()
                lassoPath.reset()
                lassoScreenPoints.add(sx to sy)
                lassoPath.moveTo(sx, sy)
                baseLayersView.invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = event.findPointerIndex(activeStylusPointerId)
                if (!isLassoing || ptrIdx < 0) return true
                val sx = event.getX(ptrIdx)
                val sy = event.getY(ptrIdx)
                lassoScreenPoints.add(sx to sy)
                lassoPath.lineTo(sx, sy)
                baseLayersView.invalidate()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (isLassoing) {
                    val pageRect = layout.pageRect(lassoPageIdx)
                    val bbox = InkCoordinateMapper.screenPolygonToNormalizedBBox(
                        screenPoints = lassoScreenPoints,
                        pageLeft = pageRect.left,
                        pageTop = pageRect.top,
                        pageDisplayWidth = pageRect.width(),
                        pageDisplayHeight = pageRect.height()
                    )
                    if (bbox != null) {
                        onLassoCompleted?.invoke(lassoPageIdx, bbox)
                    }
                }
                isLassoing = false
                lassoScreenPoints.clear()
                lassoPath.reset()
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                baseLayersView.invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                isLassoing = false
                lassoScreenPoints.clear()
                lassoPath.reset()
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                baseLayersView.invalidate()
            }
        }
        return true
    }

    /**
     * 承载 Layer 1 (多页连续 PDF) + Layer 2 (语义高亮) + Layer 3 (精准锚定在 PDF 上的 Dry Ink + 即时橡皮/AI 套索反馈)
     */
    private inner class BaseLayersView(context: Context) : View(context) {

        private val paperShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setShadowLayer(12f, 0f, 4f, Color.argb(42, 15, 23, 42))
        }

        private val placeholderTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 36f
            textAlign = Paint.Align.CENTER
        }

        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        private val highlightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#382563EB")
        }

        private val highlightBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
            color = Color.parseColor("#2563EB")
        }

        private val multiplyLayerPaint = Paint().apply {
            blendMode = BlendMode.MULTIPLY
        }

        private val eraserTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 18f
            color = Color.argb(72, 239, 68, 68)
        }

        private val eraserCursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(110, 255, 255, 255)
        }

        private val eraserCursorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#EF4444")
        }

        private val lassoStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.parseColor("#7C3AED")
            pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
        }

        private val lassoFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(38, 124, 58, 237)
        }

        private val highlightRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (layout.pageCount <= 0 || layout.viewportWidthPx <= 0f) return

            val visiblePages = layout.visiblePageRange(bufferPages = 0)
            val hl = activeHighlight

            for (pageIdx in visiblePages) {
                val pageRect = layout.pageRect(pageIdx)
                if (pageRect.width() <= 1f || pageRect.height() <= 1f) continue

                // Layer 1: PDF 页面画布
                canvas.drawRect(pageRect, paperShadowPaint)
                val bmp = pageBitmaps[pageIdx]
                if (bmp != null && !bmp.isRecycled) {
                    canvas.drawBitmap(bmp, null, pageRect, bitmapPaint)
                } else {
                    canvas.drawText(
                        "正在渲染第 ${pageIdx + 1} 页…",
                        pageRect.centerX(),
                        pageRect.centerY(),
                        placeholderTextPaint
                    )
                }

                // 严格裁剪在当前 PDF 页内绘制 Layer 2 与 Layer 3
                val clipSave = canvas.save()
                canvas.clipRect(pageRect)

                // Layer 2: 语义高亮层（双栏联动脉冲框）
                if (hl != null && hl.pageIdx == pageIdx && highlightPulseAlpha > 0.01f) {
                    val pageMatrix = layout.buildPageTransformMatrix(pageIdx)
                    highlightRect.set(hl.bbox.x0, hl.bbox.y0, hl.bbox.x1, hl.bbox.y1)
                    pageMatrix.mapRect(highlightRect)
                    highlightRect.inset(-4f, -3f)

                    highlightFillPaint.alpha = (highlightPulseAlpha * 75).toInt().coerceIn(0, 255)
                    highlightBorderPaint.alpha = (highlightPulseAlpha * 235).toInt().coerceIn(0, 255)
                    canvas.drawRoundRect(highlightRect, 8f, 8f, highlightFillPaint)
                    canvas.drawRoundRect(highlightRect, 8f, 8f, highlightBorderPaint)
                }

                // Layer 3: 干墨层（Dry Ink）—— 关键修复：先 canvas.concat(inkToScreen) 再 draw！
                val pageStrokes = dryStrokesByPage[pageIdx]
                if (!pageStrokes.isNullOrEmpty()) {
                    val inkToScreen = layout.buildInkToScreenMatrix(pageIdx)

                    // 3a. 荧光笔使用 BlendMode.MULTIPLY 叠加，不遮挡底层 PDF 黑色文字
                    val highlighters = pageStrokes.filter { it.isHighlighter }
                    if (highlighters.isNotEmpty()) {
                        val layerSave = canvas.saveLayer(pageRect, multiplyLayerPaint)
                        canvas.concat(inkToScreen)
                        for (item in highlighters) {
                            canvasStrokeRenderer.draw(
                                canvas = canvas,
                                stroke = item.stroke,
                                strokeToScreenTransform = inkToScreen
                            )
                        }
                        canvas.restoreToCount(layerSave)
                    }

                    // 3b. 钢笔笔迹直接锁定在当前 PDF 页坐标上
                    val penSave = canvas.save()
                    canvas.concat(inkToScreen)
                    for (item in pageStrokes) {
                        if (!item.isHighlighter) {
                            canvasStrokeRenderer.draw(
                                canvas = canvas,
                                stroke = item.stroke,
                                strokeToScreenTransform = inkToScreen
                            )
                        }
                    }
                    canvas.restoreToCount(penSave)
                }

                canvas.restoreToCount(clipSave)
            }

            // Instant eraser trail + live eraser cursor circle
            if (isErasing) {
                canvas.drawPath(eraserTrailPath, eraserTrailPaint)
            }
            if (showEraserCursor) {
                val cursorRadius = (toolConfig.eraserRadiusNormalized * layout.basePageWidth() * layout.zoomScale)
                    .coerceIn(14f, 44f)
                canvas.drawCircle(eraserCursorX, eraserCursorY, cursorRadius, eraserCursorFillPaint)
                canvas.drawCircle(eraserCursorX, eraserCursorY, cursorRadius, eraserCursorStrokePaint)
            }

            // AI Lasso live polygon
            if (isLassoing && lassoScreenPoints.size >= 2) {
                canvas.drawPath(lassoPath, lassoFillPaint)
                canvas.drawPath(lassoPath, lassoStrokePaint)
            }
        }
    }
}
