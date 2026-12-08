package com.paperreader.domain.ink

import android.graphics.Matrix
import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import com.paperreader.data.local.InkStrokeEntity
import com.paperreader.data.local.WhiteboardStrokeEntity
import com.paperreader.domain.model.InkTool
import com.paperreader.domain.model.NormalizedStrokePoint
import com.paperreader.domain.model.RenderableInkStroke
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * 笔迹归一化点集序列化 & Jetpack Ink Stroke 重建器：
 * - Room 中持久化 [0,1]x[0,1] 归一化点流 (x, y, pressure, tiltRadians, orientationRadians, elapsedTimeMillis)
 * - 渲染前重建为等比 Ink 空间 [0,1000]x[0,1000*aspect] 的 Jetpack Ink Stroke，任意缩放严丝合缝
 */
object InkStrokeSerializer {

    private const val MAGIC = 0x5052494B // "PRIK"
    private const val FORMAT_VERSION = 1

    fun serializePoints(points: List<NormalizedStrokePoint>): ByteArray {
        val baos = ByteArrayOutputStream(12 + points.size * 28)
        DataOutputStream(baos).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(FORMAT_VERSION)
            out.writeInt(points.size)
            for (pt in points) {
                out.writeFloat(pt.x)
                out.writeFloat(pt.y)
                out.writeFloat(pt.pressure)
                out.writeFloat(pt.tiltRadians)
                out.writeFloat(pt.orientationRadians)
                out.writeLong(pt.elapsedTimeMillis)
            }
        }
        return baos.toByteArray()
    }

    fun deserializePoints(blob: ByteArray): List<NormalizedStrokePoint> {
        if (blob.size < 12) return emptyList()
        return runCatching {
            DataInputStream(ByteArrayInputStream(blob)).use { input ->
                val magic = input.readInt()
                if (magic != MAGIC) return emptyList()
                val version = input.readInt()
                if (version != FORMAT_VERSION) return emptyList()
                val count = input.readInt().coerceIn(0, 100_000)
                val list = ArrayList<NormalizedStrokePoint>(count)
                repeat(count) {
                    list.add(
                        NormalizedStrokePoint(
                            x = input.readFloat(),
                            y = input.readFloat(),
                            pressure = input.readFloat(),
                            tiltRadians = input.readFloat(),
                            orientationRadians = input.readFloat(),
                            elapsedTimeMillis = input.readLong()
                        )
                    )
                }
                list
            }
        }.getOrDefault(emptyList())
    }

    /**
     * 将屏幕空间生成的湿墨 Stroke，通过 pageTransformMatrix 逆矩阵提取为 PDF 归一化点流
     */
    fun extractNormalizedPointsFromScreenStroke(
        screenStroke: Stroke,
        screenToNormalizedMatrix: Matrix
    ): List<NormalizedStrokePoint> {
        val inputs = screenStroke.inputs
        val count = inputs.size
        if (count == 0) return emptyList()

        val scratch = StrokeInput()
        val pts = FloatArray(2)
        val result = ArrayList<NormalizedStrokePoint>(count)
        var lastTime = -1L

        for (i in 0 until count) {
            inputs.populate(i, scratch)
            pts[0] = scratch.x
            pts[1] = scratch.y
            screenToNormalizedMatrix.mapPoints(pts)

            val t = maxOf(scratch.elapsedTimeMillis, if (lastTime < 0L) 0L else lastTime)
            lastTime = t

            result.add(
                NormalizedStrokePoint(
                    x = pts[0],
                    y = pts[1],
                    pressure = scratch.pressure,
                    tiltRadians = scratch.tiltRadians,
                    orientationRadians = scratch.orientationRadians,
                    elapsedTimeMillis = t
                )
            )
        }
        return result
    }

    /**
     * 根据数据库中的归一化实体重建 Jetpack Ink Dry Stroke（位于等比 Ink 空间）
     */
    fun toRenderableStroke(
        entity: InkStrokeEntity,
        pageAspectRatio: Float
    ): RenderableInkStroke? {
        val points = deserializePoints(entity.strokeDataBlob)
        if (points.isEmpty()) return null

        val isHighlighter = entity.toolType == InkTool.HIGHLIGHTER.name
        val brushFamily = if (isHighlighter) {
            StockBrushes.highlighter()
        } else {
            StockBrushes.pressurePen()
        }
        val inkBrushSize = InkCoordinateMapper.normalizedBrushSizeToInkSpace(entity.brushSize)
        val brush = Brush.createWithColorIntArgb(
            family = brushFamily,
            colorIntArgb = entity.colorArgb,
            size = inkBrushSize,
            epsilon = 0.12f
        )

        val batch = MutableStrokeInputBatch()
        val scratch = StrokeInput()
        var lastTime = 0L

        for ((idx, pt) in points.withIndex()) {
            val (inkX, inkY) = InkCoordinateMapper.normalizedToInkSpace(pt.x, pt.y, pageAspectRatio)
            val monotonicTime = if (idx == 0) pt.elapsedTimeMillis.coerceAtLeast(0L)
            else maxOf(pt.elapsedTimeMillis, lastTime)
            lastTime = monotonicTime

            val validPressure = if (pt.pressure in 0f..1f) pt.pressure else StrokeInput.NO_PRESSURE
            val validTilt = if (pt.tiltRadians in 0f..1.5708f) pt.tiltRadians else StrokeInput.NO_TILT
            val validOrientation = if (pt.orientationRadians in 0f..6.2832f) pt.orientationRadians else StrokeInput.NO_ORIENTATION

            scratch.update(
                x = inkX,
                y = inkY,
                elapsedTimeMillis = monotonicTime,
                toolType = InputToolType.STYLUS,
                pressure = validPressure,
                tiltRadians = validTilt,
                orientationRadians = validOrientation
            )
            runCatching { batch.add(scratch) }
        }

        if (batch.size == 0) return null
        val stroke = Stroke(brush = brush, inputs = batch)
        return RenderableInkStroke(
            entity = entity,
            stroke = stroke,
            isHighlighter = isHighlighter
        )
    }

    /**
     * 创建用于 InProgressStrokesView 的屏幕空间实时湿墨画笔
     */
    fun createScreenWetBrush(
        tool: InkTool,
        colorArgb: Int,
        normalizedBrushSize: Float,
        pageDisplayWidth: Float
    ): Brush {
        val family = if (tool == InkTool.HIGHLIGHTER) {
            StockBrushes.highlighter()
        } else {
            StockBrushes.pressurePen()
        }
        val screenSize = InkCoordinateMapper.normalizedBrushSizeToScreen(
            normalizedSize = normalizedBrushSize,
            pageDisplayWidth = pageDisplayWidth
        )
        return Brush.createWithColorIntArgb(
            family = family,
            colorIntArgb = colorArgb,
            size = screenSize,
            epsilon = 0.12f
        )
    }

    /**
     * 将白板世界坐标实体重建为 Jetpack Ink Stroke（直接位于白板世界坐标系）
     */
    fun toWhiteboardStroke(entity: WhiteboardStrokeEntity): Pair<Stroke, Boolean>? {
        val points = deserializePoints(entity.strokeDataBlob)
        if (points.isEmpty()) return null

        val isHighlighter = entity.toolType == InkTool.HIGHLIGHTER.name
        val brushFamily = if (isHighlighter) StockBrushes.highlighter() else StockBrushes.pressurePen()
        val brush = Brush.createWithColorIntArgb(
            family = brushFamily,
            colorIntArgb = entity.colorArgb,
            size = entity.brushSize.coerceAtLeast(0.6f),
            epsilon = 0.12f
        )

        val batch = MutableStrokeInputBatch()
        val scratch = StrokeInput()
        var lastTime = 0L

        for ((idx, pt) in points.withIndex()) {
            val monotonicTime = if (idx == 0) pt.elapsedTimeMillis.coerceAtLeast(0L)
            else maxOf(pt.elapsedTimeMillis, lastTime)
            lastTime = monotonicTime

            val validPressure = if (pt.pressure in 0f..1f) pt.pressure else StrokeInput.NO_PRESSURE
            val validTilt = if (pt.tiltRadians in 0f..1.5708f) pt.tiltRadians else StrokeInput.NO_TILT
            val validOrientation = if (pt.orientationRadians in 0f..6.2832f) pt.orientationRadians else StrokeInput.NO_ORIENTATION

            scratch.update(
                x = pt.x,
                y = pt.y,
                elapsedTimeMillis = monotonicTime,
                toolType = InputToolType.STYLUS,
                pressure = validPressure,
                tiltRadians = validTilt,
                orientationRadians = validOrientation
            )
            runCatching { batch.add(scratch) }
        }

        if (batch.size == 0) return null
        return Stroke(brush = brush, inputs = batch) to isHighlighter
    }
}
