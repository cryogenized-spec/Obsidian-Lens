package com.obsidianlens.feature.editor

import kotlin.math.abs
internal enum class PrivacyMode(val title:String,val opaque:Boolean) {
    SOLID("Blackout",true), WHITE("Whiteout",true), PIXEL("Pixelate",false), SOFT("Soft blur",false)
}
internal data class PrivacyMark(val mode:PrivacyMode,val points:List<StickerPoint>,val size:Float,val rectangle:Boolean)
internal object PrivacyGeometry {
    fun valid(mark:PrivacyMark):Boolean {
        if(mark.points.isEmpty() || !mark.size.isFinite() || mark.size !in .025f..0.35f ||
            mark.points.any{!it.x.isFinite()||!it.y.isFinite()||it.x !in 0f..1f||it.y !in 0f..1f})return false
        if(!mark.rectangle)return true
        val a=mark.points.first();val b=mark.points.last()
        return mark.points.size>=2 && abs(a.x-b.x)>=.002f && abs(a.y-b.y)>=.002f
    }
    // Cosmetic marks can never overwrite an opaque redaction.
    fun renderOrder(marks:List<PrivacyMark>)=marks.sortedBy{it.mode.opaque}
}
