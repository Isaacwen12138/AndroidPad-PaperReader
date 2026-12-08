package com.paperreader.domain.ink

import android.graphics.Matrix
import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.domain.model.PageTransformState

/**
 * 纯数学坐标转换工具（不依赖 Android View 生命周期，方便单元测试验证）
 */
object InkCoordinateMapper {

    /**
     * 屏幕坐标 -> PDF 归一化坐标 [0,1]x[0,1]
     */
    fun screenToNormalized(
        screenX: Float,
        screenY: Float,
        pageLeft: Float,
        pageTop: Float,
        pageDisplayWidth: Float,
        pageDisplayHeight: Float
    ): Pair<Float, Float> {
        if (pageDisplayWidth <= 0f || pageDisplayHeight <= 0f) return 0f to 0f
        val nx = (screenX - pageLeft) / pageDisplayWidth
        val ny = (screenY - pageTop) / pageDisplayHeight
        return nx to ny
    }

    /**
     * PDF 归一化坐标 [0,1]x[0,1] -> 屏幕坐标
     */
    fun normalizedToScreen(
        nx: Float,
        ny: Float,
        pageLeft: Float,
        pageTop: Float,
        pageDisplayWidth: Float,
        pageDisplayHeight: Float
    ): Pair<Float, Float> {
        return (pageLeft + nx * pageDisplayWidth) to (pageTop + ny * pageDisplayHeight)
    }

    /**
     * 使用 Matrix 将屏幕点转换为 PDF 归一化坐标
     */
    fun mapPointWithMatrix(x: Float, y: Float, matrix: Matrix): Pair<Float, Float> {
        val pts = floatArrayOf(x, y)
        matrix.mapPoints(pts)
        return pts[0] to pts[1]
    }

    /**
     * 归一化坐标 [0,1]x[0,1] -> 等比 Ink 空间 [0,1000]x[0,1000*aspect]
     */
    fun normalizedToInkSpace(nx: Float, ny: Float, pageAspectRatio: Float): Pair<Float, Float> {
        val refW = PageTransformState.INK_REF_WIDTH
        return (nx * refW) to (ny * refW * pageAspectRatio)
    }

    /**
     * 等比 Ink 空间 -> 归一化坐标 [0,1]x[0,1]
     */
    fun inkSpaceToNormalized(inkX: Float, inkY: Float, pageAspectRatio: Float): Pair<Float, Float> {
        val refW = PageTransformState.INK_REF_WIDTH
        val refH = refW * pageAspectRatio.coerceAtLeast(0.1f)
        return (inkX / refW) to (inkY / refH)
    }

    /**
     * 屏幕像素画笔粗细 -> 相对页面宽度的归一化粗细
     */
    fun screenBrushSizeToNormalized(screenSizePx: Float, pageDisplayWidth: Float): Float {
        if (pageDisplayWidth <= 0f) return 0.0022f
        return (screenSizePx / pageDisplayWidth).coerceIn(0.0003f, 0.12f)
    }

    /**
     * 相对页面宽度的归一化粗细 -> 屏幕像素粗细（支持极细 0.6px 笔迹）
     */
    fun normalizedBrushSizeToScreen(normalizedSize: Float, pageDisplayWidth: Float): Float {
        return (normalizedSize * pageDisplayWidth).coerceAtLeast(0.6f)
    }

    /**
     * 相对页面宽度的归一化粗细 -> 等比 Ink 空间粗细
     */
    fun normalizedBrushSizeToInkSpace(normalizedSize: Float): Float {
        return (normalizedSize * PageTransformState.INK_REF_WIDTH).coerceAtLeast(0.3f)
    }

    /**
     * 将自由圈选的屏幕点集计算为 PDF 归一化外接矩形
     */
    fun screenPolygonToNormalizedBBox(
        screenPoints: List<Pair<Float, Float>>,
        pageLeft: Float,
        pageTop: Float,
        pageDisplayWidth: Float,
        pageDisplayHeight: Float
    ): NormalizedBBox? {
        if (screenPoints.size < 3 || pageDisplayWidth <= 0f || pageDisplayHeight <= 0f) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for ((sx, sy) in screenPoints) {
            val (nx, ny) = screenToNormalized(sx, sy, pageLeft, pageTop, pageDisplayWidth, pageDisplayHeight)
            if (nx < minX) minX = nx
            if (ny < minY) minY = ny
            if (nx > maxX) maxX = nx
            if (ny > maxY) maxY = ny
        }
        val x0 = minX.coerceIn(0f, 1f)
        val y0 = minY.coerceIn(0f, 1f)
        val x1 = maxX.coerceIn(0f, 1f)
        val y1 = maxY.coerceIn(0f, 1f)
        if ((x1 - x0) < 0.015f || (y1 - y0) < 0.015f) return null
        return NormalizedBBox(x0, y0, x1, y1)
    }
}
