package com.pixelkarma.pkgallery

import kotlin.math.sqrt

internal class Vignette(width: Int, height: Int, private val amount: Float) {
    // A partial aspect correction keeps the falloff round and still reaches the short edges of wide crops.
    private val aspect = if (amount > 0f) sqrt((width.toFloat() / height).coerceIn(.5f, 2f)) else 1f
    private val horizontal = squaredDistances(width, aspect)
    private val vertical = squaredDistances(height, 1f / aspect)
    private val start = .35f - .25f * amount
    private val end = 1.45f - .58f * amount
    private val strength = amount * (.65f + .35f * amount) * .99f

    fun shade(x: Int, y: Int): Float {
        val radiusSquared = horizontal[x] + vertical[y]
        if (amount < 0f) {
            val edge = radiusSquared.coerceAtMost(2f) * .5f
            return 1f - edge * edge * (amount * .55f)
        }
        val fade = ((radiusSquared - start) / (end - start)).coerceIn(0f, 1f)
        return 1f - fade * fade * (3f - 2f * fade) * strength
    }

    private fun squaredDistances(size: Int, weight: Float) = FloatArray(size) { index ->
        val distance = 2f * (index + .5f) / size - 1f
        distance * distance * weight
    }
}
