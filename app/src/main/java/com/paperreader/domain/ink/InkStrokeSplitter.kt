package com.paperreader.domain.ink

import com.paperreader.domain.model.NormalizedStrokePoint
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 局部精细橡皮擦（Stroke Splitting 算法）：
 * 擦哪里哪里的笔迹消失——剔除与橡皮擦线段距离 <= eraserRadius 的采样点（自动插值长线段防跳点），
 * 将剩余连续点段分裂为 0~N 条保留原始压感/倾斜的新子笔迹。
 */
object InkStrokeSplitter {

    /**
     * @param points 笔迹点集（位于统一等比坐标空间，如 PDF 的 [0,1000]x[0,1000*aspect] 或白板世界坐标）
     * @param segStartX 橡皮起点 X
     * @param segStartY 橡皮起点 Y
     * @param segEndX 橡皮终点 X
     * @param segEndY 橡皮终点 Y
     * @param eraserRadius 橡皮半径（同坐标空间）
     * @return null 表示未命中（无需修改）；非空列表表示分裂后保留的子笔迹点集（空列表代表整条被擦净）
     */
    fun splitStrokeByEraserSegment(
        points: List<NormalizedStrokePoint>,
        segStartX: Float,
        segStartY: Float,
        segEndX: Float,
        segEndY: Float,
        eraserRadius: Float
    ): List<List<NormalizedStrokePoint>>? {
        if (points.isEmpty()) return null
        val r = eraserRadius.coerceAtLeast(2f)
        val rSq = r * r

        // Fast AABB rejection
        val minEx = minOf(segStartX, segEndX) - r
        val maxEx = maxOf(segStartX, segEndX) + r
        val minEy = minOf(segStartY, segEndY) - r
        val maxEy = maxOf(segStartY, segEndY) + r

        var minPx = Float.MAX_VALUE
        var maxPx = -Float.MAX_VALUE
        var minPy = Float.MAX_VALUE
        var maxPy = -Float.MAX_VALUE
        for (p in points) {
            if (p.x < minPx) minPx = p.x
            if (p.x > maxPx) maxPx = p.x
            if (p.y < minPy) minPy = p.y
            if (p.y > maxPy) maxPy = p.y
        }
        if (maxPx < minEx || minPx > maxEx || maxPy < minEy || minPy > maxEy) {
            return null
        }

        // Densify long segments so fast straight lines split cleanly right where eraser crosses
        val dense = densifyIfNeeded(points, maxStep = (r * 0.45f).coerceAtLeast(1.5f))

        var anyErased = false
        val survivingRuns = mutableListOf<MutableList<NormalizedStrokePoint>>()
        var currentRun = mutableListOf<NormalizedStrokePoint>()

        for (pt in dense) {
            val dSq = pointToSegmentDistSq(pt.x, pt.y, segStartX, segStartY, segEndX, segEndY)
            if (dSq <= rSq) {
                anyErased = true
                if (currentRun.size >= 2) {
                    survivingRuns.add(currentRun)
                }
                currentRun = mutableListOf()
            } else {
                currentRun.add(pt)
            }
        }
        if (currentRun.size >= 2) {
            survivingRuns.add(currentRun)
        }

        if (!anyErased) return null

        // Re-anchor each surviving fragment's elapsedTimeMillis monotonically from 0
        return survivingRuns.map { run ->
            val baseTime = run.first().elapsedTimeMillis
            var lastT = 0L
            run.map { pt ->
                val t = maxOf(lastT, (pt.elapsedTimeMillis - baseTime).coerceAtLeast(0L))
                lastT = t
                pt.copy(elapsedTimeMillis = t)
            }
        }
    }

    private fun densifyIfNeeded(
        points: List<NormalizedStrokePoint>,
        maxStep: Float
    ): List<NormalizedStrokePoint> {
        if (points.size < 2) return points
        val out = ArrayList<NormalizedStrokePoint>(points.size)
        out.add(points[0])
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val dist = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat()
            if (dist > maxStep) {
                val steps = ceil(dist / maxStep).toInt().coerceIn(2, 24)
                for (s in 1 until steps) {
                    val f = s.toFloat() / steps.toFloat()
                    out.add(
                        NormalizedStrokePoint(
                            x = a.x + (b.x - a.x) * f,
                            y = a.y + (b.y - a.y) * f,
                            pressure = a.pressure + (b.pressure - a.pressure) * f,
                            tiltRadians = a.tiltRadians + (b.tiltRadians - a.tiltRadians) * f,
                            orientationRadians = a.orientationRadians,
                            elapsedTimeMillis = a.elapsedTimeMillis + ((b.elapsedTimeMillis - a.elapsedTimeMillis) * f).toLong()
                        )
                    )
                }
            }
            out.add(b)
        }
        return out
    }

    private fun pointToSegmentDistSq(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float
    ): Float {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f) {
            val ex = px - ax
            val ey = py - ay
            return ex * ex + ey * ey
        }
        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = ax + t * dx
        val projY = ay + t * dy
        val ex = px - projX
        val ey = py - projY
        return ex * ex + ey * ey
    }
}
