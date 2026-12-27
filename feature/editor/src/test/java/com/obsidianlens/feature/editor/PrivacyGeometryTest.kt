package com.obsidianlens.feature.editor
import org.junit.Assert.*
import org.junit.Test
class PrivacyGeometryTest {
    private fun mark(mode:PrivacyMode,rect:Boolean=false,points:List<StickerPoint> = listOf(StickerPoint(.1f,.2f),StickerPoint(.4f,.6f))) =
        PrivacyMark(mode,points,.1f,rect)
    @Test fun opaqueMarksAlwaysRenderAfterCosmeticMarks() {
        val a=mark(PrivacyMode.SOLID);val b=mark(PrivacyMode.PIXEL);val c=mark(PrivacyMode.WHITE);val d=mark(PrivacyMode.SOFT)
        assertEquals(listOf(b,d,a,c),PrivacyGeometry.renderOrder(listOf(a,b,c,d)))
        assertTrue(a.mode.opaque&&c.mode.opaque)
        assertFalse(b.mode.opaque||d.mode.opaque)
    }
    @Test fun invalidRectanglesAreRejected() {
        assertFalse(PrivacyGeometry.valid(mark(PrivacyMode.SOLID,true,listOf(StickerPoint(.1f,.1f),StickerPoint(.1f,.5f)))))
        assertFalse(PrivacyGeometry.valid(mark(PrivacyMode.SOLID,true,listOf(StickerPoint(.1f,.2f)))))
        assertTrue(PrivacyGeometry.valid(mark(PrivacyMode.SOLID,true)))
    }
    @Test fun validPointBrushAndRejectOutOfBounds() {
        assertTrue(PrivacyGeometry.valid(mark(PrivacyMode.WHITE,false,listOf(StickerPoint(.4f,.5f)))))
        assertFalse(PrivacyGeometry.valid(mark(PrivacyMode.SOLID,false,listOf(StickerPoint(-.1f,.5f)))))
    }
}
