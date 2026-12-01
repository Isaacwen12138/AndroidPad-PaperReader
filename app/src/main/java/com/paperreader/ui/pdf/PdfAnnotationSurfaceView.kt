package com.paperreader.ui.pdf

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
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
import com.paperreader.domain.model.HighlightTarget
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.InkToolConfig
import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.domain.model.PageTransformState
import com.paperreader.domain.model.RenderableInkStroke
import java.util.UUID
import kotlin.math.abs

/**
 * 原页触控笔批注四层叠加核心视图（FrameLayout 容器）：
 * - Layer 1: PDF 底层高清 Bitmap（Pdfium 渲染，支持双指缩放与平移）
 * - Layer 2: 语义高亮层（双栏联动时的 bbox 脉冲高亮框）
 * - Layer 3: 干墨层（Dry Ink，使用 Jetpack Ink CanvasStrokeRenderer + 统一 pageTransformMatrix 渲染；荧光笔采用 BlendMode.MULTIPLY）
 * - Layer 4: 湿墨层（Wet Ink，Jetpack Ink InProgressStrokesView + MotionEventPredictor 实时低延迟落笔）
 *
 * 手笔分离强制契约：
 * - 仅 MotionEvent.TOOL_TYPE_STYLUS（及触控笔尾端 TOOL_TYPE_ERASER）触发书写/擦除/AI 套索
 * - MotionEvent.TOOL_TYPE_FINGER 专职处理翻页、单指平移、双指缩放与点击联动，手掌搭屏完全屏蔽书写
 */
@SuppressLint("ViewConstructor")
class PdfAnnotationSurfaceView(context: Context) : FrameLayout(context) {

    // Callbacks into Compose / ViewModel
    var onStrokeCommitted: ((InkStrokeEntity) -> Unit)? = null
    var onStrokesErased: ((List<String>) -> Unit)? = null
    var onNormalizedTap: ((Float, Float) -> Unit)? = null
    var onPageSwipeDelta: ((Int) -> Unit)? = null
    var onLassoCompleted: ((NormalizedBBox) -> Unit)? = null
    var onZoomScaleChanged: ((Float) -> Unit)? = null
    var onRequestHighResBitmap: ((Int) -> Unit)? = null

    private var currentDocHash: String = ""
    private var currentPageIdx: Int = 0
    private var pdfBitmap: Bitmap? = null
    private var toolConfig: InkToolConfig = InkToolConfig()
    private var transformState: PageTransformState = PageTransformState()

    // Dry strokes reconstructed in isotropic ink space [0,1000] x [0,1000*aspect]
    private var persistedEntities: List<InkStrokeEntity> = emptyList()
    private var dryStrokes: MutableList<RenderableInkStroke> = mutableListOf()

    // Highlight pulse animation state (Layer 2)
    private var activeHighlight: HighlightTarget? = null
    private var highlightPulseAlpha: Float = 0f
    private var highlightAnimator: ValueAnimator? = null

    // Active stylus state
    private var activeStylusPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeWetStrokeId: InProgressStrokeId? = null
    private var activeWetTool: InkTool = InkTool.PEN
    private var activeWetColorArgb: Int = 0
    private var activeWetNormalizedSize: Float = 0.0035f

    // Eraser gesture state
    private var isErasing: Boolean = false
    private var lastEraserInkX: Float = 0f
    private var lastEraserInkY: Float = 0f
    private val eraserTrailPath = Path()
    private val pendingErasedStrokeIds = linkedSetOf<String>()

    // AI Lasso gesture state
    private var isLassoing: Boolean = false
    private val lassoScreenPoints = mutableListOf<Pair<Float, Float>>()
    private val lassoPath = Path()

    // Layer 1-3 Canvas View
    private val baseLayersView = BaseLayersView(context)

    // Layer 4 Wet Ink View (Jetpack Ink)
    private val inProgressStrokesView = InProgressStrokesView(context)
    private val motionEventPredictor: MotionEventPredictor
    private val canvasStrokeRenderer: CanvasStrokeRenderer = CanvasStrokeRenderer.create()

    // Finger-only gesture detectors
    private val scaleGestureDetector: ScaleGestureDetector
    private val fingerGestureDetector: GestureDetector
    private var lastRequestedBitmapWidth: Int = 0

