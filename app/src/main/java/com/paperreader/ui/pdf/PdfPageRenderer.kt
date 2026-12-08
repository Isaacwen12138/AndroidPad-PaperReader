package com.paperreader.ui.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.paperreader.domain.model.LocalPdfMetadataHints
import com.paperreader.domain.model.NormalizedBBox
import com.paperreader.domain.model.PdfMetadataHeuristic
import dagger.hilt.android.qualifiers.ApplicationContext
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfiumCore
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
 * 线程安全 PDF 分页渲染引擎：
 * - 首选 16KB 页对齐的 PdfiumAndroidKt (io.legere:pdfiumandroid 2.0.3)，懒加载避免启动时触发原生库加载风险
 * - 若个别系统 ROM 仍无法加载第三方 .so，自动无缝降级至 Android 系统内置 PdfRenderer，确保永不因 PDF 渲染闪退
 */
@Singleton
class PdfPageRenderer @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val renderMutex = Mutex()
    private var pdfiumCore: PdfiumCore? = null
    private var pdfiumUnavailable: Boolean = false

    private var activePath: String? = null
    private var activePfd: ParcelFileDescriptor? = null
    private var activePdfiumDoc: PdfDocument? = null
    private var activePlatformRenderer: PdfRenderer? = null
    private var activePageCount: Int = 0

    private val bitmapCache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private fun getOrInitPdfiumLocked(): PdfiumCore? {
        if (pdfiumUnavailable) return null
        pdfiumCore?.let { return it }
        return try {
            PdfiumCore(context).also { pdfiumCore = it }
        } catch (_: Throwable) {
            pdfiumUnavailable = true
            null
        }
    }

    suspend fun openDocument(pdfFile: File): Int = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpenedLocked(pdfFile)
            activePageCount
        }
    }

    suspend fun getPageCount(pdfFile: File): Int = openDocument(pdfFile)

    /**
     * 参照 Zotero 机制：通过 Pdfium 读取 PDF 内嵌 Meta 与前 2 页原文文本，提取 DOI、arXiv ID 与真实标题线索
     */
    suspend fun extractLocalMetadataHints(
        pdfFile: File,
        fallbackFilename: String,
        existingDoi: String = ""
    ): LocalPdfMetadataHints = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                ensureOpenedLocked(pdfFile)
                val doc = activePdfiumDoc
                if (doc == null) {
                    return@withContext PdfMetadataHeuristic.extract(
                        embeddedTitle = null,
                        embeddedAuthor = null,
                        embeddedSubject = null,
                        page1Text = "",
                        page2Text = "",
                        fallbackFilename = fallbackFilename,
                        existingDoi = existingDoi
                    )
                }

                val meta = runCatching { doc.getDocumentMeta() }.getOrNull()
                val p1Text = extractPageTextLocked(doc, 0)
                val p2Text = if (activePageCount > 1) extractPageTextLocked(doc, 1) else ""

                PdfMetadataHeuristic.extract(
                    embeddedTitle = meta?.title,
                    embeddedAuthor = meta?.author,
                    embeddedSubject = listOfNotNull(meta?.subject, meta?.keywords).joinToString(" "),
                    page1Text = p1Text,
                    page2Text = p2Text,
                    fallbackFilename = fallbackFilename,
                    existingDoi = existingDoi
                )
            }.getOrElse {
                PdfMetadataHeuristic.extract(
                    embeddedTitle = null,
                    embeddedAuthor = null,
                    embeddedSubject = null,
                    page1Text = "",
                    page2Text = "",
                    fallbackFilename = fallbackFilename,
                    existingDoi = existingDoi
                )
            }
        }
    }

    private fun extractPageTextLocked(doc: PdfDocument, pageIdx: Int): String {
        return runCatching {
            val page = doc.openPage(pageIdx) ?: return@runCatching ""
            page.use { p ->
                p.openTextPage().use { tp ->
                    val count = tp.textPageCountChars().coerceIn(0, 4500)
                    if (count <= 0) "" else tp.textPageGetText(0, count).orEmpty()
                }
            }
        }.getOrDefault("")
    }

    suspend fun getPageSize(pdfFile: File, pageIdx: Int): PdfPageSize = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpenedLocked(pdfFile)
            val safeIdx = pageIdx.coerceIn(0, (activePageCount - 1).coerceAtLeast(0))

            activePdfiumDoc?.let { doc ->
                val page = doc.openPage(safeIdx)
                if (page != null) {
                    page.use { p ->
                        return@withContext PdfPageSize(
                            widthPt = p.getPageWidthPoint().coerceAtLeast(1).toFloat(),
                            heightPt = p.getPageHeightPoint().coerceAtLeast(1).toFloat()
                        )
                    }
                }
            }

            activePlatformRenderer?.let { renderer ->
                renderer.openPage(safeIdx).use { p ->
                    return@withContext PdfPageSize(
                        widthPt = p.width.coerceAtLeast(1).toFloat(),
                        heightPt = p.height.coerceAtLeast(1).toFloat()
                    )
                }
            }

            PdfPageSize(595f, 842f)
        }
    }

    /**
     * 渲染整页高清 Bitmap（按需量化目标宽度，避免双指连续缩放时频繁重建 Bitmap）
     */
    suspend fun renderPage(
        pdfFile: File,
        pageIdx: Int,
        targetWidthPx: Int
    ): Pair<Bitmap, PdfPageSize> = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpenedLocked(pdfFile)
            val safeIdx = pageIdx.coerceIn(0, (activePageCount - 1).coerceAtLeast(0))

            val pdfiumDoc = activePdfiumDoc
            if (pdfiumDoc != null) {
                val page = pdfiumDoc.openPage(safeIdx)
                    ?: throw IllegalStateException("无法打开 PDF 第 ${safeIdx + 1} 页")
                page.use { p ->
                    val widthPt = p.getPageWidthPoint().coerceAtLeast(1).toFloat()
                    val heightPt = p.getPageHeightPoint().coerceAtLeast(1).toFloat()
                    val pageSize = PdfPageSize(widthPt, heightPt)

                    val quantizedW = ((targetWidthPx.coerceIn(600, 2600) + 127) / 128) * 128
                    val quantizedH = (quantizedW * (heightPt / widthPt)).toInt().coerceIn(400, 3600)
                    val cacheKey = "${pdfFile.absolutePath}_${safeIdx}_${quantizedW}x${quantizedH}"

                    bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { cached ->
                        return@withContext cached to pageSize
                    }

                    val bitmap = Bitmap.createBitmap(quantizedW, quantizedH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    p.renderPageBitmap(bitmap, 0, 0, quantizedW, quantizedH, true)
                    bitmapCache.put(cacheKey, bitmap)
                    return@withContext bitmap to pageSize
                }
            }

            val platformRenderer = activePlatformRenderer
                ?: throw IllegalStateException("PDF 渲染引擎未初始化")
            platformRenderer.openPage(safeIdx).use { p ->
                val widthPt = p.width.coerceAtLeast(1).toFloat()
                val heightPt = p.height.coerceAtLeast(1).toFloat()
                val pageSize = PdfPageSize(widthPt, heightPt)

                val quantizedW = ((targetWidthPx.coerceIn(600, 2400) + 127) / 128) * 128
                val quantizedH = (quantizedW * (heightPt / widthPt)).toInt().coerceIn(400, 3400)
                val cacheKey = "${pdfFile.absolutePath}_${safeIdx}_${quantizedW}x${quantizedH}"

                bitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { cached ->
                    return@withContext cached to pageSize
                }

                val bitmap = Bitmap.createBitmap(quantizedW, quantizedH, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                p.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmapCache.put(cacheKey, bitmap)
                return@withContext bitmap to pageSize
            }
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
            val safeIdx = pageIdx.coerceIn(0, (activePageCount - 1).coerceAtLeast(0))

            val fullBitmap = renderFullUnCachedLocked(safeIdx, fullPageWidthPx)
            val renderW = fullBitmap.width
            val renderH = fullBitmap.height

            val left = (bbox.x0 * renderW).toInt().coerceIn(0, (renderW - 2).coerceAtLeast(0))
            val top = (bbox.y0 * renderH).toInt().coerceIn(0, (renderH - 2).coerceAtLeast(0))
            val cropW = ((bbox.x1 - bbox.x0) * renderW).toInt().coerceIn(16, (renderW - left).coerceAtLeast(1))
            val cropH = ((bbox.y1 - bbox.y0) * renderH).toInt().coerceIn(16, (renderH - top).coerceAtLeast(1))

            val cropped = Bitmap.createBitmap(fullBitmap, left, top, cropW, cropH)
            if (cropped != fullBitmap) {
                fullBitmap.recycle()
            }
            cropped
        }
    }

    private fun renderFullUnCachedLocked(safeIdx: Int, fullPageWidthPx: Int): Bitmap {
        activePdfiumDoc?.let { doc ->
            val page = doc.openPage(safeIdx)
                ?: throw IllegalStateException("无法打开 PDF 第 ${safeIdx + 1} 页")
            page.use { p ->
                val widthPt = p.getPageWidthPoint().coerceAtLeast(1).toFloat()
                val heightPt = p.getPageHeightPoint().coerceAtLeast(1).toFloat()
                val renderW = fullPageWidthPx.coerceIn(1024, 2400)
                val renderH = (renderW * (heightPt / widthPt)).toInt().coerceIn(600, 3400)
                val bmp = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                p.renderPageBitmap(bmp, 0, 0, renderW, renderH, true)
                return bmp
            }
        }

        val platformRenderer = activePlatformRenderer
            ?: throw IllegalStateException("PDF 渲染引擎未初始化")
        platformRenderer.openPage(safeIdx).use { p ->
            val widthPt = p.width.coerceAtLeast(1).toFloat()
            val heightPt = p.height.coerceAtLeast(1).toFloat()
            val renderW = fullPageWidthPx.coerceIn(1024, 2400)
            val renderH = (renderW * (heightPt / widthPt)).toInt().coerceIn(600, 3400)
            val bmp = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        }
    }

    suspend fun close() = renderMutex.withLock {
        withContext(Dispatchers.IO) {
            closeInternal()
        }
    }

    private fun ensureOpenedLocked(pdfFile: File) {
        if (activePath == pdfFile.absolutePath && (activePdfiumDoc != null || activePlatformRenderer != null)) {
            return
        }
        closeInternal()

        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        val core = getOrInitPdfiumLocked()
        if (core != null) {
            val openedWithPdfium = try {
                val doc = core.newDocument(pfd)
                activePdfiumDoc = doc
                activePageCount = doc.getPageCount()
                activePfd = pfd
                activePath = pdfFile.absolutePath
                true
            } catch (_: Throwable) {
                pdfiumUnavailable = true
                false
            }
            if (openedWithPdfium) return
        }

        // Fallback to Android OS native PdfRenderer (100% 16KB compatible)
        val freshPfd = runCatching {
            pfd.close()
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        }.getOrElse { pfd }

        val renderer = PdfRenderer(freshPfd)
        activePlatformRenderer = renderer
        activePageCount = renderer.pageCount
        activePfd = freshPfd
        activePath = pdfFile.absolutePath
    }

    private fun closeInternal() {
        bitmapCache.evictAll()
        runCatching { activePdfiumDoc?.close() }
        runCatching { activePlatformRenderer?.close() }
        runCatching { activePfd?.close() }
        activePdfiumDoc = null
        activePlatformRenderer = null
        activePfd = null
        activePath = null
        activePageCount = 0
    }
}
