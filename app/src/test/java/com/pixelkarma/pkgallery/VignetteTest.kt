package com.pixelkarma.pkgallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VignetteTest {
    @Test fun maximumKeepsTheCenterClearAndDarkensTheWholePerimeter() {
        val vignette = Vignette(width = 401, height = 301, amount = 1f)

        assertEquals(1f, vignette.shade(200, 150), 0f)
        for ((x, y) in listOf(0 to 150, 400 to 150, 200 to 0, 200 to 300, 0 to 0)) {
            assertTrue(vignette.shade(x, y) < .16f)
        }
        assertTrue(vignette.shade(200, 50) > vignette.shade(200, 0))
    }

    @Test fun equalRadiiHaveEqualFalloffOnASquare() {
        val vignette = Vignette(width = 501, height = 501, amount = 1f)
        assertEquals(vignette.shade(375, 250), vignette.shade(350, 325), .0001f)
    }

    @Test fun positiveSliderCanGoFromSubtleToNearBlack() {
        assertTrue(Vignette(401, 401, .1f).shade(0, 200) > .9f)
        assertTrue(Vignette(401, 401, .5f).shade(0, 200) in .55f..75f)
        assertTrue(Vignette(401, 401, 1f).shade(0, 200) < .03f)
    }

    @Test fun negativeSliderRetainsItsOriginalBrightening() {
        val edge = (1f / 401 - 1f).let { it * it / 2f }
        assertEquals(1f + edge * edge * .55f, Vignette(401, 401, -1f).shade(0, 200), .0001f)
    }
}
