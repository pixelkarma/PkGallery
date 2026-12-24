package com.pixelkarma.pkgallery

import kotlin.math.roundToInt

internal enum class CropMode(val label: String) {
    NORMAL("Normal"), HORIZONTAL("H slice"), VERTICAL("V slice")
}

// Store each cut relative to the crop visible when it was made, at any resolution.
internal data class Slice(val crop: Crop, val horizontal: Boolean, val start: Float, val end: Float) {
    init {
        require(start >= 0f && start < end && end <= 1f && end - start < 1f)
    }

    private fun pixels(length: Int): IntRange {
        if (length <= 1) return IntRange.EMPTY
        val first = (start * length).roundToInt().coerceAtMost(length - 1)
        val limit = (end * length).roundToInt().coerceIn(first + 1, length)
        return first until minOf(limit, first + length - 1)
    }

    fun layout(width: Int, height: Int): SliceLayout {
        val removed = pixels(if (horizontal) height else width)
        if (removed.isEmpty()) return SliceLayout(width, height)
        val seam = removed.first
        val gap = removed.count()
        return if (horizontal) SliceLayout(width, height - gap, listOf(
            CropPart(0, 0, width, seam), CropPart(0, seam, width, height - gap, shiftY = gap),
        )) else SliceLayout(width - gap, height, listOf(
            CropPart(0, 0, seam, height), CropPart(seam, 0, width - gap, height, shiftX = gap),
        ))
    }
}

internal data class CropPart(
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val shiftX: Int = 0, val shiftY: Int = 0,
)

internal data class SliceLayout(
    val width: Int, val height: Int,
    val parts: List<CropPart> = listOf(CropPart(0, 0, width, height)),
)

internal data class SliceBand(val start: Float = .4f, val end: Float = .6f) {
    fun drag(touch: Float, delta: Float, radius: Float, minimum: Float): SliceBand {
        val minSize = minOf(minimum, end - start, 1f - (end - start))
        val near = minOf(radius, (end - start) / 3)
        return when {
            touch <= start + near -> copy(start = (start + delta).coerceIn(
                if (end == 1f) minSize else 0f, maxOf(start, end - minSize)))
            touch >= end - near -> copy(end = (end + delta).coerceIn(
                minOf(end, start + minSize), if (start == 0f) 1f - minSize else 1f))
            else -> {
                val shift = delta.coerceIn(-start, 1f - end)
                SliceBand((start + shift).coerceAtLeast(0f), (end + shift).coerceAtMost(1f))
            }
        }
    }
}