    private val finishedStrokesListener = object : InProgressStrokesFinishedListener {
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
            val screenToNormalized = transformState.buildScreenToNormalizedMatrix()
            val aspect = transformState.pageAspectRatio

            for ((_, finishedScreenStroke) in strokes) {
                val normalizedPoints = InkStrokeSerializer.extractNormalizedPointsFromScreenStroke(
                    screenStroke = finishedScreenStroke,
                    screenToNormalizedMatrix = screenToNormalized
                )
                if (normalizedPoints.isEmpty() || currentDocHash.isBlank()) continue

                val entity = InkStrokeEntity(
                    strokeId = UUID.randomUUID().toString(),
                    docHash = currentDocHash,
                    pageIdx = currentPageIdx,
                    toolType = if (activeWetTool == InkTool.HIGHLIGHTER) InkTool.HIGHLIGHTER.name else InkTool.PEN.name,
                    colorArgb = activeWetColorArgb,
                    brushSize = activeWetNormalizedSize,
                    strokeDataBlob = InkStrokeSerializer.serializePoints(normalizedPoints),
                    createdAt = System.currentTimeMillis()
                )

                // Immediately insert provisional dry stroke so transition from Wet -> Dry is flicker-free
                InkStrokeSerializer.toRenderableStroke(entity, aspect)?.let { renderable ->
                    dryStrokes.add(renderable)
                }
                baseLayersView.invalidate()
                onStrokeCommitted?.invoke(entity)
            }

            inProgressStrokesView.removeFinishedStrokes(strokes.keys)
        }
    }

    init {
        setBackgroundColor(Color.parseColor("#ECEFF4"))
        clipChildren = true

        addView(
            baseLayersView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        addView(
            inProgressStrokesView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )

        inProgressStrokesView.addFinishedStrokesListener(finishedStrokesListener)
        motionEventPredictor = MotionEventPredictor.newInstance(this)

        scaleGestureDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val oldScale = transformState.zoomScale
                    val newScale = (oldScale * detector.scaleFactor)
                        .coerceIn(PageTransformState.MIN_ZOOM, PageTransformState.MAX_ZOOM)
                    if (abs(newScale - oldScale) < 0.001f) return false

                    val focusX = detector.focusX
                    val focusY = detector.focusY
                    val centerX = transformState.viewportWidthPx * 0.5f
                    val centerY = transformState.viewportHeightPx * 0.5f
                    val ratio = newScale / oldScale

                    val rawPanX = (focusX - centerX) - (focusX - centerX - transformState.panOffsetX) * ratio
                    val rawPanY = (focusY - centerY) - (focusY - centerY - transformState.panOffsetY) * ratio
                    val (clampedX, clampedY) = transformState.clampedPan(rawPanX, rawPanY, newScale)

                    transformState = transformState.copy(
                        zoomScale = newScale,
                        panOffsetX = clampedX,
                        panOffsetY = clampedY
                    )
                    baseLayersView.invalidate()
                    onZoomScaleChanged?.invoke(newScale)
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    requestCrispBitmapIfNeeded()
                }
            }
        )

        fingerGestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (scaleGestureDetector.isInProgress) return false
                    if (transformState.zoomScale <= 1.02f) return false
                    val (clampedX, clampedY) = transformState.clampedPan(
                        transformState.panOffsetX - distanceX,
                        transformState.panOffsetY - distanceY
                    )
                    transformState = transformState.copy(
                        panOffsetX = clampedX,
                        panOffsetY = clampedY
                    )
                    baseLayersView.invalidate()
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (transformState.zoomScale > 1.08f) return false
                    val dx = e2.x - (e1?.x ?: e2.x)
                    val dy = e2.y - (e1?.y ?: e2.y)
                    if (abs(dx) > abs(dy) && abs(dx) > 100f && abs(velocityX) > 350f) {
                        onPageSwipeDelta?.invoke(if (dx < 0) 1 else -1)
                        return true
                    }
                    return false
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    val pageRect = transformState.computePageRect()
                    if (!pageRect.contains(e.x, e.y)) return false
                    val (nx, ny) = InkCoordinateMapper.mapPointWithMatrix(
                        e.x,
                        e.y,
                        transformState.buildScreenToNormalizedMatrix()
                    )
                    if (nx in 0f..1f && ny in 0f..1f) {
                        onNormalizedTap?.invoke(nx, ny)
                        return true
                    }
                    return false
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val targetScale = if (transformState.zoomScale > 1.35f) 1f else 2.0f
                    val (newPanX, newPanY) = if (targetScale == 1f) {
                        0f to 0f
                    } else {
                        val centerX = transformState.viewportWidthPx * 0.5f
                        val centerY = transformState.viewportHeightPx * 0.5f
                        val ratio = targetScale / transformState.zoomScale
                        val rawX = (e.x - centerX) - (e.x - centerX - transformState.panOffsetX) * ratio
                        val rawY = (e.y - centerY) - (e.y - centerY - transformState.panOffsetY) * ratio
                        transformState.clampedPan(rawX, rawY, targetScale)
                    }
                    transformState = transformState.copy(
                        zoomScale = targetScale,
                        panOffsetX = newPanX,
                        panOffsetY = newPanY
                    )
                    baseLayersView.invalidate()
                    onZoomScaleChanged?.invoke(targetScale)
                    requestCrispBitmapIfNeeded()
                    return true
                }
            }
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val updated = transformState.copy(
                viewportWidthPx = w.toFloat(),
                viewportHeightPx = h.toFloat()
            )
            val (cx, cy) = updated.clampedPan(updated.panOffsetX, updated.panOffsetY)
            transformState = updated.copy(panOffsetX = cx, panOffsetY = cy)
            baseLayersView.invalidate()
            requestCrispBitmapIfNeeded()
        }
    }

    override fun onDetachedFromWindow() {
        highlightAnimator?.cancel()
        inProgressStrokesView.removeFinishedStrokesListener(finishedStrokesListener)
        super.onDetachedFromWindow()
    }

    fun updatePageContent(
        docHash: String,
        pageIdx: Int,
        bitmap: Bitmap?,
        pageWidthPt: Float,
        pageHeightPt: Float
    ) {
        val pageChanged = docHash != currentDocHash || pageIdx != currentPageIdx
        currentDocHash = docHash
        currentPageIdx = pageIdx
        pdfBitmap = bitmap

        val aspectChanged = abs(transformState.pageWidthPt - pageWidthPt) > 0.5f ||
            abs(transformState.pageHeightPt - pageHeightPt) > 0.5f

        transformState = if (pageChanged) {
            inProgressStrokesView.cancelUnfinishedStrokes()
            activeWetStrokeId = null
            activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
            isErasing = false
            isLassoing = false
            lassoPath.reset()
            eraserTrailPath.reset()
            lastRequestedBitmapWidth = 0
            transformState.copy(
                pageWidthPt = pageWidthPt.coerceAtLeast(1f),
                pageHeightPt = pageHeightPt.coerceAtLeast(1f),
                zoomScale = 1f,
                panOffsetX = 0f,
                panOffsetY = 0f
            ).also {
                onZoomScaleChanged?.invoke(1f)
            }
        } else {
            transformState.copy(
                pageWidthPt = pageWidthPt.coerceAtLeast(1f),
                pageHeightPt = pageHeightPt.coerceAtLeast(1f)
            )
        }

        if (aspectChanged) {
            rebuildDryStrokes()
        }
        baseLayersView.invalidate()
    }

    fun updatePersistedStrokes(entities: List<InkStrokeEntity>) {
        if (entities == persistedEntities) return
        persistedEntities = entities
        rebuildDryStrokes()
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
        if (target == null || target.pageIdx != currentPageIdx) {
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

    fun resetZoom() {
        transformState = transformState.copy(zoomScale = 1f, panOffsetX = 0f, panOffsetY = 0f)
        baseLayersView.invalidate()
        onZoomScaleChanged?.invoke(1f)
        requestCrispBitmapIfNeeded()
    }

    private fun rebuildDryStrokes() {
        val aspect = transformState.pageAspectRatio
        val rebuilt = mutableListOf<RenderableInkStroke>()
        for (entity in persistedEntities) {
            if (entity.pageIdx == currentPageIdx && entity.docHash == currentDocHash) {
                InkStrokeSerializer.toRenderableStroke(entity, aspect)?.let { rebuilt.add(it) }
            }
        }
        dryStrokes = rebuilt
    }

    private fun requestCrispBitmapIfNeeded() {
        val displayW = transformState.computePageRect().width().toInt()
        if (displayW <= 0) return
        val desired = (displayW * 1.5f).toInt().coerceIn(800, 2600)
        if (abs(desired - lastRequestedBitmapWidth) >= 220) {
            lastRequestedBitmapWidth = desired
            onRequestHighResBitmap?.invoke(desired)
        }
    }

    /**
     * 核心手笔分流入口：
     * - 检测指针 ToolType：TOOL_TYPE_STYLUS / TOOL_TYPE_ERASER 进入触控笔批注管线
     * - TOOL_TYPE_FINGER 进入缩放/平移/翻页/点击联动管线（手掌搭屏完全屏蔽书写）
     */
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

        // Ignore palm / unknown events completely to enforce strict palm rejection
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

        val effectiveTool = if (pointerToolType == MotionEvent.TOOL_TYPE_ERASER) {
            InkTool.ERASER
        } else {
            toolConfig.tool
        }

        return when (effectiveTool) {
            InkTool.PEN, InkTool.HIGHLIGHTER -> handleWetInkStylus(event, action, pointerId, effectiveTool)
            InkTool.ERASER -> handleEraserStylus(event, action, actionIndex, pointerId)
            InkTool.LASSO -> handleLassoStylus(event, action, actionIndex, pointerId)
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
                val pageRect = transformState.computePageRect()
                val idx = event.findPointerIndex(pointerId)
                if (idx < 0 || !pageRect.contains(event.getX(idx), event.getY(idx))) return true

                activeStylusPointerId = pointerId
                activeWetTool = tool
                activeWetColorArgb = if (tool == InkTool.HIGHLIGHTER) {
                    toolConfig.highlighterColorArgb
                } else {
                    toolConfig.penColorArgb
                }
                activeWetNormalizedSize = if (tool == InkTool.HIGHLIGHTER) {
                    toolConfig.highlighterSizeNormalized
                } else {
                    toolConfig.penSizeNormalized
                }

                val wetBrush = InkStrokeSerializer.createScreenWetBrush(
                    tool = tool,
                    colorArgb = activeWetColorArgb,
                    normalizedBrushSize = activeWetNormalizedSize,
                    pageDisplayWidth = pageRect.width()
                )
                activeWetStrokeId = inProgressStrokesView.startStroke(
                    event = event,
                    pointerId = pointerId,
                    brush = wetBrush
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
                    } else {
                        inProgressStrokesView.finishStroke(event, pointerId, strokeId)
                    }
                }
                activeWetStrokeId = null
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                activeWetStrokeId?.let { inProgressStrokesView.cancelStroke(it, event) }
                activeWetStrokeId = null
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                return true
            }
        }
        return true
    }

    private fun handleEraserStylus(
        event: MotionEvent,
        action: Int,
        actionIndex: Int,
        pointerId: Int
    ): Boolean {
        val screenToInk = transformState.buildScreenToInkMatrix()
        val eraserRadiusInk = InkCoordinateMapper.normalizedBrushSizeToInkSpace(toolConfig.eraserRadiusNormalized)

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (activeStylusPointerId != MotionEvent.INVALID_POINTER_ID) return true
                activeStylusPointerId = pointerId
                isErasing = true
                pendingErasedStrokeIds.clear()
                val sx = event.getX(actionIndex)
                val sy = event.getY(actionIndex)
                eraserTrailPath.reset()
                eraserTrailPath.moveTo(sx, sy)

                val (inkX, inkY) = InkCoordinateMapper.mapPointWithMatrix(sx, sy, screenToInk)
                lastEraserInkX = inkX
                lastEraserInkY = inkY
                sweepErase(inkX, inkY, inkX, inkY, eraserRadiusInk)
                baseLayersView.invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = event.findPointerIndex(activeStylusPointerId)
                if (!isErasing || ptrIdx < 0) return true
                val sx = event.getX(ptrIdx)
                val sy = event.getY(ptrIdx)
                eraserTrailPath.lineTo(sx, sy)

                val (inkX, inkY) = InkCoordinateMapper.mapPointWithMatrix(sx, sy, screenToInk)
                sweepErase(lastEraserInkX, lastEraserInkY, inkX, inkY, eraserRadiusInk)
                lastEraserInkX = inkX
                lastEraserInkY = inkY
                baseLayersView.invalidate()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (isErasing && pendingErasedStrokeIds.isNotEmpty()) {
                    onStrokesErased?.invoke(pendingErasedStrokeIds.toList())
                }
                pendingErasedStrokeIds.clear()
                isErasing = false
                eraserTrailPath.reset()
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
                baseLayersView.invalidate()
            }
        }
        return true
    }

    private fun sweepErase(startX: Float, startY: Float, endX: Float, endY: Float, radiusInk: Float) {
        val hits = InkHitTester.findHitStrokeIds(
            strokes = dryStrokes,
            startInkX = startX,
            startInkY = startY,
            endInkX = endX,
            endInkY = endY,
            eraserRadiusInk = radiusInk
        )
        if (hits.isNotEmpty()) {
            val hitSet = hits.toSet()
            pendingErasedStrokeIds.addAll(hitSet)
            dryStrokes.removeAll { it.entity.strokeId in hitSet }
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
                activeStylusPointerId = pointerId
                isLassoing = true
                lassoScreenPoints.clear()
                lassoPath.reset()
                val sx = event.getX(actionIndex)
                val sy = event.getY(actionIndex)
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
                    val pageRect = transformState.computePageRect()
                    val bbox = InkCoordinateMapper.screenPolygonToNormalizedBBox(
                        screenPoints = lassoScreenPoints,
                        pageLeft = pageRect.left,
                        pageTop = pageRect.top,
                        pageDisplayWidth = pageRect.width(),
                        pageDisplayHeight = pageRect.height()
                    )
                    if (bbox != null) {
                        onLassoCompleted?.invoke(bbox)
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
     * 承载 Layer 1 (PDF) + Layer 2 (语义高亮) + Layer 3 (Dry Ink + 橡皮擦/AI 套索反馈)
     */
    private inner class BaseLayersView(context: Context) : View(context) {

        private val paperShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setShadowLayer(16f, 0f, 6f, Color.argb(48, 15, 23, 42))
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
            strokeWidth = 22f
            color = Color.argb(80, 239, 68, 68)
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
            val pageRect = transformState.computePageRect()
            if (pageRect.width() <= 1f || pageRect.height() <= 1f) return

            // Layer 1: PDF 底层画布
            canvas.drawRect(pageRect, paperShadowPaint)
            val bmp = pdfBitmap
            if (bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, null, pageRect, bitmapPaint)
            }

            // Clip subsequent page-anchored layers strictly to PDF page bounds
            val clipSave = canvas.save()
            canvas.clipRect(pageRect)

            // Layer 2: 语义高亮层（双栏联动脉冲高亮框）
            val hl = activeHighlight
            if (hl != null && hl.pageIdx == currentPageIdx && highlightPulseAlpha > 0.01f) {
                val pageMatrix = transformState.buildPageTransformMatrix()
                highlightRect.set(hl.bbox.x0, hl.bbox.y0, hl.bbox.x1, hl.bbox.y1)
                pageMatrix.mapRect(highlightRect)
                highlightRect.inset(-4f, -3f)

                highlightFillPaint.alpha = (highlightPulseAlpha * 75).toInt().coerceIn(0, 255)
                highlightBorderPaint.alpha = (highlightPulseAlpha * 235).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(highlightRect, 8f, 8f, highlightFillPaint)
                canvas.drawRoundRect(highlightRect, 8f, 8f, highlightBorderPaint)
            }

            // Layer 3: 干墨层（Dry Ink，使用 Jetpack Ink CanvasStrokeRenderer + 统一矩阵）
            if (dryStrokes.isNotEmpty()) {
                val inkToScreen = transformState.buildInkToScreenMatrix()

                // 3a. 荧光笔使用 BlendMode.MULTIPLY 独立图层混合，不遮挡底层 PDF 黑色文字
                val highlighters = dryStrokes.filter { it.isHighlighter }
                if (highlighters.isNotEmpty()) {
                    val layerSave = canvas.saveLayer(pageRect, multiplyLayerPaint)
                    for (item in highlighters) {
                        canvasStrokeRenderer.draw(
                            canvas = canvas,
                            stroke = item.stroke,
                            strokeToScreenTransform = inkToScreen
                        )
                    }
                    canvas.restoreToCount(layerSave)
                }

                // 3b. 钢笔压感笔迹直接绘制
                for (item in dryStrokes) {
                    if (!item.isHighlighter) {
                        canvasStrokeRenderer.draw(
                            canvas = canvas,
                            stroke = item.stroke,
                            strokeToScreenTransform = inkToScreen
                        )
                    }
                }
            }

            canvas.restoreToCount(clipSave)

            // Eraser trail feedback
            if (isErasing) {
                canvas.drawPath(eraserTrailPath, eraserTrailPaint)
            }

            // AI Lasso live polygon feedback
            if (isLassoing && lassoScreenPoints.size >= 2) {
                canvas.drawPath(lassoPath, lassoFillPaint)
                canvas.drawPath(lassoPath, lassoStrokePaint)
            }
        }
    }
}
