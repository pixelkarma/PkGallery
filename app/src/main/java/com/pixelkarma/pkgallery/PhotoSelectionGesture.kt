package com.pixelkarma.pkgallery

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.dp

private data class SelectionTap(val photo: String, val position: Offset, val releasedAt: Long)

@Composable
internal fun Modifier.paintPhotoSelection(
    enabled: Boolean,
    photosUnder: (Offset, Offset) -> Set<String>,
    onPaint: (Set<String>) -> Unit,
    onPainting: (Boolean) -> Unit,
): Modifier {
    val hitPhotos by rememberUpdatedState(photosUnder)
    val paint by rememberUpdatedState(onPaint)
    val setPainting by rememberUpdatedState(onPainting)
    if (!enabled) return this
    return pointerInput(Unit) {
        var lastTap: SelectionTap? = null
        val tapRadius = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val photo = hitPhotos(down.position, down.position).singleOrNull()
            val previous = lastTap
            lastTap = null
            val secondTap = previous != null && previous.photo == photo &&
                down.uptimeMillis - previous.releasedAt in
                    viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis &&
                (down.position - previous.position).getDistance() <= tapRadius
            if (photo == null) return@awaitEachGesture

            val start = if (secondTap) {
                down.position.also { down.consume() }
            } else {
                var position = down.position
                // Leave ordinary taps and scrolls to the tile and grid until the hold is recognized.
                val endedBeforeHold = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        position = change.position
                        if (!change.pressed && hitPhotos(position, position).singleOrNull() == photo) {
                            lastTap = SelectionTap(photo, position, change.uptimeMillis)
                        }
                    } while (change.pressed)
                    true
                }
                if (endedBeforeHold == true) return@awaitEachGesture
                position
            }

            setPainting(true)
            try {
                paint(setOf(photo))
                var position = start
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    event.changes.forEach { it.consume() }
                    if (position != change.position) {
                        paint(hitPhotos(position, change.position))
                        position = change.position
                    }
                } while (change.pressed)
            } finally {
                setPainting(false)
            }
        }
    }
}

internal fun photosAlongStroke(
    grid: LayoutCoordinates, tiles: Map<String, LayoutCoordinates>, topInset: Float,
    from: Offset, to: Offset,
): Set<String> {
    if (!grid.isAttached) return emptySet()
    val viewport = Rect(0f, topInset, grid.size.width.toFloat(), grid.size.height.toFloat())
    return buildSet {
        for ((key, tile) in tiles) {
            if (!tile.isAttached) continue
            val offset = grid.localPositionOf(tile, Offset.Zero)
            val bounds = Rect(offset.x, offset.y, offset.x + tile.size.width, offset.y + tile.size.height)
                .intersect(viewport)
            if (!bounds.isEmpty && strokeIntersectsPhoto(from, to, bounds)) add(key)
        }
    }
}

internal fun strokeIntersectsPhoto(from: Offset, to: Offset, bounds: Rect): Boolean {
    var entry = 0f
    var exit = 1f
    fun clip(start: Float, end: Float, minimum: Float, maximum: Float): Boolean {
        val delta = end - start
        if (delta == 0f) return start in minimum..maximum
        val first = (minimum - start) / delta
        val last = (maximum - start) / delta
        entry = maxOf(entry, minOf(first, last))
        exit = minOf(exit, maxOf(first, last))
        return entry <= exit
    }

    return clip(from.x, to.x, bounds.left, bounds.right) &&
        clip(from.y, to.y, bounds.top, bounds.bottom)
}
