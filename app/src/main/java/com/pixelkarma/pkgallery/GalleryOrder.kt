package com.pixelkarma.pkgallery

internal data class PhotoChronology(
    val takenAt: Long = 0,
    val addedAt: Long = 0,
    val mediaId: Long = 0,
) : Comparable<PhotoChronology> {
    private val timestamp: Long get() = takenAt.takeIf { it > 0 } ?: addedAt

    fun withCompanion(companion: PhotoChronology): PhotoChronology = copy(
        takenAt = takenAt.takeIf { it > 0 } ?: companion.takenAt,
        addedAt = minOf(addedAt, companion.addedAt).takeIf { it > 0 } ?: maxOf(addedAt, companion.addedAt),
        mediaId = maxOf(mediaId, companion.mediaId),
    )

    override fun compareTo(other: PhotoChronology): Int =
        compareValuesBy(this, other, { it.timestamp }, { it.mediaId })
}

internal fun galleryColumnCount(width: Int, spacing: Int, cellWidth: Int): Int =
    ((width + spacing) / (cellWidth + spacing)).coerceAtLeast(1)

internal fun galleryRowStart(index: Int, columns: Int): Int = index - index % columns
