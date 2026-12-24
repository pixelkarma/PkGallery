package com.pixelkarma.pkgallery

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal enum class Adjustment(val label: String, val singleDirection: Boolean = false) {
    AUTO("Auto Levels", true), EXPOSURE("Exposure"), BRILLIANCE("Brilliance"),
    HIGHLIGHTS("Highlights"), SHADOWS("Shadows"), CONTRAST("Contrast"),
    BRIGHTNESS("Brightness"), BLACK_POINT("Black Point"), SATURATION("Saturation"),
    VIBRANCE("Vibrance"), WARMTH("Warmth"), TINT("Tint"), SHARPNESS("Sharpness", true),
    DEFINITION("Definition", true), NOISE("Noise Reduction", true), VIGNETTE("Vignette")
}

internal data class Crop(
    val ratio: Float = 0f,
    val degrees: Float = 0f,
    val zoom: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0f,
)

internal data class Edit(
    val filter: String = "ORIGINAL",
    val crop: Crop = Crop(),
    val values: Map<Adjustment, Int> = emptyMap(),
    val rawSource: Boolean = false,
    val slices: List<Slice> = emptyList(),
) {
    operator fun get(adjustment: Adjustment): Float = (values[adjustment] ?: 0) / 100f
    fun with(adjustment: Adjustment, value: Int): Edit =
        copy(values = if (value == 0) values - adjustment else values + (adjustment to value))
}

internal data class CropGeometry(
    val width: Float,
    val height: Float,
    val scale: Float,
    val centerX: Float,
    val centerY: Float,
) {
    val sampleScale: Float get() = minOf(1f, 1f / scale)
}

// Clamp the offset in the rotated image's coordinate space. This keeps all four
// corners inside the image even when rotation and panning are combined.
internal fun Crop.geometry(sourceWidth: Int, sourceHeight: Int): CropGeometry {
    val aspect = if (ratio > 0) ratio else sourceWidth.toFloat() / sourceHeight
    val width = minOf(sourceWidth.toFloat(), sourceHeight * aspect)
    val height = width / aspect
    val radians = Math.toRadians(degrees.toDouble())
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    val extentX = abs(c) * width + abs(s) * height
    val extentY = abs(s) * width + abs(c) * height
    val scale = maxOf(extentX / sourceWidth, extentY / sourceHeight) * zoom
    val maxX = ((sourceWidth * scale - extentX) / 2).coerceAtLeast(0f)
    val maxY = ((sourceHeight * scale - extentY) / 2).coerceAtLeast(0f)
    val dx = (c * x * width + s * y * height).coerceIn(-maxX, maxX)
    val dy = (-s * x * width + c * y * height).coerceIn(-maxY, maxY)
    return CropGeometry(width, height, scale, c * dx - s * dy, s * dx + c * dy)
}

// Keep the point under the pinch in place where the crop bounds permit it.
internal fun Crop.reframe(
    width: Int, height: Int, anchorX: Float, anchorY: Float,
    panX: Float, panY: Float, zoomChange: Float, rotation: Float,
): Crop {
    val before = geometry(width, height)
    val newAngle = ((degrees + rotation + 540f) % 360f) - 180f
    val changed = copy(degrees = newAngle, zoom = pinchScale(zoom, zoomChange, maximum = maxOf(8f, zoom)))
    val after = changed.geometry(width, height)
    val radians = Math.toRadians(rotation.toDouble())
    val c = cos(radians).toFloat()
    val s = sin(radians).toFloat()
    val scaleChange = after.scale / before.scale
    val x = before.centerX - anchorX * before.width
    val y = before.centerY - anchorY * before.height
    val moved = changed.copy(
        x = anchorX + panX + (c * x - s * y) * scaleChange / after.width,
        y = anchorY + panY + (s * x + c * y) * scaleChange / after.height,
    )
    val clamped = moved.geometry(width, height)
    return moved.copy(x = clamped.centerX / after.width, y = clamped.centerY / after.height)
}

internal fun pinchScale(current: Float, change: Float, maximum: Float): Float {
    val next = (current * change).coerceIn(1f, maximum)
    return if (change < 1f && next <= 1.2f) 1f else next
}

internal data class PairCandidate(val key: String, val folder: String, val name: String, val raw: Boolean)

// PkCamera emits the same PK_*_RAW basename for the two files from one capture.
internal fun cameraPairs(items: List<PairCandidate>): Map<String, String> =
    items.filter { it.name.startsWith("PK_") && it.name.substringBeforeLast('.').endsWith("_RAW") }
        .groupBy { it.folder to it.name.substringBeforeLast('.') }
        .values.mapNotNull { candidates ->
            val raw = candidates.singleOrNull { it.raw }
            val jpeg = candidates.singleOrNull { !it.raw && it.name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg") }
            if (raw != null && jpeg != null) raw.key to jpeg.key else null
        }.toMap()
