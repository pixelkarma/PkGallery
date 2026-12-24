package com.pixelkarma.pkgallery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

internal suspend fun render(source: Bitmap, edit: Edit): Bitmap {
    var out = source
    for (slice in edit.slices) {
        currentCoroutineContext().ensureActive()
        val previous = out
        out = drawCrop(previous, slice.crop, slice)
        if (previous !== source) previous.recycle()
    }
    if (out === source || edit.crop != Crop()) {
        val previous = out
        out = drawCrop(previous, edit.crop)
        if (previous !== source) previous.recycle()
    }
    val filter = PhotoFilter.entries.firstOrNull { it.name == edit.filter } ?: PhotoFilter.ORIGINAL
    filter.apply(out)
    if (edit.values.isNotEmpty()) adjust(out, edit)
    return out
}

private fun drawCrop(source: Bitmap, crop: Crop, slice: Slice? = null): Bitmap {
    val geometry = crop.geometry(source.width, source.height)
    val sampleScale = geometry.sampleScale
    val width = (geometry.width * sampleScale).roundToInt().coerceAtLeast(1)
    val height = (geometry.height * sampleScale).roundToInt().coerceAtLeast(1)
    val layout = slice?.layout(width, height) ?: SliceLayout(width, height)
    val out = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    // Keep the original crop transform on both sides, shifting the far side by whole pixels.
    for ((left, top, right, bottom, shiftX, shiftY) in layout.parts) {
        if (left >= right || top >= bottom) continue
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        canvas.translate(width / 2f + geometry.centerX * sampleScale - shiftX,
            height / 2f + geometry.centerY * sampleScale - shiftY)
        canvas.rotate(crop.degrees)
        canvas.scale(geometry.scale * sampleScale, geometry.scale * sampleScale)
        canvas.drawBitmap(source, -source.width / 2f, -source.height / 2f, paint)
        canvas.restore()
    }
    return out
}

private suspend fun adjust(bitmap: Bitmap, edit: Edit) {
    val width = bitmap.width
    val height = bitmap.height
    val exposure = 2f.pow(edit[Adjustment.EXPOSURE] * 2)
    val contrast = 1 + edit[Adjustment.CONTRAST] * .8f
    val brightness = edit[Adjustment.BRIGHTNESS] * .22f
    val black = edit[Adjustment.BLACK_POINT] * .22f
    val saturation = 1 + edit[Adjustment.SATURATION]
    val warmth = edit[Adjustment.WARMTH] * .18f
    val tint = edit[Adjustment.TINT] * .14f
    val vignette = edit[Adjustment.VIGNETTE].takeIf { it != 0f }?.let { Vignette(width, height, it) }
    val noise = edit[Adjustment.NOISE]
    val sharpness = edit[Adjustment.SHARPNESS]
    val definition = edit[Adjustment.DEFINITION]
    val auto = edit[Adjustment.AUTO]
    val levels = if (auto > 0) blackAndWhiteLevels(bitmap) else 0f to 1f
    val curve = FloatArray(256) { index ->
        val value = index / 255f
        val shadows = (1 - value).pow(3) * edit[Adjustment.SHADOWS] * .35f
        val highlights = value.pow(3) * edit[Adjustment.HIGHLIGHTS] * .35f
        val brilliance = (value - value * value) * edit[Adjustment.BRILLIANCE] * .8f
        val leveled = ((value - levels.first) / (levels.second - levels.first)).coerceIn(0f, 1f)
        val base = value + (leveled - value) * auto
        ((base * exposure + shadows + highlights + brilliance - .5f) * contrast + .5f + brightness - black) /
            (1 - black)
    }

    val previous = IntArray(width)
    var row = IntArray(width)
    var next = IntArray(width)
    bitmap.getPixels(row, 0, width, 0, 0, width, 1)
    row.copyInto(previous)
    val output = IntArray(width)
    val vibrance = edit[Adjustment.VIBRANCE]
    val coroutine = currentCoroutineContext()
    for (y in 0 until height) {
        coroutine.ensureActive()
        bitmap.getPixels(next, 0, width, 0, (y + 1).coerceAtMost(height - 1), width, 1)
        for (x in 0 until width) {
            val pixel = row[x]
            val r = pixel ushr 16 and 255
            val g = pixel ushr 8 and 255
            val b = pixel and 255
            val red = curve[r]
            val green = curve[g]
            val blue = curve[b]
            val luma = red * .2126f + green * .7152f + blue * .0722f
            val chroma = (maxOf(red, green, blue) - minOf(red, green, blue)).coerceIn(0f, 1f)
            val sat = saturation + vibrance * (1 - chroma)
            val shade = vignette?.shade(x, y) ?: 1f
            val local = if (noise + sharpness + definition > 0) {
                val density = lumaByte(pixel)
                val neighbors = (lumaByte(row[(x - 1).coerceAtLeast(0)]) +
                    lumaByte(row[(x + 1).coerceAtMost(width - 1)]) +
                    lumaByte(previous[x]) + lumaByte(next[x])) / 4f
                val detail = (density - neighbors) / 255f
                val smooth = (1 - abs(detail) * 12).coerceAtLeast(0f)
                detail * (sharpness * 1.8f + definition * .9f * (1 - smooth) - noise * smooth)
            } else 0f
            val outR = channel((luma + (red - luma) * sat + warmth + tint * .5f + local) * shade)
            val outG = channel((luma + (green - luma) * sat - tint + local) * shade)
            val outB = channel((luma + (blue - luma) * sat - warmth + tint * .5f + local) * shade)
            output[x] = (pixel and 0xff000000.toInt()) or (outR shl 16) or (outG shl 8) or outB
        }
        bitmap.setPixels(output, 0, width, 0, y, width, 1)
        row.copyInto(previous)
        val scratch = row
        row = next
        next = scratch
    }
}

private fun channel(value: Float): Int = (value * 255).roundToInt().coerceIn(0, 255)

private fun lumaByte(color: Int): Int =
    (54 * (color ushr 16 and 255) + 183 * (color ushr 8 and 255) + 19 * (color and 255)) shr 8

private fun blackAndWhiteLevels(bitmap: Bitmap): Pair<Float, Float> {
    val histogram = IntArray(256)
    val row = IntArray(bitmap.width)
    val step = maxOf(1, maxOf(bitmap.width, bitmap.height) / 256)
    for (y in 0 until bitmap.height step step) {
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        for (x in row.indices step step) histogram[lumaByte(row[x])]++
    }
    val tail = (histogram.sum() * .01f).toInt()
    var low = 0
    var high = 255
    var count = histogram[low]
    while (low < 255 && count <= tail) count += histogram[++low]
    count = histogram[high]
    while (high > low && count <= tail) count += histogram[--high]
    return if (high - low >= 12) low / 255f to high / 255f else 0f to 1f
}
