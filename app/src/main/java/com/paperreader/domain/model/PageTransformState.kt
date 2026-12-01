package com.paperreader.domain.model

import android.graphics.Matrix
import android.graphics.RectF

/**
 * 统一的 PDF 页面视口变换契约：
 * - 维护页面在屏幕视口中的精确矩形 (pageRectOnScreen)
 * - 暴露 pageTransformMatrix: Normalized [0,1]x[0,1] -> Screen px
 * - 暴露 inkToScreenMatrix: Isotropic Ink Space [0,1000]x[0,1000*aspect] -> Screen px (纯等比缩放+平移)
 */
data class PageTransformState(
    val viewportWidthPx: Float = 0f,
    val viewportHeightPx: Float = 0f,
    val pageWidthPt: Float = 595f,
    val pageHeightPt: Float = 842f,
    val zoomScale: Float = 1f,
    val panOffsetX: Float = 0f,
    val panOffsetY: Float = 0f
) {
    val pageAspectRatio: Float
        get() = if (pageWidthPt > 0f) pageHeightPt / pageWidthPt else 1.4142f

    /**
     * zoomScale = 1f 时页面适配视口的基础显示尺寸（留少量边距）
     */
    fun computeBasePageSize(): Pair<Float, Float> {
        if (viewportWidthPx <= 0f || viewportHeightPx <= 0f) return 0f to 0f
        val margin = 24f
        val availW = (viewportWidthPx - margin * 2f).coerceAtLeast(1f)
        val availH = (viewportHeightPx - margin * 2f).coerceAtLeast(1f)
        val fitScale = minOf(availW / pageWidthPt.coerceAtLeast(1f), availH / pageHeightPt.coerceAtLeast(1f))
        return (pageWidthPt * fitScale) to (pageHeightPt * fitScale)
    }

    /**
     * 当前缩放和平移后，PDF 页面在屏幕坐标系中的矩形区域
     */
    fun computePageRect(): RectF {
        val (baseW, baseH) = computeBasePageSize()
        val displayW = baseW * zoomScale
        val displayH = baseH * zoomScale
        val left = (viewportWidthPx - displayW) * 0.5f + panOffsetX
        val top = (viewportHeightPx - displayH) * 0.5f + panOffsetY
        return RectF(left, top, left + displayW, top + displayH)
    }

    /**
     * 规范矩阵：PDF 归一化坐标 [0,1]x[0,1] -> 屏幕像素坐标
     */
    fun buildPageTransformMatrix(): Matrix {
        val rect = computePageRect()
        return Matrix().apply {
            setScale(rect.width(), rect.height())
            postTranslate(rect.left, rect.top)
        }
    }

    /**
     * 逆矩阵：屏幕像素坐标 -> PDF 归一化坐标 [0,1]x[0,1]
     */
    fun buildScreenToNormalizedMatrix(): Matrix {
        val inverse = Matrix()
        val forward = buildPageTransformMatrix()
        forward.invert(inverse)
        return inverse
    }

    /**
     * 等比 Ink 渲染矩阵：[0, INK_REF_WIDTH]x[0, INK_REF_WIDTH * aspect] -> 屏幕像素坐标
     * 纯等比缩放 + 平移，避免 Jetpack Ink 笔尖在非正方形页面产生椭圆畸变
     */
    fun buildInkToScreenMatrix(): Matrix {
        val rect = computePageRect()
        val uniformScale = rect.width() / INK_REF_WIDTH
        return Matrix().apply {
            setScale(uniformScale, uniformScale)
            postTranslate(rect.left, rect.top)
        }
    }

    /**
     * 屏幕像素坐标 -> 等比 Ink 空间坐标（供橡皮擦碰撞检测使用）
     */
    fun buildScreenToInkMatrix(): Matrix {
        val inverse = Matrix()
        buildInkToScreenMatrix().invert(inverse)
        return inverse
    }

    fun clampedPan(newPanX: Float, newPanY: Float, scale: Float = zoomScale): Pair<Float, Float> {
        val (baseW, baseH) = computeBasePageSize()
        val displayW = baseW * scale
        val displayH = baseH * scale
        val maxPanX = ((displayW - viewportWidthPx) * 0.5f + viewportWidthPx * 0.2f).coerceAtLeast(0f)
        val maxPanY = ((displayH - viewportHeightPx) * 0.5f + viewportHeightPx * 0.2f).coerceAtLeast(0f)
        return newPanX.coerceIn(-maxPanX, maxPanX) to newPanY.coerceIn(-maxPanY, maxPanY)
    }

    companion object {
        const val INK_REF_WIDTH = 1000f
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 4.5f
    }
}
