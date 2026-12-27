package com.obsidianlens.core.mediaindex

import com.obsidianlens.core.mediaindex.db.MediaEntityMapper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Entries emitted by the Paging 3 timeline stream (backed straight by Room [PagingSource]).
 * Layout span is resolved cleanly in [LazyVerticalGrid] (`maxLineSpan` for headers, `1` for tiles),
 * so pinching between 2, 3, 4, and 5 columns never re-queries Room.
 */
sealed interface TimelineGridEntry {
    val stableKey: String

    data class DateHeader(
        val title: String,
        val subtitle: String,
        val monthPillLabel: String,
    ) : TimelineGridEntry {
        override val stableKey: String = "header_$title"
    }

    data class MediaTile(
        val item: MediaItem,
        val monthPillLabel: String,
    ) : TimelineGridEntry {
        override val stableKey: String = "tile_${item.id}"
    }
}

data class TimelineDateAnchor(
    val startEntryIndex: Int,
    val label: String,
    val sectionTitle: String,
)

/**
 * Lightweight, O(log N) date-jump index enabling the right-edge fast-scroll scrubber
 * to display accurate Month / Year pills and scrub instantaneously across 10,000+ items,
 * even before Paging 3 materializes distant pages.
 */
data class TimelineDateIndex(
    val anchors: List<TimelineDateAnchor> = emptyList(),
    val totalEntryCount: Int = 0,
) {
    fun labelForEntryIndex(entryIndex: Int): String {
        if (anchors.isEmpty()) return "LOCAL"
        val clamped = entryIndex.coerceIn(0, (totalEntryCount - 1).coerceAtLeast(0))
        var low = 0
        var high = anchors.lastIndex
        var best = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (anchors[mid].startEntryIndex <= clamped) {
                best = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return anchors[best].label
    }

    fun labelForFraction(fraction: Float): String {
        if (totalEntryCount <= 0) return anchors.firstOrNull()?.label ?: "LOCAL"
        val targetIndex = (fraction.coerceIn(0f, 1f) * (totalEntryCount - 1)).toInt()
        return labelForEntryIndex(targetIndex)
    }

    companion object {
        fun fromEpochTimestamps(
            timestampsMs: List<Long>,
            nowMillis: Long = System.currentTimeMillis(),
        ): TimelineDateIndex {
            if (timestampsMs.isEmpty()) return TimelineDateIndex()
            val anchors = ArrayList<TimelineDateAnchor>(32)
            val monthFmt = SimpleDateFormat("MMM yyyy", Locale.US)
            var currentSection: String? = null
            var entryCursor = 0

            for (ts in timestampsMs) {
                val (sectionTitle, _) = MediaEntityMapper.computeDateSection(ts, nowMillis)
                if (sectionTitle != currentSection) {
                    val pill = when (sectionTitle) {
                        "Today", "Yesterday" -> monthFmt.format(Date(if (ts > 0L) ts else nowMillis))
                            .uppercase(Locale.US)
                        else -> sectionTitle.uppercase(Locale.US)
                    }
                    anchors.add(
                        TimelineDateAnchor(
                            startEntryIndex = entryCursor,
                            label = pill,
                            sectionTitle = sectionTitle,
                        ),
                    )
                    currentSection = sectionTitle
                    entryCursor++ // Account for inserted DateHeader separator
                }
                entryCursor++ // Account for MediaTile
            }
            return TimelineDateIndex(anchors = anchors, totalEntryCount = entryCursor)
        }

        fun fromMediaItems(items: List<MediaItem>): TimelineDateIndex {
            val entries = buildSeedEntries(items)
            if (entries.isEmpty()) return TimelineDateIndex()
            val anchors = ArrayList<TimelineDateAnchor>()
            entries.forEachIndexed { idx, entry ->
                if (entry is TimelineGridEntry.DateHeader) {
                    anchors.add(
                        TimelineDateAnchor(
                            startEntryIndex = idx,
                            label = entry.monthPillLabel,
                            sectionTitle = entry.title,
                        ),
                    )
                }
            }
            return TimelineDateIndex(anchors = anchors, totalEntryCount = entries.size)
        }

        fun buildSeedEntries(items: List<MediaItem>): List<TimelineGridEntry> {
            val visible = items.filter { !it.isTrashed && !it.isInVault }
            if (visible.isEmpty()) return emptyList()
            val sectionOrder = listOf("Today", "Yesterday", "Dec 2026")
            val grouped = visible.groupBy { it.sectionKey }
            val orderedKeys = sectionOrder.filter { it in grouped.keys } +
                grouped.keys.filter { it !in sectionOrder }

            val result = ArrayList<TimelineGridEntry>(visible.size + orderedKeys.size)
            for (key in orderedKeys) {
                val sectionItems = grouped[key].orEmpty()
                val first = sectionItems.firstOrNull() ?: continue
                val pillLabel = when (key) {
                    "Today", "Yesterday" -> "DEC 2026"
                    else -> key.uppercase(Locale.US)
                }
                result.add(
                    TimelineGridEntry.DateHeader(
                        title = key,
                        subtitle = first.sectionSubtitle,
                        monthPillLabel = pillLabel,
                    ),
                )
                for (item in sectionItems) {
                    result.add(TimelineGridEntry.MediaTile(item = item, monthPillLabel = pillLabel))
                }
            }
            return result
        }
    }
}
