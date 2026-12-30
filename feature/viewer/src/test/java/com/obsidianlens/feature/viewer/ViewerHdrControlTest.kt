package com.obsidianlens.feature.viewer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerHdrControlTest {
    @Test
    fun ordinaryPhotoNeverShowsHdrEvenOnCapableDisplay() {
        assertFalse(canShowUltraHdrControl(false, false, true))
        assertFalse(canShowUltraHdrControl(false, false, false))
    }

    @Test
    fun knownHdrPhotoShowsControlOnlyOnCapableDisplay() {
        assertTrue(canShowUltraHdrControl(true, false, true))
        assertFalse(canShowUltraHdrControl(true, false, false))
    }

    @Test
    fun videoDoesNotShowPhotoHdrControl() {
        assertFalse(canShowUltraHdrControl(true, true, true))
        assertFalse(canShowUltraHdrControl(false, true, true))
    }
}
