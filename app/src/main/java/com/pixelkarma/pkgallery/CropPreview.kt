package com.pixelkarma.pkgallery

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs

@Composable
internal fun CropPreview(bitmap: ImageBitmap, crop: Crop, enabled: Boolean, onCrop: (Crop) -> Unit) {
    val latestCrop by rememberUpdatedState(crop)
    val update by rememberUpdatedState(onCrop)
    val width = bitmap.width
    val height = bitmap.height
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var draggedFrame by remember(viewport, width, height) { mutableStateOf<CropFrame?>(null) }
    val bounds = crop.geometry(width, height)
    val handleMargin = with(LocalDensity.current) { 18.dp.toPx() }
    val frame = draggedFrame?.takeUnless { crop == Crop() } ?: fittedCropFrame(
        viewport.width.toFloat(), viewport.height.toFloat(), bounds.width / bounds.height, handleMargin,
    )
    val latestFrame by rememberUpdatedState(frame)
    val gestures = if (enabled) Modifier.pointerInput(viewport, width, height) {
        val touchRadius = 24.dp.toPx()
        val minimumSide = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            val initial = latestFrame
            if (initial.width <= 0f || initial.height <= 0f) return@awaitEachGesture
            val handle = initial.handleAt(down.position, touchRadius)
            if (handle != null) {
                val original = latestCrop
                down.consume()
                drag(down.id) { change ->
                    val movement = change.position - down.position
                    val target = initial.resize(handle, movement.x, movement.y, size.width.toFloat(),
                        size.height.toFloat(), minimumSide)
                    draggedFrame = target
                    update(original.resizeFrame(width, height, initial, target))
                    change.consume()
                }
            } else if (initial.contains(down.position.x, down.position.y)) {
                var pastSlop = false
                var totalZoom = 1f
                var totalRotation = 0f
                var totalPan = Offset.Zero
                // Keep the live transform here so every pointer delta is applied before recomposition.
                var current = latestCrop
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break
                    val zoom = event.calculateZoom()
                    val rotation = event.calculateRotation()
                    val pan = event.calculatePan()
                    if (!pastSlop) {
                        totalZoom *= zoom
                        totalRotation += rotation
                        totalPan += pan
                        val radius = event.calculateCentroidSize(useCurrent = false)
                        pastSlop = maxOf(abs(1f - totalZoom) * radius,
                            abs(totalRotation) * (PI.toFloat() / 180f) * radius,
                            totalPan.getDistance()) > viewConfiguration.touchSlop
                    }
                    if (pastSlop && (zoom != 1f || rotation != 0f || pan != Offset.Zero)) {
                        val anchor = event.calculateCentroid(useCurrent = false)
                        if (anchor != Offset.Unspecified) {
                            current = current.reframe(
                                width, height, (anchor.x - initial.centerX) / initial.width,
                                (anchor.y - initial.centerY) / initial.height,
                                pan.x / initial.width, pan.y / initial.height, zoom, rotation,
                            )
                            update(current)
                        }
                        event.changes.forEach { if (it.position != it.previousPosition) it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
    } else Modifier

    LaunchedEffect(crop == Crop()) {
        if (crop == Crop()) draggedFrame = null
    }

    Canvas(Modifier.fillMaxSize().padding(12.dp).clipToBounds().onSizeChanged { viewport = it }.then(gestures)) {
        if (frame.width <= 0f || frame.height <= 0f) return@Canvas
        val scale = frame.width / bounds.width
        withTransform({
            translate(frame.centerX + bounds.centerX * scale, frame.centerY + bounds.centerY * scale)
            rotate(crop.degrees, pivot = Offset.Zero)
            scale(bounds.scale * scale, bounds.scale * scale, pivot = Offset.Zero)
        }) {
            drawImage(bitmap, topLeft = Offset(-width / 2f, -height / 2f))
        }
        drawCropGuides(frame)
    }
}

private fun CropFrame.handleAt(position: Offset, maxRadius: Float): CropHandle? {
    val radius = minOf(maxRadius, width / 3, height / 3)
    return CropHandle.entries.minByOrNull { (Offset(it.x(this), it.y(this)) - position).getDistanceSquared() }
        ?.takeIf { (Offset(it.x(this), it.y(this)) - position).getDistanceSquared() <= radius * radius }
}

private fun DrawScope.drawCropGuides(frame: CropFrame) {
    val shade = Color.Black.copy(alpha = .6f)
    drawRect(shade, size = Size(size.width, frame.top))
    drawRect(shade, Offset(0f, frame.bottom), Size(size.width, size.height - frame.bottom))
    drawRect(shade, Offset(0f, frame.top), Size(frame.left, frame.height))
    drawRect(shade, Offset(frame.right, frame.top), Size(size.width - frame.right, frame.height))

    val grid = Color.White.copy(alpha = .6f)
    for (division in 1..2) {
        val x = frame.left + frame.width * division / 3
        val y = frame.top + frame.height * division / 3
        drawLine(grid, Offset(x, frame.top), Offset(x, frame.bottom))
        drawLine(grid, Offset(frame.left, y), Offset(frame.right, y))
    }

    val stroke = 3f
    val length = minOf(16.dp.toPx(), frame.width / 5, frame.height / 5)
    for (handle in CropHandle.entries) {
        val x = handle.x(frame) - handle.horizontal * stroke / 2
        val y = handle.y(frame) - handle.vertical * stroke / 2
        when {
            handle.horizontal == 0 -> drawLine(Color.White, Offset(x - length / 2, y), Offset(x + length / 2, y), stroke)
            handle.vertical == 0 -> drawLine(Color.White, Offset(x, y - length / 2), Offset(x, y + length / 2), stroke)
            else -> {
                drawLine(Color.White, Offset(x, y), Offset(x - handle.horizontal * length, y), stroke)
                drawLine(Color.White, Offset(x, y), Offset(x, y - handle.vertical * length), stroke)
            }
        }
    }
}

@Composable
internal fun SlicePreview(
    bitmap: ImageBitmap, horizontal: Boolean, band: SliceBand, enabled: Boolean, onChange: (SliceBand) -> Unit,
) {
    val current by rememberUpdatedState(band)
    val update by rememberUpdatedState(onChange)
    val ratio = bitmap.width.toFloat() / bitmap.height
    val gestures = if (enabled) Modifier.pointerInput(bitmap, horizontal) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val frame = fittedCropFrame(size.width.toFloat(), size.height.toFloat(), ratio, 18.dp.toPx())
            val length = if (horizontal) frame.height else frame.width
            if (length <= 0f) return@awaitEachGesture
            val touch = if (horizontal) (down.position.y - frame.top) / length
                else (down.position.x - frame.left) / length
            val initial = current
            val radius = 20.dp.toPx() / length
            if (touch !in (initial.start - radius)..(initial.end + radius)) return@awaitEachGesture
            down.consume()
            drag(down.id) { change ->
                val offset = change.position - down.position
                val delta = (if (horizontal) offset.y else offset.x) / length
                update(initial.drag(touch, delta, radius, minOf(.1f, 1f / length)))
                change.consume()
            }
        }
    } else Modifier

    Canvas(Modifier.fillMaxSize().padding(12.dp).then(gestures)) {
        val frame = fittedCropFrame(size.width, size.height, ratio, 18.dp.toPx())
        if (frame.width <= 0f || frame.height <= 0f) return@Canvas
        withTransform({
            translate(frame.left, frame.top)
            scale(frame.width / bitmap.width, frame.height / bitmap.height, pivot = Offset.Zero)
        }) { drawImage(bitmap) }

        fun point(along: Float, across: Float) = if (horizontal)
            Offset(frame.left + across * frame.width, frame.top + along * frame.height)
        else Offset(frame.left + along * frame.width, frame.top + across * frame.height)

        val first = point(band.start, 0f)
        val last = point(band.end, 1f)
        drawRect(Color(0x99B3261E), first, Size(last.x - first.x, last.y - first.y))
        for (edge in listOf(band.start, band.end)) {
            val from = point(edge, 0f)
            val to = point(edge, 1f)
            drawLine(Color.Black, from, to, 3.dp.toPx())
            drawLine(Color.White, from, to, 1.5.dp.toPx())
            val handle = point(edge, if (edge == band.start) .35f else .65f)
            drawCircle(Color.Black, 9.dp.toPx(), handle)
            drawCircle(Color.White, 7.dp.toPx(), handle)
        }
    }
}
