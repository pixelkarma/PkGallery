package com.pixelkarma.pkgallery

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSelectionGestureTest {
    @Test fun fastStrokeHitsTilesBetweenPointerSamples() {
        val from = Offset(10f, 20f)
        val to = Offset(290f, 20f)

        for (column in 0..2) {
            assertTrue(strokeIntersectsPhoto(from, to, Rect(column * 100f, 0f, (column + 1) * 100f - 2f, 98f)))
        }
        assertFalse(strokeIntersectsPhoto(from, to, Rect(100f, 100f, 198f, 198f)))
    }

    @Test fun diagonalStrokeChecksOnlyThePhotosItCrosses() {
        val from = Offset(15f, 15f)
        val to = Offset(290f, 290f)

        assertTrue(strokeIntersectsPhoto(from, to, Rect(100f, 100f, 198f, 198f)))
        assertTrue(strokeIntersectsPhoto(to, from, Rect(100f, 100f, 198f, 198f)))
        assertFalse(strokeIntersectsPhoto(from, to, Rect(200f, 0f, 298f, 98f)))
    }

    @Test fun aSinglePointOnlyHitsThePhotoUnderIt() {
        val tile = Rect(100f, 100f, 198f, 198f)
        assertTrue(strokeIntersectsPhoto(Offset(150f, 150f), Offset(150f, 150f), tile))
        assertFalse(strokeIntersectsPhoto(Offset(99f, 150f), Offset(99f, 150f), tile))
    }
}
