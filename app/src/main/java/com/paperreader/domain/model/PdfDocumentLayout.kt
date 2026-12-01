package com.paperreader.domain.model

import android.graphics.Matrix
import android.graphics.RectF
import com.paperreader.ui.pdf.PdfPageSize

/**
 * 多页连续纵向滚动 PDF 文档布局与坐标变换契约：
 * - 所有页面按纵向流式排列（含页间距），支持 100% 及放大后的任意自由上下拖动与缩放
 * - 为每一页暴露精确的 pageRect、pageTransformMatrix ([0,1]x[0,1] -> Screen)
 *   与等比 inkToScreenMatrix ([0,1000]x[0,1000*aspect] -> Screen)
 */
data class PdfDocumentLayout(
    val pageCount: Int = 0,
    val pageSizes: Map<Int, PdfPageSize> = emptyMap(),
    val viewportWidthPx: Float = 0f,
    val viewportHeightPx: Float = 0f,
    val zoomScale: Float = 1f,
    val scrollX: Float = 0f,
    val scrollY: Float = 0f,
    val horizontalMarginPx: Float = 24f,
    val pageGapPx: Float = 24f,
    val verticalPaddingPx: Float = 24f
) {
    private val defaultSize = PdfPageSize(595f, 842f)

    fun pageSize(pageIdx: Int): PdfPageSize = pageSizes[pageIdx] ?: defaultSize

    fun pageAspectRatio(pageIdx: Int): Float {
        val sz = pageSize(pageIdx)
        return if (sz.widthPt > 0f) sz.heightPt / sz.widthPt else 1.4142f
    }

    /**
     * zoomScale = 1f 时的基准页面显示宽度（适配视口宽度，实现自然纵向流式阅读）
     */
    fun basePageWidth(): Float {
        return (viewportWidthPx - horizontalMarginPx * 2f).coerceAtLeast(1f)
    }

    fun basePageHeight(pageIdx: Int): Float {
        return basePageWidth() * pageAspectRatio(pageIdx)
    }

    /**
     * 计算第 pageIdx 页在未缩放文档内容坐标系中的顶部 Y 偏移
     */
    fun basePageTop(pageIdx: Int): Float {
        var y = verticalPaddingPx
        for (i in 0 until pageIdx.coerceIn(0, pageCount)) {
            y += basePageHeight(i) + pageGapPx
        }
        return y
    }

    /**
     * 缩放后的文档总高度（像素）
     */
    fun totalContentHeightScaled(scale: Float = zoomScale): Float {
        if (pageCount <= 0) return viewportHeightPx
        var totalBase = verticalPaddingPx * 2f
        for (i in 0 until pageCount) {
            totalBase += basePageHeight(i)
            if (i < pageCount - 1) totalBase += pageGapPx
        }
        return totalBase * scale
    }

    fun maxScrollY(scale: Float = zoomScale): Float {
        return (totalContentHeightScaled(scale) - viewportHeightPx).coerceAtLeast(0f)
    }

    fun maxScrollX(scale: Float = zoomScale): Float {
        val displayW = basePageWidth() * scale + horizontalMarginPx * 2f
        return ((displayW - viewportWidthPx) * 0.5f).coerceAtLeast(0f)
    }

    fun clampedScroll(newScrollX: Float, newScrollY: Float, scale: Float = zoomScale): Pair<Float, Float> {
        val maxX = maxScrollX(scale)
        val maxY = maxScrollY(scale)
        return newScrollX.coerceIn(-maxX, maxX) to newScrollY.coerceIn(0f, maxY)
    }

    /**
     * 第 pageIdx 页在当前屏幕视口中的精确矩形区域
     */
    fun pageRect(pageIdx: Int): RectF {
        if (pageIdx !in 0 until pageCount || viewportWidthPx <= 0f) return RectF()
        val displayW = basePageWidth() * zoomScale
        val displayH = basePageHeight(pageIdx) * zoomScale
        val left = (viewportWidthPx - displayW) * 0.5f - scrollX
        val top = basePageTop(pageIdx) * zoomScale - scrollY
        return RectF(left, top, left + displayW, top + displayH)
    }

    /**
     * PDF 归一化坐标 [0,1]x[0,1] -> 屏幕像素坐标
     */
    fun buildPageTransformMatrix(pageIdx: Int): Matrix {
        val r = pageRect(pageIdx)
        return Matrix().apply {
            setScale(r.width(), r.height())
            postTranslate(r.left, r.top)
        }
    }

    /**
     * 屏幕像素坐标 -> PDF 归一化坐标 [0,1]x[0,1]
     */
    fun buildScreenToNormalizedMatrix(pageIdx: Int): Matrix {
        val inv = Matrix()
        buildPageTransformMatrix(pageIdx).invert(inv)
        return inv
    }

    /**
     * 等比 Ink 空间 [0,1000]x[0,1000*aspect] -> 屏幕像素坐标（纯等比缩放 + 平移）
     */
    fun buildInkToScreenMatrix(pageIdx: Int): Matrix {
        val r = pageRect(pageIdx)
        val uniformScale = r.width() / PageTransformState.INK_REF_WIDTH
        return Matrix().apply {
            setScale(uniformScale, uniformScale)
            postTranslate(r.left, r.top)
        }
    }

    /**
     * 屏幕像素坐标 -> 等比 Ink 空间坐标
     */
    fun buildScreenToInkMatrix(pageIdx: Int): Matrix {
        val inv = Matrix()
        buildInkToScreenMatrix(pageIdx).invert(inv)
        return inv
    }

    /**
     * 查找当前可见的页码范围（含上下缓冲页用于预渲染）
     */
    fun visiblePageRange(bufferPages: Int = 0): IntRange {
        if (pageCount <= 0 || viewportHeightPx <= 0f) return IntRange.EMPTY
        var first = -1
        var last = -1
        for (i in 0 until pageCount) {
            val r = pageRect(i)
            if (r.bottom >= 0f && r.top <= viewportHeightPx) {
                if (first == -1) first = i
                last = i
            } else if (first != -1 && r.top > viewportHeightPx) {
                break
            }
        }
        if (first == -1) return 0..0
        val start = (first - bufferPages).coerceAtLeast(0)
        val end = (last + bufferPages).coerceAtMost(pageCount - 1)
        return start..end
    }

    /**
     * 查找屏幕坐标 (sx, sy) 命中的页码；若点在页间隙中则返回 null
     */
    fun findPageAtScreenPoint(sx: Float, sy: Float, padVertical: Float = 0f): Int? {
        val visible = visiblePageRange(bufferPages = 1)
        for (p in visible) {
            val r = pageRect(p)
            if (sx >= r.left && sx <= r.right && sy >= (r.top - padVertical) && sy <= (r.bottom + padVertical)) {
                return p
            }
        }
        return null
    }

    /**
     * 返回当前占据视口垂直中心线的主阅读页码
     */
    fun centerPageIndex(): Int {
        if (pageCount <= 0) return 0
        val midY = viewportHeightPx * 0.42f
        val visible = visiblePageRange(bufferPages = 0)
        for (p in visible) {
            val r = pageRect(p)
            if (midY >= r.top && midY <= r.bottom) return p
        }
        return visible.firstOrNull() ?: 0
    }

    /**
     * 计算滚动至指定页（及页内归一化纵坐标 normalizedY）的目标 scrollY
     */
    fun targetScrollYForPage(pageIdx: Int, normalizedY: Float = 0f): Float {
        if (pageCount <= 0) return 0f
        val safePage = pageIdx.coerceIn(0, pageCount - 1)
        val pageTopScaled = basePageTop(safePage) * zoomScale
        val offsetInPage = basePageHeight(safePage) * zoomScale * normalizedY.coerceIn(0f, 1f)
        val desired = if (normalizedY > 0.05f) {
            pageTopScaled + offsetInPage - viewportHeightPx * 0.32f
        } else {
            pageTopScaled - verticalPaddingPx * 0.5f
        }
        return desired.coerceIn(0f, maxScrollY())
    }
}
