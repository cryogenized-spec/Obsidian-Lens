package com.obsidianlens.feature.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.mediaindex.TimelineDateIndex
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class GridDensityLevel(val columns: Int, val hudLabel: String) {
    PREVIEW(2, "2 COL • PREVIEW"),
    DAILY(3, "3 COL • DAILY"),
    COMPACT(4, "4 COL • DAILY"),
    OVERVIEW(5, "5 COL • OVERVIEW");

    fun zoomIn(): GridDensityLevel = when (this) {
        OVERVIEW -> COMPACT
        COMPACT -> DAILY
        DAILY -> PREVIEW
        PREVIEW -> PREVIEW
    }

    fun zoomOut(): GridDensityLevel = when (this) {
        PREVIEW -> DAILY
        DAILY -> COMPACT
        COMPACT -> OVERVIEW
        OVERVIEW -> OVERVIEW
    }

    companion object {
        fun fromColumns(columns: Int): GridDensityLevel = when (columns) {
            2 -> PREVIEW
            3 -> DAILY
            4 -> COMPACT
            else -> OVERVIEW
        }
    }
}

/**
 * Multi-touch pinch-to-zoom grid density modifier.
 * Only consumes pointer events when 2+ fingers are active so single-finger 120 Hz scrolling
 * and tile taps incur zero latency. Transitions between 5, 4, 3, and 2 columns in-place
 * without re-querying Room or Paging 3.
 */
fun Modifier.timelinePinchToZoom(
    currentColumns: Int,
    onColumnsChange: (Int) -> Unit,
    onPinchStateChange: (isPinching: Boolean, visualScale: Float) -> Unit,
): Modifier = composed {
    val latestColumns by rememberUpdatedState(currentColumns)
    val latestOnColumnsChange by rememberUpdatedState(onColumnsChange)
    val latestOnPinchState by rememberUpdatedState(onPinchStateChange)
    val haptics = LocalHapticFeedback.current

    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var cumulativeZoom = 1f
            var activePinch = false

            do {
                val event = awaitPointerEvent()
                val pressedCount = event.changes.count { it.pressed }
                if (pressedCount >= 2) {
                    activePinch = true
                    val zoomDelta = event.calculateZoom()
                    if (zoomDelta.isFinite() && zoomDelta > 0f) {
                        cumulativeZoom *= zoomDelta
                        val level = GridDensityLevel.fromColumns(latestColumns)
                        if (cumulativeZoom >= PINCH_ZOOM_IN_THRESHOLD) {
                            val next = level.zoomIn()
                            if (next.columns != latestColumns) {
                                latestOnColumnsChange(next.columns)
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            cumulativeZoom = 1f
                        } else if (cumulativeZoom <= PINCH_ZOOM_OUT_THRESHOLD) {
                            val next = level.zoomOut()
                            if (next.columns != latestColumns) {
                                latestOnColumnsChange(next.columns)
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            cumulativeZoom = 1f
                        }
                        latestOnPinchState(true, cumulativeZoom.coerceIn(0.88f, 1.15f))
                    }
                    event.changes.forEach { change ->
                        if (change.pressed) change.consume()
                    }
                } else if (activePinch) {
                    activePinch = false
                    cumulativeZoom = 1f
                    latestOnPinchState(false, 1f)
                }
            } while (event.changes.any { it.pressed })

            if (activePinch) {
                latestOnPinchState(false, 1f)
            }
        }
    }
}

private const val PINCH_ZOOM_IN_THRESHOLD = 1.24f
private const val PINCH_ZOOM_OUT_THRESHOLD = 0.80f

/**
 * Right-edge fast-scroll scrubber synced smoothly across 10,000+ Room-paged items.
 * Resolves exact Month/Year labels via O(log N) [TimelineDateIndex] lookup even when
 * scrubbing directly over unloaded Paging 3 placeholders.
 */
