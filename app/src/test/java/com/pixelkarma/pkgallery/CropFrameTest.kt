package com.pixelkarma.pkgallery

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CropFrameTest {
    @Test fun draggingAnEdgeChangesOnlyThatEdge() {
        val start = CropFrame(20f, 30f, 280f, 240f)
        assertEquals(CropFrame(70f, 30f, 280f, 240f), start.resize(CropHandle.LEFT, 50f, -80f, 320f, 300f, 48f))
        assertEquals(CropFrame(20f, 30f, 280f, 300f), start.resize(CropHandle.BOTTOM, 50f, 200f, 320f, 300f, 48f))
    }

    @Test fun cornerMovesBothEdgesWithoutCrossingTheOppositeCorner() {
        val start = CropFrame(20f, 30f, 280f, 240f)
        assertEquals(
            CropFrame(232f, 0f, 280f, 240f),
            start.resize(CropHandle.TOP_LEFT, 300f, -100f, 320f, 300f, 48f),
        )
    }

    @Test fun shrinkingACornerKeepsTheImageInPlaceAtHighZoom() {
        val before = Crop(zoom = 8f)
        val start = CropFrame(0f, 0f, 400f, 300f)
        val target = CropFrame(200f, 150f, 400f, 300f)
        val crop = before.resizeFrame(4000, 3000, start, target)
        val original = before.geometry(4000, 3000)
        val resized = crop.geometry(4000, 3000)
        val originalScreenScale = original.scale * start.width / original.width
        val resizedScreenScale = resized.scale * target.width / resized.width

        assertEquals(target.width / target.height, crop.ratio, .0001f)
        assertTrue(crop.zoom > 8f)
        assertEquals(originalScreenScale, resizedScreenScale, .0001f)
        assertEquals(start.centerX, target.centerX + resized.centerX * target.width / resized.width, .001f)
        assertEquals(crop.zoom, crop.reframe(4000, 3000, 0f, 0f, .06f, 0f, 1f, 0f).zoom, .0001f)
    }

    @Test fun aSmallerFrameReducesTheRenderedPixelDimensions() {
        val start = CropFrame(0f, 0f, 400f, 300f)
        val target = CropFrame(200f, 150f, 400f, 300f)
        val result = Crop().resizeFrame(4000, 3000, start, target).geometry(4000, 3000)

        assertEquals(2000f, result.width * result.sampleScale, .001f)
        assertEquals(1500f, result.height * result.sampleScale, .001f)
    }

    @Test fun enlargingRotatedCropKeepsAllCornersCovered() {
        val start = CropFrame(80f, 70f, 280f, 270f)
        val target = CropFrame(0f, 30f, 370f, 270f)
        val resized = Crop(ratio = 1f, degrees = 23f).resizeFrame(4000, 3000, start, target)
        val geometry = resized.geometry(4000, 3000)
        val radians = Math.toRadians(resized.degrees.toDouble())
        val c = cos(radians)
        val s = sin(radians)
        assertEquals(target.width / target.height, geometry.width / geometry.height, .0001f)
        for (x in listOf(-geometry.width / 2, geometry.width / 2)) {
            for (y in listOf(-geometry.height / 2, geometry.height / 2)) {
                val dx = x - geometry.centerX
                val dy = y - geometry.centerY
                assertTrue(abs(dx * c + dy * s) <= 4000 * geometry.scale / 2 + .002)
                assertTrue(abs(-dx * s + dy * c) <= 3000 * geometry.scale / 2 + .002)
            }
        }
    }
}
