package com.obsidianlens.feature.editor
import org.junit.Assert.*
import org.junit.Test
class DocumentGeometryTest {
    @Test fun fullPagePreservesAspectUnderBound() {
        assertEquals(750 to 1500,DocumentGeometry.dimensions(DocumentGeometry.full,2000,4000,1500))
        assertEquals(400 to 200,DocumentGeometry.dimensions(DocumentGeometry.full,400,200,1500))
    }
    @Test fun crossedOrCollapsedCornersRejected() {
        val p=DocumentGeometry.full
        assertFalse(DocumentGeometry.valid(listOf(p[0],p[2],p[1],p[3])))
        assertFalse(DocumentGeometry.valid(listOf(p[0],p[0],p[2],p[3])))
        assertFalse(DocumentGeometry.valid(listOf(p[0],p[1],DocumentPoint(.4f,.3f),p[3])))
    }
    @Test fun skewedPageIsValid() {
        val p=listOf(DocumentPoint(.1f,.05f),DocumentPoint(.88f,.15f),DocumentPoint(.75f,.9f),DocumentPoint(.2f,.85f))
        assertTrue(DocumentGeometry.valid(p))
        val (w,h)=DocumentGeometry.dimensions(p,1200,1800,1500)
        assertTrue(w in 1..1500 && h in 1..1500)
    }
}
