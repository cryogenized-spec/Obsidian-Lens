package com.obsidianlens.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoGestureMathTest {

    @Test
    fun gestureSeekClampsWithinVideoDuration() {
        val forward = VideoGestureMath.computeGestureSeekTarget(
            startPositionMs = 10_000L,
            dragDeltaX = 500f,
            viewportWidthPx = 1000f,
            durationMs = 40_000L,
        )
        assertEquals(30_000L, forward)

        val clampedMax = VideoGestureMath.computeGestureSeekTarget(
            startPositionMs = 35_000L,
            dragDeltaX = 800f,
            viewportWidthPx = 1000f,
            durationMs = 40_000L,
        )
        assertEquals(40_000L, clampedMax)

        val clampedMin = VideoGestureMath.computeGestureSeekTarget(
            startPositionMs = 5_000L,
            dragDeltaX = -900f,
            viewportWidthPx = 1000f,
            durationMs = 40_000L,
        )
        assertEquals(0L, clampedMin)
    }

    @Test
    fun verticalGestureComputesBrightnessAndVolumeSafely() {
        val brighter = VideoGestureMath.computeVerticalLevel(
            startLevel = 0.5f,
            dragDeltaY = -325f,
            viewportHeightPx = 1000f,
            minValue = 0.05f,
            maxValue = 1.0f,
        )
        assertEquals(1.0f, brighter, 0.01f)

        val dimmer = VideoGestureMath.computeVerticalLevel(
            startLevel = 0.2f,
            dragDeltaY = 500f,
            viewportHeightPx = 1000f,
            minValue = 0.05f,
            maxValue = 1.0f,
        )
        assertEquals(0.05f, dimmer, 0.001f)
    }

    @Test
    fun formatMillisFormatsMinutesAndSeconds() {
        assertEquals("0:00", formatMillis(0L))
        assertEquals("0:42", formatMillis(42_000L))
        assertEquals("2:05", formatMillis(125_000L))
    }
}
