package com.pixelkarma.pkgallery

internal const val MAX_FRAME_ZOOM = 128f

internal data class CropFrame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2
    val centerY: Float get() = (top + bottom) / 2

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun resize(
        handle: CropHandle, dx: Float, dy: Float,
        viewportWidth: Float, viewportHeight: Float, minimumSide: Float,
    ): CropFrame {
        val minWidth = minOf(minimumSide, width)
        val minHeight = minOf(minimumSide, height)
        return CropFrame(
            left = if (handle.horizontal < 0) (left + dx).coerceIn(0f, right - minWidth) else left,
            top = if (handle.vertical < 0) (top + dy).coerceIn(0f, bottom - minHeight) else top,
            right = if (handle.horizontal > 0) (right + dx).coerceIn(left + minWidth, viewportWidth) else right,
            bottom = if (handle.vertical > 0) (bottom + dy).coerceIn(top + minHeight, viewportHeight) else bottom,
        )
    }
}

internal enum class CropHandle(val horizontal: Int, val vertical: Int) {
    TOP_LEFT(-1, -1), TOP(0, -1), TOP_RIGHT(1, -1), RIGHT(1, 0),
    BOTTOM_RIGHT(1, 1), BOTTOM(0, 1), BOTTOM_LEFT(-1, 1), LEFT(-1, 0);

    fun x(frame: CropFrame): Float = frame.centerX + horizontal * frame.width / 2
    fun y(frame: CropFrame): Float = frame.centerY + vertical * frame.height / 2
}

internal fun fittedCropFrame(width: Float, height: Float, ratio: Float, margin: Float): CropFrame {
    val inset = minOf(margin, width / 6, height / 6)
    val availableWidth = width - 2 * inset
    val availableHeight = height - 2 * inset
    val frameWidth = minOf(availableWidth, availableHeight * ratio)
    val frameHeight = minOf(availableHeight, availableWidth / ratio)
    return CropFrame(
        (width - frameWidth) / 2, (height - frameHeight) / 2,
        (width + frameWidth) / 2, (height + frameHeight) / 2,
    )
}

// Convert the on-screen frame into the same crop geometry used by preview and export.
internal fun Crop.resizeFrame(
    sourceWidth: Int, sourceHeight: Int, previous: CropFrame, target: CropFrame,
): Crop {
    if (previous == target) return this
    val before = geometry(sourceWidth, sourceHeight)
    val oldFrameScale = previous.width / before.width
    val reframed = copy(ratio = target.width / target.height, zoom = 1f)
    val after = reframed.geometry(sourceWidth, sourceHeight)
    val newFrameScale = target.width / after.width
    val moved = reframed.copy(
        zoom = (before.scale * oldFrameScale / (after.scale * newFrameScale)).coerceIn(1f, MAX_FRAME_ZOOM),
        x = (previous.centerX + before.centerX * oldFrameScale - target.centerX) / target.width,
        y = (previous.centerY + before.centerY * oldFrameScale - target.centerY) / target.height,
    )
    val clamped = moved.geometry(sourceWidth, sourceHeight)
    return moved.copy(x = clamped.centerX / clamped.width, y = clamped.centerY / clamped.height)
}
