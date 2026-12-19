package com.pixelkarma.pkgallery

import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryOrderTest {
    @Test fun captureDateTakesPriorityOverImportDate() {
        val olderCapture = PhotoChronology(takenAt = 1_000, addedAt = 8_000, mediaId = 9)
        val newerCapture = PhotoChronology(takenAt = 2_000, addedAt = 5_000, mediaId = 8)
        val noCaptureDate = PhotoChronology(addedAt = 3_000, mediaId = 7)

        assertEquals(listOf(noCaptureDate, newerCapture, olderCapture),
            listOf(olderCapture, noCaptureDate, newerCapture).sortedDescending())
    }

    @Test fun photosFromTheSameSecondUseNumericMediaIds() {
        val ids = listOf(9L, 100L, 10L, 99L)
        val photos = ids.map { PhotoChronology(addedAt = 1_000, mediaId = it) }

        assertEquals(listOf(100L, 99L, 10L, 9L), photos.sortedDescending().map { it.mediaId })
    }

    @Test fun rawWithoutACaptureDateUsesItsPairedJpegDate() {
        val raw = PhotoChronology(addedAt = 10_000, mediaId = 12)
        val jpeg = PhotoChronology(takenAt = 1_000, addedAt = 9_000, mediaId = 11)
        val other = PhotoChronology(takenAt = 2_000, addedAt = 8_000, mediaId = 10)

        assertEquals(listOf(other, raw.withCompanion(jpeg)),
            listOf(raw.withCompanion(jpeg), other).sortedDescending())
    }

    @Test fun columnChangesKeepTheAnchorInTheFirstVisibleRow() {
        val width = 356
        val spacing = 2
        val before = galleryColumnCount(width, spacing, cellWidth = 105)
        val after = galleryColumnCount(width, spacing, cellWidth = 65)

        assertEquals(3, before)
        assertEquals(5, after)
        assertEquals(12, galleryRowStart(index = 12, columns = before))
        assertEquals(10, galleryRowStart(index = 12, columns = after))
        assertEquals(0, galleryRowStart(index = 0, columns = after))
    }
}
