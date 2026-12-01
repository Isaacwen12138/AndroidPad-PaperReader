package com.paperreader.ui.pdf

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.paperreader.domain.model.NormalizedBBox
import com.shockwave.pdfium.PdfDocument
import com.shockwave.pdfium.PdfiumCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class PdfPageSize(
    val widthPt: Float,
    val heightPt: Float
)

/**
 * 基于 PdfiumAndroid (com.shockwave.pdfium.PdfiumCore) 的线程安全分页渲染引擎：
 * - 显式暴露每页物理点尺寸 (widthPt, heightPt) 与任意分辨率 Bitmap 渲染
 * - 内置页面 Bitmap LRU 缓存与高清局部裁切能力（供 AI 套索与 render_region_image 工具使用）
 */
@Singleton
class PdfPageRenderer @Inject constructor(
    private val pdfiumCore: PdfiumCore
) {
    private val renderMutex = Mutex()
    private var activePath: String? = null
    private var activePfd: ParcelFileDescriptor? = null
    private var activeDoc: PdfDocument? = null
    private var activePageCount: Int = 0
    private val openedPages = mutableSetOf<Int>()

    private val bitmapCache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    suspend fun openDocument(pdfFile: File): Int = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            if (activePath == pdfFile.absolutePath && activeDoc != null) {
                return@withContext activePageCount
            }
            closeInternal()
            val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val doc = pdfiumCore.newDocument(pfd)
            val count = pdfiumCore.getPageCount(doc)
            activePath = pdfFile.absolutePath
            activePfd = pfd
            activeDoc = doc
            activePageCount = count
            openedPages.clear()
            count
        }
    }

    suspend fun getPageCount(pdfFile: File): Int = openDocument(pdfFile)

    suspend fun getPageSize(pdfFile: File, pageIdx: Int): PdfPageSize = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpenedLocked(pdfFile)
            val doc = activeDoc ?: return@withContext PdfPageSize(595f, 842f)
            val safeIdx = pageIdx.coerceIn(0, (activePageCount - 1).coerceAtLeast(0))
            ensurePageOpenedLocked(doc, safeIdx)
            val w = pdfiumCore.getPageWidthPoint(doc, safeIdx).coerceAtLeast(1).toFloat()
            val h = pdfiumCore.getPageHeightPoint(doc, safeIdx).coerceAtLeast(1).toFloat()
            PdfPageSize(widthPt = w, heightPt = h)
        }
    }

    /**
     * 渲染整页高清 Bitmap（targetWidthPx 自动根据缩放倍率提高清晰度并做内存上限保护）
     */
    suspend fun renderPage(
        pdfFile: File,
        pageIdx: Int,
        targetWidthPx: Int
    ): Pair<Bitmap, PdfPageSize> = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpenedLocked(pdfFile)
            val doc = activeDoc ?: throw IllegalStateException("PDF 文档未打开")
            val safeIdx = pageIdx.coerceIn(0, (activePageCount - 1).coerceAtLeast(0))
            ensurePageOpenedLocked(doc, safeIdx)

            val widthPt = pdfiumCore.getPageWidthPoint(doc, safeIdx).coerceAtLeast(1).toFloat()
            val heightPt = pdfiumCore.getPageHeightPoint(doc, safeIdx).coerceAtLeast(1).toFloat()
            val pageSize = PdfPageSize(widthPt, heightPt)

            // Quantize target width to avoid excessive re-renders during continuous pinch zoom
            val quantizedW = ((targetWidthPx.coerceIn(600, 2600) + 127) / 128) * 128
            val quantizedH = (quantizedW * (heightPt / widthPt)).toInt().coerceIn(400, 3600)
            val cacheKey = "${pdfFile.absolutePath}_${safeIdx}_${quantizedW}x${quantizedH}"

            bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { cached ->
                return@withContext cached to pageSize
            }

            val bitmap = Bitmap.createBitmap(quantizedW, quantizedH, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            pdfiumCore.renderPageBitmap(
                doc,
                bitmap,
                safeIdx,
                0,
                0,
                quantizedW,
                quantizedH,
                true
            )
            bitmapCache.put(cacheKey, bitmap)
            bitmap to pageSize
        }
    }

    /**
     * 高清裁切 PDF 指定归一化区域（用于 AI 套索与 Agent 的 render_region_image 工具）
     */
    suspend fun renderRegionBitmap(
        pdfFile: File,
        pageIdx: Int,
        bbox: NormalizedBBox,
        fullPageWidthPx: Int = 2048
    ): Bitmap = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpenedLocked(pdfFile)
            val doc = activeDoc ?: throw IllegalStateException("PDF 文档未打开")
            val safeIdx = pageIdx.coerceIn(0, (activePageCount - 1).coerceAtLeast(0))
            ensurePageOpenedLocked(doc, safeIdx)

            val widthPt = pdfiumCore.getPageWidthPoint(doc, safeIdx).coerceAtLeast(1).toFloat()
            val heightPt = pdfiumCore.getPageHeightPoint(doc, safeIdx).coerceAtLeast(1).toFloat()
            val renderW = fullPageWidthPx.coerceIn(1024, 2400)
            val renderH = (renderW * (heightPt / widthPt)).toInt().coerceIn(600, 3400)

            val fullBitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
            fullBitmap.eraseColor(android.graphics.Color.WHITE)
            pdfiumCore.renderPageBitmap(doc, fullBitmap, safeIdx, 0, 0, renderW, renderH, true)

            val left = (bbox.x0 * renderW).toInt().coerceIn(0, renderW - 2)
            val top = (bbox.y0 * renderH).toInt().coerceIn(0, renderH - 2)
            val cropW = ((bbox.x1 - bbox.x0) * renderW).toInt().coerceIn(16, renderW - left)
            val cropH = ((bbox.y1 - bbox.y0) * renderH).toInt().coerceIn(16, renderH - top)

            val cropped = Bitmap.createBitmap(fullBitmap, left, top, cropW, cropH)
            if (cropped != fullBitmap) {
                fullBitmap.recycle()
            }
            cropped
        }
    }

    suspend fun close() = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            closeInternal()
        }
    }

    private fun ensureOpenedLocked(pdfFile: File) {
        if (activePath == pdfFile.absolutePath && activeDoc != null) return
        closeInternal()
        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val doc = pdfiumCore.newDocument(pfd)
        activePath = pdfFile.absolutePath
        activePfd = pfd
        activeDoc = doc
        activePageCount = pdfiumCore.getPageCount(doc)
        openedPages.clear()
    }

    private fun ensurePageOpenedLocked(doc: PdfDocument, pageIdx: Int) {
        if (openedPages.add(pageIdx)) {
            pdfiumCore.openPage(doc, pageIdx)
        }
    }

    private fun closeInternal() {
        bitmapCache.evictAll()
        openedPages.clear()
        runCatching { activeDoc?.let { pdfiumCore.closeDocument(it) } }
        runCatching { activePfd?.close() }
        activeDoc = null
        activePfd = null
        activePath = null
        activePageCount = 0
    }
}
