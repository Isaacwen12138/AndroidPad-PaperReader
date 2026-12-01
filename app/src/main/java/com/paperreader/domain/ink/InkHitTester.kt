package com.paperreader.domain.ink

import androidx.ink.geometry.AffineTransform
import androidx.ink.geometry.ImmutableBox
import androidx.ink.geometry.ImmutableSegment
import androidx.ink.geometry.ImmutableVec
import androidx.ink.geometry.Intersection.intersects
import com.paperreader.domain.model.RenderableInkStroke

/**
 * 基于 androidx.ink.geometry.Intersection 的整笔橡皮擦碰撞检测器
 * （在等比 Ink 空间执行精确网格碰撞检测）
 */
object InkHitTester {

    fun findHitStrokeIds(
        strokes: List<RenderableInkStroke>,
        startInkX: Float,
        startInkY: Float,
        endInkX: Float,
        endInkY: Float,
        eraserRadiusInk: Float
    ): List<String> {
        if (strokes.isEmpty()) return emptyList()

        val segment = ImmutableSegment(
            ImmutableVec(startInkX, startInkY),
            ImmutableVec(endInkX, endInkY)
        )
        val radius = eraserRadiusInk.coerceAtLeast(4f)
        val endBox = ImmutableBox.fromTwoPoints(
            ImmutableVec(endInkX - radius, endInkY - radius),
            ImmutableVec(endInkX + radius, endInkY + radius)
        )

        val hitIds = mutableListOf<String>()
        for (item in strokes) {
            val mesh = item.stroke.shape
            val hitSegment = segment.intersects(mesh, AffineTransform.IDENTITY)
            val hitBox = if (!hitSegment) endBox.intersects(mesh, AffineTransform.IDENTITY) else false
            if (hitSegment || hitBox) {
                hitIds.add(item.entity.strokeId)
            }
        }
        return hitIds
    }
}
