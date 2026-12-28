package com.winegrower.rallery.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.winegrower.rallery.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlin.math.roundToInt

private val HANDLE_HEIGHT = 56.dp
/** Shorter lists are quicker to scroll by hand. */
private const val MIN_SCREENS = 4

/** Handle at the right edge that jumps through a long grid; [label] names the place under it. */
@Composable
fun BoxScope.FastScroller(state: LazyGridState, label: (index: Int) -> String) {
    val currentLabel by rememberUpdatedState(label)
    var trackHeight by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    val travel = (trackHeight - with(LocalDensity.current) { HANDLE_HEIGHT.toPx() }).coerceAtLeast(1f)
    val currentTravel by rememberUpdatedState(travel)

    val long by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            info.visibleItemsInfo.isNotEmpty() && info.totalItemsCount > info.visibleItemsInfo.size * MIN_SCREENS
        }
    }
    val listFraction by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val hidden = info.totalItemsCount - info.visibleItemsInfo.size
            when {
                hidden <= 0 -> 0f
                !state.canScrollForward -> 1f
                else -> (state.firstVisibleItemIndex.toFloat() / hidden).coerceIn(0f, 1f)
            }
        }
    }
    val target by remember(state) {
        derivedStateOf { ((dragY / currentTravel).coerceIn(0f, 1f) * (state.layoutInfo.totalItemsCount - 1)).roundToInt().coerceAtLeast(0) }
    }

    LaunchedEffect(state) {
        // Only the latest position matters: a jump still in progress is dropped.
        snapshotFlow { if (dragging) target else -1 }.filter { it >= 0 }.collectLatest { state.scrollToItem(it) }
    }
    LaunchedEffect(state.isScrollInProgress, dragging) {
        if (state.isScrollInProgress || dragging) {
            shown = true
        } else {
            delay(1500)
            shown = false
        }
    }

    Box(Modifier.matchParentSize().onSizeChanged { trackHeight = it.height }) {
        AnimatedVisibility(
            shown && long,
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, (if (dragging) dragY.coerceIn(0f, travel) else listFraction * travel).roundToInt()) },
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (dragging) {
                    Text(
                        currentLabel(target),
                        Modifier.background(Palette.card, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
                Box(
                    Modifier
                        .size(36.dp, HANDLE_HEIGHT)
                        .systemGestureExclusion()
                        .draggable(
                            rememberDraggableState { dragY += it },
                            Orientation.Vertical,
                            startDragImmediately = true,
                            onDragStarted = {
                                dragY = listFraction * currentTravel
                                dragging = true
                            },
                            onDragStopped = { dragging = false },
                        ),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        Modifier
                            .padding(end = 4.dp)
                            .size(if (dragging) 10.dp else 6.dp, HANDLE_HEIGHT)
                            .background(Palette.rust, RoundedCornerShape(5.dp)),
                    )
                }
            }
        }
    }
}
