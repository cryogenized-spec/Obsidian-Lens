package com.obsidianlens.feature.editor

import kotlin.math.abs
import kotlin.math.min

internal data class StickerPoint(val x: Float, val y: Float)
internal data class StickerBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}

internal object StickerGeometry {
    const val OUTPUT_SIZE = 512
    const val PADDING = 16

    fun selectionBounds(points: List<StickerPoint>?): StickerBounds? {
        if (points == null) return StickerBounds(0f, 0f, 1f, 1f)
        if (points.size < 3 || points.any { !it.x.isFinite() || !it.y.isFinite() ||
                    it.x !in 0f..1f || it.y !in 0f..1f }) return null
        val bounds = StickerBounds(points.minOf { it.x }, points.minOf { it.y },
            points.maxOf { it.x }, points.maxOf { it.y })
        if (bounds.width < 0.01f || bounds.height < 0.01f) return null
        val area = abs(points.indices.sumOf { i ->
            val a = points[i]; val b = points[(i + 1) % points.size]
            (a.x * b.y - b.x * a.y).toDouble()
        }) / 2
        return bounds.takeIf { area >= 0.0001 }
    }

    fun fit(sourceWidth: Int, sourceHeight: Int, bounds: StickerBounds): StickerBounds {
        require(sourceWidth > 0 && sourceHeight > 0 && bounds.width > 0 && bounds.height > 0)
        val w = bounds.width * sourceWidth
        val h = bounds.height * sourceHeight
        val scale = min((OUTPUT_SIZE - PADDING * 2) / w, (OUTPUT_SIZE - PADDING * 2) / h)
        val left = (OUTPUT_SIZE - w * scale) / 2
        val top = (OUTPUT_SIZE - h * scale) / 2
        return StickerBounds(left, top, left + w * scale, top + h * scale)
    }
}
