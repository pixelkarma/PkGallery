package com.pixelkarma.pkgallery

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerCenterTest {
    @Test fun snapCentersInTheViewportEvenWhenOnlyOneEndHasPadding() {
        assertEquals(0, centeredItemOffset(viewportSize = 800, itemSize = 240, beforePadding = 280))
        assertEquals(280, centeredItemOffset(viewportSize = 800, itemSize = 240, beforePadding = 0))
        assertEquals(20, centeredItemOffset(viewportSize = 800, itemSize = 240, beforePadding = 260))
    }

    @Test fun differentWidthLabelsCanEachBeCenteredWithTheSameLeadingPadding() {
        assertEquals(0, centeredItemOffset(viewportSize = 360, itemSize = 100, beforePadding = 130))
        assertEquals(18, centeredItemOffset(viewportSize = 360, itemSize = 64, beforePadding = 130))
        assertEquals(-15, centeredItemOffset(viewportSize = 360, itemSize = 130, beforePadding = 130))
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
        assertEquals(-200, centeredItemOffset(viewportSize = 800, itemSize = 1200, beforePadding = 0))
    }
}
