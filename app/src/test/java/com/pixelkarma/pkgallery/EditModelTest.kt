package com.pixelkarma.pkgallery

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditModelTest {
    @Test fun cropKeepsCornersCoveredDuringStraighteningAndPanning() {
        for ((width, height) in listOf(4000 to 3000, 3000 to 4000, 1920 to 1080)) {
            for (angle in listOf(-174.2f, -60.5f, -15.8f, 0f, 2.4f, 43.5f, 90f, 145f)) {
                for (ratio in listOf(0f, 1f, .75f, 16f / 9)) {
                    for (zoom in listOf(1f, 1.7f)) {
                        val bounds = Crop(ratio, angle, zoom, x = -.8f, y = .9f).geometry(width, height)
                        val c = cos(Math.toRadians(angle.toDouble()))
                        val s = sin(Math.toRadians(angle.toDouble()))
                        for (x in listOf(-bounds.width / 2, bounds.width / 2)) {
                            for (y in listOf(-bounds.height / 2, bounds.height / 2)) {
                                val dx = x - bounds.centerX
                                val dy = y - bounds.centerY
                                assertTrue(abs(dx * c + dy * s) <= width * bounds.scale / 2 + .002)
                                assertTrue(abs(-dx * s + dy * c) <= height * bounds.scale / 2 + .002)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun pinchPreservesThePointUnderTheGestureWhenThereIsRoomToPan() {
        val before = Crop(zoom = 2f, x = .1f, y = -.1f)
        val anchorX = .2f
        val anchorY = -.3f
        val changed = before.reframe(4000, 3000, anchorX, anchorY, .04f, -.02f, 1.25f, 0f)

        assertEquals(2.5f, changed.zoom, .001f)
        assertEquals(anchorX + .04f + (before.x - anchorX) * 1.25f, changed.x, .001f)
        assertEquals(anchorY - .02f + (before.y - anchorY) * 1.25f, changed.y, .001f)
    }

    @Test fun panningAndTwistingAtMinimumZoomStayWithinTheCrop() {
        val moved = Crop().reframe(4000, 3000, .1f, -.1f, 5f, -5f, .5f, 7.25f)
        val bounds = moved.geometry(4000, 3000)

        assertEquals(1f, moved.zoom, 0f)
        assertEquals(7.25f, moved.degrees, .001f)
        assertEquals(bounds.centerX / bounds.width, moved.x, .00001f)
        assertEquals(bounds.centerY / bounds.height, moved.y, .00001f)
        assertTrue(abs(moved.x) < .5f && abs(moved.y) < .5f)
    }

    @Test fun pinchingInwardNearFitSnapsToFullView() {
        assertEquals(1f, pinchScale(1.25f, .95f, maximum = 7f), .0001f)
        assertEquals(1.35f, pinchScale(1.5f, .9f, maximum = 7f), .0001f)
    }

    @Test fun pinchingOutwardOrPanningDoesNotSnapToFit() {
        assertEquals(1.1f, pinchScale(1f, 1.1f, maximum = 7f), .0001f)
        assertEquals(1.1f, pinchScale(1.1f, 1f, maximum = 7f), .0001f)
    }

    @Test fun cropSnapToFitKeepsTheFrameAndRotation() {
        val before = Crop(ratio = .75f, degrees = 18f, zoom = 1.25f)
        val after = before.reframe(4000, 3000, 0f, 0f, 0f, 0f, .95f, 0f)

        assertEquals(1f, after.zoom, .0001f)
        assertEquals(before.ratio, after.ratio, .0001f)
        assertEquals(before.degrees, after.degrees, .0001f)
    }

    @Test fun onlyUnambiguousPairsFromTheSameFolderAreGrouped() {
        val base = "PK_123_RAW"
        val raw = PairCandidate("raw", "primary/DCIM/PkCamera/", "$base.dng", true)
        val jpeg = PairCandidate("jpg", raw.folder, "$base.jpg", false)
        assertEquals(mapOf("raw" to "jpg"), cameraPairs(listOf(raw, jpeg)))
        assertTrue(cameraPairs(listOf(raw, jpeg.copy(folder = "card/DCIM/PkCamera/"))).isEmpty())
        assertTrue(cameraPairs(listOf(raw, jpeg, jpeg.copy(key = "duplicate"))).isEmpty())
        assertTrue(cameraPairs(listOf(raw.copy(name = "IMG_1.dng"), jpeg.copy(name = "IMG_1.jpg"))).isEmpty())
    }
}
