package com.obsidianlens.feature.editor
import org.junit.Assert.*
import org.junit.Test
class CollageGeometryTest {
    @Test fun gridsStayWithinPage() {
        val frames=CollageGeometry.grid(3,4)
        assertEquals(12,frames.size)
        assertEquals(0f,frames.first().left,0f)
        assertEquals(1f,frames.last().right,0f)
        assertEquals(1f,frames.last().bottom,0f)
        assertTrue(frames.all{it.right>it.left && it.bottom>it.top})
    }
    @Test fun drawnRectSnapsBothDragDirections() {
        val f=CollageGeometry.drawnRect(CollagePoint(.82f,.81f),CollagePoint(.11f,.12f),CollageShape.RECTANGLE)!!
        assertEquals(.125f,f.left,0f)
        assertEquals(.8125f,f.right,0f)
        assertNull(CollageGeometry.drawnRect(CollagePoint(.1f,.1f),CollagePoint(.11f,.11f),CollageShape.RECTANGLE))
    }
    @Test fun polygonRejectsCrossingAndDegenerateShapes() {
        val p=listOf(CollagePoint(0f,0f),CollagePoint(1f,1f),CollagePoint(1f,0f),CollagePoint(0f,1f))
        assertNull(CollageGeometry.polygon(p))
        assertNull(CollageGeometry.polygon(p.take(2)))
        assertNotNull(CollageGeometry.polygon(listOf(p[0],p[2],p[1])))
    }
    @Test fun ellipseHitTestAndOutputDimensions() {
        val e=CollageGeometry.rect(0f,0f,1f,1f,CollageShape.ELLIPSE)
        assertTrue(e.contains(.5f,.5f))
        assertFalse(e.contains(.01f,.01f))
        assertEquals(1152 to 2048,CollageGeometry.dimensions(9f/16,2048))
        assertEquals(2048 to 1152,CollageGeometry.dimensions(16f/9,2048))
    }
    @Test fun allPresetFramesAreUsable() {
        assertTrue(CollageGeometry.presets.all{it.frames.size in 2..16 && it.frames.all{f->f.left>=0 && f.top>=0 && f.right<=1 && f.bottom<=1}})
    }
}
