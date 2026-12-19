package com.pixelkarma.pkgallery

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerCenterTest {
    @Test fun snapCentersInTheViewportEvenWhenOnlyOneEndHasPadding() {
        assertEquals(0, centeredPhotoOffset(viewportHeight = 800, photoHeight = 240, topPadding = 280))
        assertEquals(280, centeredPhotoOffset(viewportHeight = 800, photoHeight = 240, topPadding = 0))
        assertEquals(20, centeredPhotoOffset(viewportHeight = 800, photoHeight = 240, topPadding = 260))
    }

    @Test fun tallPhotoFitsToTheViewportHeightAndLeavesSpaceOnBothSides() {
        assertEquals(IntSize(400, 800), fittedPhotoSize(viewportWidth = 640, viewportHeight = 800, ratio = .5f))
    }

    @Test fun shortPhotoFillsTheViewportWidth() {
        assertEquals(IntSize(640, 320), fittedPhotoSize(viewportWidth = 640, viewportHeight = 800, ratio = 2f))
    }

    @Test fun portraitFitsWhenViewportHeightShrinksInLandscape() {
        assertEquals(IntSize(180, 360), fittedPhotoSize(viewportWidth = 800, viewportHeight = 360, ratio = .5f))
    }

    @Test fun snapCentersPortraitsTallerThanTheViewport() {
        assertEquals(-200, centeredPhotoOffset(viewportHeight = 800, photoHeight = 1200, topPadding = 0))
    }
}
