package com.winegrower.rallery.ui

import android.graphics.drawable.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.toSize
import coil.compose.AsyncImage
import com.winegrower.rallery.core.MediaItem
import com.winegrower.rallery.core.detailRequest
import com.winegrower.rallery.core.fullRequest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min

private const val MAX_SCALE = 8f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val DETAIL_FROM_SCALE = 1.3f

/**
 * Fitted image with pinch, double-tap and pan. While it is not zoomed, or is already panned to its
 * edge, one-finger drags are left unconsumed so the surrounding pager can turn the page.
 */
@Composable
fun ZoomableImage(item: MediaItem, active: Boolean, onTap: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnTap by rememberUpdatedState(onTap)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(Size.Zero) }
    var image by remember { mutableStateOf(Size.Unspecified) }
    var animated by remember { mutableStateOf(false) }

    fun limit(atScale: Float): Offset {
        val fitted = if (image.isSpecified && image.width > 0f && image.height > 0f) {
            image * min(box.width / image.width, box.height / image.height)
        } else {
            box
        }
        return Offset(
            ((fitted.width * atScale - box.width) / 2f).coerceAtLeast(0f),
            ((fitted.height * atScale - box.height) / 2f).coerceAtLeast(0f),
        )
    }

    /** Scales around [focus], given relative to the centre of the box. */
    fun transform(newScale: Float, focus: Offset, pan: Offset) {
        val target = newScale.coerceIn(1f, MAX_SCALE)
        val moved = focus - (focus - offset) * (target / scale) + pan
        val limit = limit(target)
        scale = target
        offset = Offset(moved.x.coerceIn(-limit.x, limit.x), moved.y.coerceIn(-limit.y, limit.y))
    }

    LaunchedEffect(active) {
        if (!active) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { box = it.toSize() }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { currentOnTap() },
                    onDoubleTap = { tap ->
                        val focus = tap - Offset(size.width / 2f, size.height / 2f)
                        val target = if (scale > 1f) 1f else DOUBLE_TAP_SCALE
                        scope.launch { animate(scale, target) { value, _ -> transform(value, focus, Offset.Zero) } }
                    },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var travelled = Offset.Zero
                    var dragging = false
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        val pan = event.calculatePan()
                        if (!dragging) {
                            travelled += pan
                            if (fingers > 1) {
                                dragging = true
                            } else if (scale > 1f && travelled.getDistance() > viewConfiguration.touchSlop) {
                                val max = limit(scale).x
                                val horizontal = abs(travelled.x) > abs(travelled.y)
                                val pastEdge = if (travelled.x > 0) offset.x >= max - 1f else offset.x <= -max + 1f
                                if (horizontal && pastEdge) break
                                dragging = true
                            }
                        }
                        if (dragging) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid.isSpecified) {
                                val focus = centroid - Offset(size.width / 2f, size.height / 2f)
                                transform(scale * event.calculateZoom(), focus, pan)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    ) {
        AsyncImage(
            remember(item) { fullRequest(context, item) },
            item.name,
            Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            onSuccess = {
                image = it.painter.intrinsicSize
                animated = it.result.drawable is Animatable
            },
        )
        // The base image is decoded at screen size; a sharper one is laid over it once zoomed in.
        // Not over an animation: the two would run out of step.
        if (active && !animated && scale > DETAIL_FROM_SCALE) {
            AsyncImage(
                remember(item) { detailRequest(context, item) },
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }
    }
}
