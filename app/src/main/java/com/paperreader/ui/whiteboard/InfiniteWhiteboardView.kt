package com.paperreader.ui.whiteboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import com.paperreader.data.local.WhiteboardItemEntity
import com.paperreader.data.local.WhiteboardStrokeEntity
import com.paperreader.domain.ink.InkCoordinateMapper
import com.paperreader.domain.ink.InkStrokeSerializer
import com.paperreader.domain.ink.InkStrokeSplitter
import com.paperreader.domain.model.EraserMode
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.InkToolConfig
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

private data class RenderableWbStroke(
    val entity: WhiteboardStrokeEntity,
    val stroke: Stroke,
    val isHighlighter: Boolean
)

private data class ActiveWbWetMeta(
    val tool: InkTool,
    val colorArgb: Int,
    val worldBrushSize: Float,
    val screenToWorldMatrix: Matrix
)

private enum class FingerDragMode {
    NONE,
    PAN_CANVAS,
    MOVE_CARD,
    RESIZE_CARD
}

/**
 * 无限 2D 批注白板画布（方案 C · 无界笔记风）：
 * - 无限平移 + 双指缩放（0.25x ~ 4.0x）+ 自适应点阵背景
 * - 论文原文裁切卡片可自由拖拽、右下角缩放，左上角 [P.X] 锚点一键跳回原文页，右上角 × 删除
 * - 严格手笔分离：触控笔可在卡片上方与周围无限留白自由书写、荧光笔高亮（MULTIPLY）、局部切分擦除，
 *   支持触控笔侧键按住即刻切换橡皮
 */
@SuppressLint("ViewConstructor")
class InfiniteWhiteboardView(context: Context) : FrameLayout(context) {

    var onStrokeCommitted: ((WhiteboardStrokeEntity) -> Unit)? = null
    var onStrokesReplaced: ((removedIds: List<String>, added: List<WhiteboardStrokeEntity>) -> Unit)? = null
    var onStrokesErased: ((List<String>) -> Unit)? = null
    var onItemUpdated: ((WhiteboardItemEntity) -> Unit)? = null
    var onItemDeleted: ((String) -> Unit)? = null
    var onJumpToPdfPage: ((Int) -> Unit)? = null

    private var currentDocHash: String = ""
    private var toolConfig: InkToolConfig = InkToolConfig()

    // Infinite 2D viewport transform: screen = world * zoomScale + (panX, panY)
    private var worldPanX: Float = 80f
    private var worldPanY: Float = 80f
    private var zoomScale: Float = 1f
    private val minZoom = 0.25f
    private val maxZoom = 4.0f

    // Excerpt cards
    private var persistedItems: List<WhiteboardItemEntity> = emptyList()
    private val items = mutableListOf<WhiteboardItemEntity>()
    private val bitmapCache = mutableMapOf<String, Bitmap>()

    // Dry strokes in world space
    private var persistedStrokes: List<WhiteboardStrokeEntity> = emptyList()
    private val dryStrokes = mutableListOf<RenderableWbStroke>()

    // Stylus / wet ink state
    private var activeStylusPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeWetStrokeId: InProgressStrokeId? = null
    private val wetMetaById = mutableMapOf<InProgressStrokeId, ActiveWbWetMeta>()
    private var isHardwareBarrelHeld: Boolean = false

    // Instant eraser state
    private var isErasing: Boolean = false
    private var showEraserCursor: Boolean = false
    private var eraserCursorX: Float = -1000f
    private var eraserCursorY: Float = -1000f
    private var lastEraserScreenX: Float = 0f
    private var lastEraserScreenY: Float = 0f
    private val eraserTrailPath = Path()
    private val pendingRemovedStrokeIds = linkedSetOf<String>()
    private val pendingAddedStrokes = linkedMapOf<String, WhiteboardStrokeEntity>()

    // Finger drag/card manipulation state
    private var fingerDragMode: FingerDragMode = FingerDragMode.NONE
    private var activeFingerPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var activeCardId: String? = null
    private var downScreenX: Float = 0f
    private var downScreenY: Float = 0f
    private var lastFingerScreenX: Float = 0f
    private var lastFingerScreenY: Float = 0f
    private var fingerMovedBeyondSlop: Boolean = false
    private val touchSlopPx = dpToPx(8f)

