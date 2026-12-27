package com.obsidianlens.feature.editor

import org.junit.Assert.*
import org.junit.Test

class StickerGeometryTest {
    @Test fun landscapeFitsWithoutStretching() {
        val b = StickerGeometry.fit(1600, 800, StickerGeometry.selectionBounds(null)!!)
        assertEquals(16f, b.left, 0.01f)
        assertEquals(136f, b.top, 0.01f)
        assertEquals(480f, b.width, 0.01f)
        assertEquals(240f, b.height, 0.01f)
    }
    @Test fun portraitSelectionCentersAndPreservesAspect() {
        val b = StickerGeometry.fit(1000, 2000, StickerBounds(0.2f, 0.25f, 0.6f, 0.75f))
        assertEquals(16f, b.top, 0.01f)
        assertEquals(480f, b.height, 0.01f)
        assertEquals(192f, b.width, 0.01f)
    }
    @Test fun malformedAndDegenerateOutlinesRejected() {
        assertNull(StickerGeometry.selectionBounds(emptyList()))
        assertNull(StickerGeometry.selectionBounds(listOf(StickerPoint(0f, 0f), StickerPoint(0.5f, 0.5f), StickerPoint(1f, 1f))))
        assertNull(StickerGeometry.selectionBounds(listOf(StickerPoint(-1f, 0f), StickerPoint(1f, 0f), StickerPoint(0f, 1f))))
        assertNull(StickerGeometry.selectionBounds(listOf(StickerPoint(Float.NaN, 0f), StickerPoint(1f, 0f), StickerPoint(0f, 1f))))
    }
    @Test fun validOutlineBoundsAreNormalized() {
        val b = StickerGeometry.selectionBounds(listOf(StickerPoint(0.2f, 0.3f), StickerPoint(0.9f, 0.3f), StickerPoint(0.4f, 0.8f)))!!
        assertEquals(0.2f, b.left, 0.0001f)
        assertEquals(0.9f, b.right, 0.0001f)
        assertEquals(0.8f, b.bottom, 0.0001f)
    }
}
