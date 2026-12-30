package com.obsidianlens.feature.editor

import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class CollageShape(val title: String) { RECTANGLE("Rectangle"), ELLIPSE("Circle"), POLYGON("Polygon") }
internal data class CollagePoint(val x: Float, val y: Float)
internal data class CollageFrame(val points: List<CollagePoint>, val shape: CollageShape = CollageShape.RECTANGLE) {
    val left get() = points.minOf { it.x }
    val top get() = points.minOf { it.y }
    val right get() = points.maxOf { it.x }
    val bottom get() = points.maxOf { it.y }
    fun contains(x: Float, y: Float): Boolean {
        if (x !in left..right || y !in top..bottom) return false
        if (shape == CollageShape.ELLIPSE) {
            val dx = (x - (left + right) / 2) / ((right - left) / 2)
            val dy = (y - (top + bottom) / 2) / ((bottom - top) / 2)
            return dx * dx + dy * dy <= 1f
        }
        var inside = false
        for (i in points.indices) {
            val a = points[i]; val b = points[(i + 1) % points.size]
            if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside
        }
        return inside
    }
}
internal data class CollagePreset(val name: String, val frames: List<CollageFrame>)

internal object CollageGeometry {
    const val GRID = 16
    const val MAX_FRAMES = 16
    fun snap(value: Float) = (value.coerceIn(0f, 1f) * GRID).roundToInt() / GRID.toFloat()
    fun rect(l: Float, t: Float, r: Float, b: Float, shape: CollageShape = CollageShape.RECTANGLE): CollageFrame =
        CollageFrame(listOf(CollagePoint(l,t),CollagePoint(r,t),CollagePoint(r,b),CollagePoint(l,b)),shape)
    fun drawnRect(a: CollagePoint, b: CollagePoint, shape: CollageShape): CollageFrame? {
        val l = minOf(snap(a.x),snap(b.x)); val r = maxOf(snap(a.x),snap(b.x))
        val t = minOf(snap(a.y),snap(b.y)); val d = maxOf(snap(a.y),snap(b.y))
        return if (r-l >= 1f/GRID && d-t >= 1f/GRID) rect(l,t,r,d,shape) else null
    }
    fun polygon(points: List<CollagePoint>): CollageFrame? {
        val p = points.map { CollagePoint(snap(it.x),snap(it.y)) }.distinct()
        if (p.size < 3 || p.size > 32) return null
        val area = abs(p.indices.sumOf { i ->
            val a = p[i]; val b = p[(i+1)%p.size]
            (a.x*b.y-b.x*a.y).toDouble()
        }) / 2
        if (area < 0.5 / (GRID * GRID)) return null
        fun cross(a: CollagePoint,b: CollagePoint,c: CollagePoint) =
            (b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x)
        fun on(a: CollagePoint,b: CollagePoint,c: CollagePoint) = cross(a,b,c)==0f &&
            c.x in minOf(a.x,b.x)..maxOf(a.x,b.x) && c.y in minOf(a.y,b.y)..maxOf(a.y,b.y)
        fun intersect(a: CollagePoint,b: CollagePoint,c: CollagePoint,d: CollagePoint): Boolean {
            val ab1=cross(a,b,c);val ab2=cross(a,b,d);val cd1=cross(c,d,a);val cd2=cross(c,d,b)
            return (ab1*ab2<0 && cd1*cd2<0) || on(a,b,c) || on(a,b,d) || on(c,d,a) || on(c,d,b)
        }
        for (i in p.indices) for (j in i+1 until p.size) {
            if (j==i+1 || (i==0 && j==p.lastIndex)) continue
            if (intersect(p[i],p[(i+1)%p.size],p[j],p[(j+1)%p.size])) return null
        }
        return CollageFrame(p,CollageShape.POLYGON)
    }
    fun grid(cols:Int,rows:Int,shape: CollageShape = CollageShape.RECTANGLE): List<CollageFrame> {
        require(cols>0 && rows>0 && cols*rows <= MAX_FRAMES)
        return (0 until rows).flatMap { y -> (0 until cols).map { x ->
            rect(x.toFloat()/cols,y.toFloat()/rows,(x+1f)/cols,(y+1f)/rows,shape)
        } }
    }
    val presets = listOf(
        CollagePreset("2 across",grid(2,1)),
        CollagePreset("2 stacked",grid(1,2)),
        CollagePreset("3 across",grid(3,1)),
        CollagePreset("3 stacked",grid(1,3)),
        CollagePreset("Hero + 2",listOf(rect(0f,0f,0.6f,1f),rect(0.6f,0f,1f,0.5f),rect(0.6f,0.5f,1f,1f))),
        CollagePreset("2 + 3",listOf(rect(0f,0f,0.5f,0.6f),rect(0.5f,0f,1f,0.6f)) +
            (0..2).map{rect(it/3f,0.6f,(it+1)/3f,1f)}),
        CollagePreset("2 big + 3 side",listOf(rect(0f,0f,0.62f,0.5f),rect(0f,0.5f,0.62f,1f)) +
            (0..2).map{rect(0.62f,it/3f,1f,(it+1)/3f)}),
        CollagePreset("Center bento",listOf(rect(0.23f,0f,0.77f,0.5f),rect(0.23f,0.5f,0.77f,1f)) +
            (0..2).flatMap{listOf(rect(0f,it/3f,0.23f,(it+1)/3f),rect(0.77f,it/3f,1f,(it+1)/3f))}),
        CollagePreset("4 grid",grid(2,2)),
        CollagePreset("6 grid",grid(3,2)),
        CollagePreset("9 grid",grid(3,3)),
        CollagePreset("3 × 4",grid(3,4)),
        CollagePreset("4 × 3",grid(4,3)),
        CollagePreset("4 × 4",grid(4,4)),
        CollagePreset("Diagonal",listOf(
            CollageFrame(listOf(CollagePoint(0f,0f),CollagePoint(0.7f,0f),CollagePoint(0.3f,1f),CollagePoint(0f,1f)),CollageShape.POLYGON),
            CollageFrame(listOf(CollagePoint(0.7f,0f),CollagePoint(1f,0f),CollagePoint(1f,1f),CollagePoint(0.3f,1f)),CollageShape.POLYGON))),
        CollagePreset("Circles",grid(2,2,CollageShape.ELLIPSE)),
    )
    fun dimensions(ratio: Float,longEdge:Int): Pair<Int,Int> {
        require(ratio.isFinite() && ratio>0 && longEdge>0)
        return if(ratio>=1f) longEdge to (longEdge/ratio).roundToInt().coerceAtLeast(1)
        else (longEdge*ratio).roundToInt().coerceAtLeast(1) to longEdge
    }
}