    private val baseCanvasView = WhiteboardBaseView(context)
    private val inProgressStrokesView = InProgressStrokesView(context)
    private val motionEventPredictor: MotionEventPredictor
    private val canvasStrokeRenderer: CanvasStrokeRenderer = CanvasStrokeRenderer.create()
    private val scaleGestureDetector: ScaleGestureDetector

    private val finishedStrokesListener = object : InProgressStrokesFinishedListener {
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
            for ((strokeId, finishedScreenStroke) in strokes) {
                val meta = wetMetaById.remove(strokeId) ?: continue
                if (currentDocHash.isBlank()) continue

                val worldPoints = InkStrokeSerializer.extractNormalizedPointsFromScreenStroke(
                    screenStroke = finishedScreenStroke,
                    screenToNormalizedMatrix = meta.screenToWorldMatrix
                )
                if (worldPoints.isEmpty()) continue

                val entity = WhiteboardStrokeEntity(
                    strokeId = UUID.randomUUID().toString(),
                    docHash = currentDocHash,
                    toolType = if (meta.tool == InkTool.HIGHLIGHTER) InkTool.HIGHLIGHTER.name else InkTool.PEN.name,
                    colorArgb = meta.colorArgb,
                    brushSize = meta.worldBrushSize,
                    strokeDataBlob = InkStrokeSerializer.serializePoints(worldPoints),
                    createdAt = System.currentTimeMillis()
                )
                InkStrokeSerializer.toWhiteboardStroke(entity)?.let { (st, isHl) ->
                    dryStrokes.add(RenderableWbStroke(entity, st, isHl))
                }
                baseCanvasView.invalidate()
                onStrokeCommitted?.invoke(entity)
            }
            inProgressStrokesView.removeFinishedStrokes(strokes.keys)
        }
    }

    init {
        setBackgroundColor(Color.parseColor("#FAFBFD"))
        clipChildren = true
        isFocusable = true
        isFocusableInTouchMode = true

        addView(baseCanvasView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(inProgressStrokesView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        inProgressStrokesView.addFinishedStrokesListener(finishedStrokesListener)
        motionEventPredictor = MotionEventPredictor.newInstance(this)

        scaleGestureDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val oldScale = zoomScale
                    val newScale = (oldScale * detector.scaleFactor).coerceIn(minZoom, maxZoom)
                    if (abs(newScale - oldScale) < 0.001f) return false
                    val ratio = newScale / oldScale
                    val fx = detector.focusX
                    val fy = detector.focusY
                    worldPanX = fx - (fx - worldPanX) * ratio
                    worldPanY = fy - (fy - worldPanY) * ratio
                    zoomScale = newScale
                    baseCanvasView.invalidate()
                    return true
                }
            }
        )
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    override fun onDetachedFromWindow() {
        inProgressStrokesView.removeFinishedStrokesListener(finishedStrokesListener)
        bitmapCache.values.forEach { if (!it.isRecycled) it.recycle() }
        bitmapCache.clear()
        super.onDetachedFromWindow()
    }

    fun updateState(
        docHash: String,
        newItems: List<WhiteboardItemEntity>,
        newStrokes: List<WhiteboardStrokeEntity>,
        config: InkToolConfig
    ) {
        toolConfig = config
        if (docHash != currentDocHash) {
            currentDocHash = docHash
            inProgressStrokesView.cancelUnfinishedStrokes()
            wetMetaById.clear()
            activeWetStrokeId = null
            activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
            worldPanX = 60f
            worldPanY = 60f
            zoomScale = 1f
        }
        if (newItems != persistedItems) {
            persistedItems = newItems
            items.clear()
            items.addAll(newItems.sortedBy { it.zIndex })
            // Evict unused bitmaps
            val activePaths = newItems.map { it.imagePath }.toSet()
            val iter = bitmapCache.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key !in activePaths) {
                    if (!entry.value.isRecycled) entry.value.recycle()
                    iter.remove()
                }
            }
            baseCanvasView.invalidate()
        }
        if (newStrokes != persistedStrokes) {
            persistedStrokes = newStrokes
            dryStrokes.clear()
            for (entity in newStrokes) {
                InkStrokeSerializer.toWhiteboardStroke(entity)?.let { (st, isHl) ->
                    dryStrokes.add(RenderableWbStroke(entity, st, isHl))
                }
            }
            baseCanvasView.invalidate()
        }
    }

    fun recenterView() {
        if (items.isNotEmpty()) {
            val first = items.last()
            zoomScale = 1f
            worldPanX = (width * 0.5f - (first.worldX + first.worldWidth * 0.5f)).coerceIn(-20000f, 20000f)
            worldPanY = (height * 0.35f - first.worldY).coerceIn(-20000f, 20000f)
        } else {
            zoomScale = 1f
            worldPanX = 60f
            worldPanY = 60f
        }
        baseCanvasView.invalidate()
    }

    private fun buildWorldToScreenMatrix(): Matrix = Matrix().apply {
        setScale(zoomScale, zoomScale)
        postTranslate(worldPanX, worldPanY)
    }

    private fun buildScreenToWorldMatrix(): Matrix {
        val inv = Matrix()
        buildWorldToScreenMatrix().invert(inv)
        return inv
    }

    private fun screenToWorld(sx: Float, sy: Float): Pair<Float, Float> {
        return ((sx - worldPanX) / zoomScale) to ((sy - worldPanY) / zoomScale)
    }

    private fun worldToScreenRect(item: WhiteboardItemEntity): RectF {
        val left = item.worldX * zoomScale + worldPanX
        val top = item.worldY * zoomScale + worldPanY
        val right = (item.worldX + item.worldWidth) * zoomScale + worldPanX
        val bottom = (item.worldY + item.worldHeight) * zoomScale + worldPanY
        return RectF(left, top, right, bottom)
    }

    private fun isStylusBarrelPressed(event: MotionEvent): Boolean {
        val state = event.buttonState
        val held = (state and (
            MotionEvent.BUTTON_STYLUS_PRIMARY or
                MotionEvent.BUTTON_STYLUS_SECONDARY or
                MotionEvent.BUTTON_SECONDARY
            )) != 0
        return held || isHardwareBarrelHeld
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode in 311..314) {
            isHardwareBarrelHeld = event.action == KeyEvent.ACTION_DOWN
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        val toolType = if (actionIndex in 0 until event.pointerCount) {
            event.getToolType(actionIndex)
        } else MotionEvent.TOOL_TYPE_UNKNOWN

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

        return true
    }

    private fun handleFingerEvent(event: MotionEvent): Boolean {
        scaleGestureDetector.onTouchEvent(event)
        if (scaleGestureDetector.isInProgress) {
            fingerDragMode = FingerDragMode.NONE
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeFingerPointerId = event.getPointerId(0)
                downScreenX = event.x
                downScreenY = event.y
                lastFingerScreenX = event.x
                lastFingerScreenY = event.y
                fingerMovedBeyondSlop = false

                // Hit test cards from topmost (highest zIndex) down
                val hitCard = items.asReversed().firstOrNull { item ->
                    worldToScreenRect(item).contains(event.x, event.y)
                }
                if (hitCard != null) {
                    val rect = worldToScreenRect(hitCard)
                    val resizeZone = dpToPx(34f)
                    if (event.x >= rect.right - resizeZone && event.y >= rect.bottom - resizeZone) {
                        fingerDragMode = FingerDragMode.RESIZE_CARD
                        activeCardId = hitCard.itemId
                    } else {
                        fingerDragMode = FingerDragMode.MOVE_CARD
                        activeCardId = hitCard.itemId
                    }
                } else {
                    fingerDragMode = FingerDragMode.PAN_CANVAS
                    activeCardId = null
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = event.findPointerIndex(activeFingerPointerId)
                if (ptrIdx < 0) return true
                val sx = event.getX(ptrIdx)
                val sy = event.getY(ptrIdx)
                val dx = sx - lastFingerScreenX
                val dy = sy - lastFingerScreenY

                if (!fingerMovedBeyondSlop &&
                    hypot((sx - downScreenX).toDouble(), (sy - downScreenY).toDouble()) > touchSlopPx
                ) {
                    fingerMovedBeyondSlop = true
                }

                when (fingerDragMode) {
                    FingerDragMode.PAN_CANVAS -> {
                        worldPanX += dx
                        worldPanY += dy
                        baseCanvasView.invalidate()
                    }
                    FingerDragMode.MOVE_CARD -> {
                        if (fingerMovedBeyondSlop) {
                            val idx = items.indexOfFirst { it.itemId == activeCardId }
                            if (idx >= 0) {
                                val card = items[idx]
                                items[idx] = card.copy(
                                    worldX = card.worldX + dx / zoomScale,
                                    worldY = card.worldY + dy / zoomScale
                                )
                                baseCanvasView.invalidate()
                            }
                        }
                    }
                    FingerDragMode.RESIZE_CARD -> {
                        val idx = items.indexOfFirst { it.itemId == activeCardId }
                        if (idx >= 0) {
                            val card = items[idx]
                            val aspect = (card.worldHeight / card.worldWidth.coerceAtLeast(1f)).coerceIn(0.2f, 5f)
                            val newW = (card.worldWidth + dx / zoomScale).coerceIn(120f, 1600f)
                            items[idx] = card.copy(
                                worldWidth = newW,
                                worldHeight = newW * aspect
                            )
                            baseCanvasView.invalidate()
                        }
                    }
                    FingerDragMode.NONE -> Unit
                }

                lastFingerScreenX = sx
                lastFingerScreenY = sy
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!fingerMovedBeyondSlop && event.actionMasked == MotionEvent.ACTION_UP) {
                    handleCardButtonTap(event.x, event.y)
                } else if (fingerDragMode == FingerDragMode.MOVE_CARD || fingerDragMode == FingerDragMode.RESIZE_CARD) {
                    items.firstOrNull { it.itemId == activeCardId }?.let { updated ->
                        onItemUpdated?.invoke(updated)
                    }
                }
                fingerDragMode = FingerDragMode.NONE
                activeCardId = null
                activeFingerPointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return true
    }

    private fun handleCardButtonTap(sx: Float, sy: Float) {
        val badgeW = dpToPx(58f)
        val badgeH = dpToPx(28f)
        val delSize = dpToPx(30f)

        for (card in items.asReversed()) {
            val rect = worldToScreenRect(card)
            // Top-left [P.X] jump badge
            val jumpRect = RectF(rect.left, rect.top, rect.left + badgeW, rect.top + badgeH)
            if (jumpRect.contains(sx, sy)) {
                onJumpToPdfPage?.invoke(card.pageIdx)
                return
            }
            // Top-right × delete badge
            val delRect = RectF(rect.right - delSize, rect.top, rect.right, rect.top + delSize)
            if (delRect.contains(sx, sy)) {
                onItemDeleted?.invoke(card.itemId)
                return
            }
        }
    }

    private fun handleStylusEvent(event: MotionEvent): Boolean {
        motionEventPredictor.record(event)
        val action = event.actionMasked
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val pointerToolType = event.getToolType(actionIndex)

        val barrelHeld = pointerToolType == MotionEvent.TOOL_TYPE_ERASER || isStylusBarrelPressed(event)
        val effectiveTool = when {
            barrelHeld -> InkTool.ERASER
            toolConfig.tool == InkTool.LASSO -> InkTool.PEN // Whiteboard doesn't need PDF lasso; default to Pen
            else -> toolConfig.tool
        }

        if (action == MotionEvent.ACTION_MOVE && barrelHeld && activeWetStrokeId != null) {
            activeWetStrokeId?.let { id ->
                inProgressStrokesView.cancelStroke(id, event)
                wetMetaById.remove(id)
            }
            activeWetStrokeId = null
            val ptrIdx = event.findPointerIndex(activeStylusPointerId).coerceAtLeast(0)
            beginErase(event.getX(ptrIdx), event.getY(ptrIdx))
            return true
        }

        return when {
            isErasing -> handleEraserStylus(event, action, actionIndex, pointerId)
            activeWetStrokeId != null -> handleWetInkStylus(event, action, pointerId, effectiveTool)
            effectiveTool == InkTool.ERASER -> handleEraserStylus(event, action, actionIndex, pointerId)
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
                activeStylusPointerId = pointerId

                val isHl = tool == InkTool.HIGHLIGHTER
                val colorArgb = if (isHl) toolConfig.highlighterColorArgb else toolConfig.penColorArgb
                val normSize = if (isHl) toolConfig.highlighterSizeNormalized else toolConfig.penSizeNormalized
                val worldBrushSize = (normSize * 900f).coerceAtLeast(0.6f)
                val screenBrushSize = (worldBrushSize * zoomScale).coerceAtLeast(0.8f)

                val wetBrush = Brush.createWithColorIntArgb(
                    family = if (isHl) StockBrushes.highlighter() else StockBrushes.pressurePen(),
                    colorIntArgb = colorArgb,
                    size = screenBrushSize,
                    epsilon = 0.12f
                )
                val strokeId = inProgressStrokesView.startStroke(
                    event = event,
                    pointerId = pointerId,
                    brush = wetBrush
                )
                activeWetStrokeId = strokeId
                wetMetaById[strokeId] = ActiveWbWetMeta(
                    tool = tool,
                    colorArgb = colorArgb,
                    worldBrushSize = worldBrushSize,
                    screenToWorldMatrix = buildScreenToWorldMatrix()
                )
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
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId != activeStylusPointerId) return true
                val strokeId = activeWetStrokeId
                if (strokeId != null) {
                    val isCanceled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        (event.flags and MotionEvent.FLAG_CANCELED) != 0
                    if (isCanceled) {
                        inProgressStrokesView.cancelStroke(strokeId, event)
                        wetMetaById.remove(strokeId)
                    } else {
                        inProgressStrokesView.finishStroke(event, pointerId, strokeId)
                    }
                }
                activeWetStrokeId = null
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
            }

            MotionEvent.ACTION_CANCEL -> {
                activeWetStrokeId?.let { id ->
                    inProgressStrokesView.cancelStroke(id, event)
                    wetMetaById.remove(id)
                }
                activeWetStrokeId = null
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return true
    }

    private fun beginErase(sx: Float, sy: Float) {
        isErasing = true
        showEraserCursor = true
        eraserCursorX = sx
        eraserCursorY = sy
        lastEraserScreenX = sx
        lastEraserScreenY = sy
        pendingRemovedStrokeIds.clear()
        pendingAddedStrokes.clear()
        eraserTrailPath.reset()
        eraserTrailPath.moveTo(sx, sy)
        sweepEraseWorld(sx, sy, sx, sy)
        baseCanvasView.invalidate()
    }

    private fun finishErase() {
        if (isErasing && (pendingRemovedStrokeIds.isNotEmpty() || pendingAddedStrokes.isNotEmpty())) {
            if (pendingAddedStrokes.isNotEmpty()) {
                onStrokesReplaced?.invoke(
                    pendingRemovedStrokeIds.toList(),
                    pendingAddedStrokes.values.toList()
                )
            } else {
                onStrokesErased?.invoke(pendingRemovedStrokeIds.toList())
            }
        }
        pendingRemovedStrokeIds.clear()
        pendingAddedStrokes.clear()
        isErasing = false
        showEraserCursor = false
        eraserTrailPath.reset()
        baseCanvasView.invalidate()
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
                beginErase(event.getX(actionIndex), event.getY(actionIndex))
            }
            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = event.findPointerIndex(activeStylusPointerId)
                if (!isErasing || ptrIdx < 0) return true
                for (h in 0 until event.historySize) {
                    val hx = event.getHistoricalX(ptrIdx, h)
                    val hy = event.getHistoricalY(ptrIdx, h)
                    eraserTrailPath.lineTo(hx, hy)
                    sweepEraseWorld(lastEraserScreenX, lastEraserScreenY, hx, hy)
                    lastEraserScreenX = hx
                    lastEraserScreenY = hy
                }
                val sx = event.getX(ptrIdx)
                val sy = event.getY(ptrIdx)
                eraserTrailPath.lineTo(sx, sy)
                eraserCursorX = sx
                eraserCursorY = sy
                sweepEraseWorld(lastEraserScreenX, lastEraserScreenY, sx, sy)
                lastEraserScreenX = sx
                lastEraserScreenY = sy
                baseCanvasView.invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                finishErase()
                activeStylusPointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
        return true
    }

    private fun sweepEraseWorld(startSx: Float, startSy: Float, endSx: Float, endSy: Float) {
        if (dryStrokes.isEmpty()) return
        val (wx0, wy0) = screenToWorld(startSx, startSy)
        val (wx1, wy1) = screenToWorld(endSx, endSy)
        val eraserRadiusWorld = (InkCoordinateMapper.normalizedBrushSizeToInkSpace(toolConfig.eraserRadiusNormalized) / zoomScale)
            .coerceIn(6f, 80f)

        val updated = mutableListOf<RenderableWbStroke>()
        var changed = false

        for (item in dryStrokes) {
            val worldPts = InkStrokeSerializer.deserializePoints(item.entity.strokeDataBlob)
            if (worldPts.isEmpty()) continue
            val fragments = InkStrokeSplitter.splitStrokeByEraserSegment(
                points = worldPts,
                segStartX = wx0,
                segStartY = wy0,
                segEndX = wx1,
                segEndY = wy1,
                eraserRadius = eraserRadiusWorld
            )
            if (fragments == null) {
                updated.add(item)
            } else {
                changed = true
                val origId = item.entity.strokeId
                if (pendingAddedStrokes.remove(origId) == null) {
                    pendingRemovedStrokeIds.add(origId)
                }
                if (toolConfig.eraserMode == EraserMode.PARTIAL) {
                    for (fragPts in fragments) {
                        val newEntity = item.entity.copy(
                            strokeId = UUID.randomUUID().toString(),
                            strokeDataBlob = InkStrokeSerializer.serializePoints(fragPts),
                            createdAt = System.currentTimeMillis()
                        )
                        InkStrokeSerializer.toWhiteboardStroke(newEntity)?.let { (st, isHl) ->
                            pendingAddedStrokes[newEntity.strokeId] = newEntity
                            updated.add(RenderableWbStroke(newEntity, st, isHl))
                        }
                    }
                }
            }
        }

        if (changed) {
            dryStrokes.clear()
            dryStrokes.addAll(updated)
        }
    }

    private fun getCardBitmap(path: String): Bitmap? {
        bitmapCache[path]?.let { if (!it.isRecycled) return it }
        val file = File(path)
        if (!file.exists()) return null
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        bitmapCache[path] = bmp
        return bmp
    }

    private inner class WhiteboardBaseView(context: Context) : View(context) {

        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.FILL
        }
        private val cardShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            setShadowLayer(dpToPx(6f), 0f, dpToPx(2f), Color.argb(38, 15, 23, 42))
        }
        private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(1.2f)
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 37, 99, 235)
            style = Paint.Style.FILL
        }
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dpToPx(11f)
            isFakeBoldText = true
        }
        private val delBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 100, 116, 139)
            style = Paint.Style.FILL
        }
        private val resizeHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        private val multiplyLayerPaint = Paint().apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                blendMode = BlendMode.MULTIPLY
            }
        }
        private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EF4444")
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(1.8f)
        }
        private val eraserTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(55, 239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = dpToPx(14f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            drawInfiniteDotGrid(canvas)
            drawExcerptCards(canvas)
            drawDryStrokes(canvas)

            if (isErasing) {
                canvas.drawPath(eraserTrailPath, eraserTrailPaint)
            }
            if (showEraserCursor) {
                val r = dpToPx(12f)
                canvas.drawCircle(eraserCursorX, eraserCursorY, r, eraserCursorPaint)
            }
        }

        private fun drawInfiniteDotGrid(canvas: Canvas) {
            var stepScreen = 28f * zoomScale
            while (stepScreen < 18f) stepScreen *= 2f
            while (stepScreen > 72f) stepScreen *= 0.5f

            val startX = ((worldPanX % stepScreen) + stepScreen) % stepScreen
            val startY = ((worldPanY % stepScreen) + stepScreen) % stepScreen
            val dotRadius = dpToPx(1.1f).coerceIn(1.2f, 2.2f)

            var y = startY
            while (y < height) {
                var x = startX
                while (x < width) {
                    canvas.drawCircle(x, y, dotRadius, dotPaint)
                    x += stepScreen
                }
                y += stepScreen
            }
        }

        private fun drawExcerptCards(canvas: Canvas) {
            val corner = dpToPx(8f)
            val pad = dpToPx(4f)
            val badgeW = dpToPx(46f)
            val badgeH = dpToPx(22f)
            val delR = dpToPx(11f)

            for (card in items) {
                val rect = worldToScreenRect(card)
                if (rect.right < -40f || rect.left > width + 40f || rect.bottom < -40f || rect.top > height + 40f) {
                    continue
                }
                canvas.drawRoundRect(rect, corner, corner, cardShadowPaint)
                getCardBitmap(card.imagePath)?.let { bmp ->
                    val imgRect = RectF(rect.left + pad, rect.top + pad, rect.right - pad, rect.bottom - pad)
                    canvas.drawBitmap(bmp, null, imgRect, null)
                }
                canvas.drawRoundRect(rect, corner, corner, cardBorderPaint)

                // Top-left [P.X] jump badge
                val badgeRect = RectF(rect.left + dpToPx(6f), rect.top + dpToPx(6f), rect.left + dpToPx(6f) + badgeW, rect.top + dpToPx(6f) + badgeH)
                canvas.drawRoundRect(badgeRect, dpToPx(6f), dpToPx(6f), badgeBgPaint)
                val label = "P.${card.pageIdx + 1}"
                canvas.drawText(label, badgeRect.left + dpToPx(8f), badgeRect.bottom - dpToPx(6f), badgeTextPaint)

                // Top-right × delete circle
                val cx = rect.right - dpToPx(14f)
                val cy = rect.top + dpToPx(14f)
                canvas.drawCircle(cx, cy, delR, delBgPaint)
                val cross = dpToPx(4f)
                val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    strokeWidth = dpToPx(1.8f)
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawLine(cx - cross, cy - cross, cx + cross, cy + cross, crossPaint)
                canvas.drawLine(cx + cross, cy - cross, cx - cross, cy + cross, crossPaint)

                // Bottom-right resize grip
                val g1 = dpToPx(12f)
                val g2 = dpToPx(6f)
                canvas.drawLine(rect.right - g1, rect.bottom - dpToPx(3f), rect.right - dpToPx(3f), rect.bottom - g1, resizeHandlePaint)
                canvas.drawLine(rect.right - g2, rect.bottom - dpToPx(3f), rect.right - dpToPx(3f), rect.bottom - g2, resizeHandlePaint)
            }
        }

        private fun drawDryStrokes(canvas: Canvas) {
            if (dryStrokes.isEmpty()) return
            val worldToScreen = buildWorldToScreenMatrix()

            val highlighters = dryStrokes.filter { it.isHighlighter }
            if (highlighters.isNotEmpty()) {
                val saveLayer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), multiplyLayerPaint)
                canvas.save()
                canvas.concat(worldToScreen)
                for (hl in highlighters) {
                    canvasStrokeRenderer.draw(canvas, hl.stroke, worldToScreen)
                }
                canvas.restore()
                canvas.restoreToCount(saveLayer)
            }

            val pens = dryStrokes.filter { !it.isHighlighter }
            if (pens.isNotEmpty()) {
                canvas.save()
                canvas.concat(worldToScreen)
                for (pen in pens) {
                    canvasStrokeRenderer.draw(canvas, pen.stroke, worldToScreen)
                }
                canvas.restore()
            }
        }
    }
}
