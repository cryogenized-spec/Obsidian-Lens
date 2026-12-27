package com.obsidianlens.feature.editor

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class DocumentPoint(val x:Float,val y:Float)
internal object DocumentGeometry {
    val full=listOf(DocumentPoint(0f,0f),DocumentPoint(1f,0f),DocumentPoint(1f,1f),DocumentPoint(0f,1f))
    fun valid(points:List<DocumentPoint>):Boolean {
        if(points.size!=4 || points.any{!it.x.isFinite() || !it.y.isFinite() || it.x !in 0f..1f || it.y !in 0f..1f})return false
        val crosses=points.indices.map{i->
            val a=points[i];val b=points[(i+1)%4];val c=points[(i+2)%4]
            (b.x-a.x)*(c.y-b.y)-(b.y-a.y)*(c.x-b.x)
        }
        // Source corners must stay in clockwise order, with no crossing or degeneracy.
        if(crosses.any{it<=0.001f})return false
        val area=abs(points.indices.sumOf{i->val a=points[i];val b=points[(i+1)%4];(a.x*b.y-b.x*a.y).toDouble()})/2
        return area>=0.003
    }
    fun dimensions(points:List<DocumentPoint>,sourceWidth:Int,sourceHeight:Int,maxSide:Int):Pair<Int,Int> {
        require(valid(points)&&sourceWidth>0&&sourceHeight>0&&maxSide>0)
        fun distance(a:DocumentPoint,b:DocumentPoint)=hypot((a.x-b.x)*sourceWidth,(a.y-b.y)*sourceHeight)
        val w=maxOf(distance(points[0],points[1]),distance(points[3],points[2]))
        val h=maxOf(distance(points[0],points[3]),distance(points[1],points[2]))
        val scale=minOf(1f,maxSide/maxOf(w,h))
        return (w*scale).roundToInt().coerceAtLeast(1) to (h*scale).roundToInt().coerceAtLeast(1)
    }
}