@Composable
fun TimelineFastScrollScrubber(
    gridState: LazyGridState,
    dateIndex: TimelineDateIndex,
    totalPagedEntries: Int,
    headerPrefixCount: Int,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val ext = ObsidianTheme.colors

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val totalScrollableEntries = totalPagedEntries

    val listFraction by remember(gridState, totalScrollableEntries, headerPrefixCount) {
        derivedStateOf {
            if (totalScrollableEntries <= 1) return@derivedStateOf 0f
            val firstEntryIdx = (gridState.firstVisibleItemIndex - headerPrefixCount).coerceAtLeast(0)
            val visibleCount = gridState.layoutInfo.visibleItemsInfo.size
            val maxStart = (totalScrollableEntries - visibleCount).coerceAtLeast(1)
            (firstEntryIdx.toFloat() / maxStart.toFloat()).coerceIn(0f, 1f)
        }
    }

    val activeFraction = if (isDragging) dragFraction else listFraction

    val activeLabel by remember(dateIndex, isDragging, dragFraction, gridState, headerPrefixCount) {
        derivedStateOf {
            if (isDragging) {
                dateIndex.labelForFraction(dragFraction)
            } else {
                val entryIdx = (gridState.firstVisibleItemIndex - headerPrefixCount).coerceAtLeast(0)
                dateIndex.labelForEntryIndex(entryIdx)
            }
        }
    }

    // Do not obscure the permission or memories cards at the top of the timeline.
    val hideAtHeader by remember(gridState, headerPrefixCount) {
        derivedStateOf { gridState.firstVisibleItemIndex < headerPrefixCount }
    }
    if (totalScrollableEntries <= 1 || (hideAtHeader && !isDragging)) return
    val showFloatingPill = isDragging || gridState.isScrollInProgress

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .padding(top = 12.dp, bottom = 12.dp)
            .testTag("timeline_fast_scrubber"),
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val thumbHeightPx = with(density) { 56.dp.toPx() }
        val usableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        val thumbOffsetY = (activeFraction * usableTrackPx).roundToInt()

        // Full-height 48.dp-wide invisible drag capture track on the right edge
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(48.dp)
                .fillMaxHeight()
                .pointerInput(totalScrollableEntries, headerPrefixCount, usableTrackPx) {
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            val fraction = ((offset.y - thumbHeightPx / 2f) / usableTrackPx).coerceIn(0f, 1f)
                            dragFraction = fraction
                            if (totalScrollableEntries > 0) {
                                val targetEntry = (fraction * (totalScrollableEntries - 1)).roundToInt()
                                scope.launch {
                                    gridState.scrollToItem(headerPrefixCount + targetEntry)
                                }
                            }
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            val fraction = ((change.position.y - thumbHeightPx / 2f) / usableTrackPx).coerceIn(0f, 1f)
                            dragFraction = fraction
                            if (totalScrollableEntries > 0) {
                                val targetEntry = (fraction * (totalScrollableEntries - 1)).roundToInt()
                                scope.launch {
                                    gridState.scrollToItem(headerPrefixCount + targetEntry)
                                }
                            }
                        },
                    )
                },
        )

        // Thumb + floating Month/Year glass pill tracking activeFraction smoothly
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = 0, y = thumbOffsetY) }
                .padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnimatedVisibility(
                visible = showFloatingPill,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isDragging) ext.glassSurface else ext.glassSurface.copy(alpha = 0.86f),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isDragging) ext.electricBlue else ext.glassBorderStrong,
                    ),
                    shadowElevation = if (isDragging) 10.dp else 4.dp,
                    modifier = Modifier.testTag("scrubber_month_pill"),
                ) {
                    Text(
                        text = activeLabel,
                        style = MonoSm,
                        color = ext.electricBlue,
                        modifier = Modifier.padding(
                            horizontal = if (isDragging) 14.dp else 10.dp,
                            vertical = if (isDragging) 6.dp else 4.dp,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .width(if (isDragging) 8.dp else 6.dp)
                    .height(56.dp)
                    .clip(CircleShape)
                    .background(ObsidianTheme.accentVerticalGradient),
            )
        }
    }
}
