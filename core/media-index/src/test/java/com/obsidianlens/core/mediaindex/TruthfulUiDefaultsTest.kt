package com.obsidianlens.core.mediaindex

import org.junit.Assert.assertEquals
import org.junit.Test

class TruthfulUiDefaultsTest {
    @Test
    fun emptyStorageHasNoInventedMediaOrDuplicates() {
        val stats = StorageBreakdownStats()
        assertEquals(0L, stats.totalBytes)
        assertEquals(0, stats.duplicateCount)
        assertEquals(0L, stats.duplicateReclaimableBytes)
    }
    @Test
    fun formatBadgesDoNotContainSampleDurations() {
        assertEquals("4K", MediaFormatBadge.VIDEO_4K.label)
        assertEquals("VIDEO", MediaFormatBadge.VIDEO_HD.label)
    }
}
