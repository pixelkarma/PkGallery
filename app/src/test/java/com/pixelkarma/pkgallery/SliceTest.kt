package com.pixelkarma.pkgallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SliceTest {
    // Apply the renderer's clip rectangles and translations to individually labelled pixels.
    private fun Slice.applyTo(rows: List<String>): List<String> {
        val layout = layout(rows.first().length, rows.size)
        val result = List(layout.height) { CharArray(layout.width) }
        for ((left, top, right, bottom, dx, dy) in layout.parts) {
            for (y in top until bottom) for (x in left until right) {
                assertEquals('\u0000', result[y][x])
                result[y][x] = rows[y + dy][x + dx]
            }
        }
        return result.map { it.concatToString() }
    }

    private val image = listOf("abcd", "efgh", "ijkl", "mnop")

    @Test fun rowsAndColumnsCollapseInSequence() {
        val shorter = Slice(Crop(), true, .25f, .75f).applyTo(image)
        assertEquals(listOf("abcd", "mnop"), shorter)
        assertEquals(listOf("ad", "mp"), Slice(Crop(), false, .25f, .75f).applyTo(shorter))
    }

    @Test fun edgesAndRoundingPreserveAtLeastOnePixel() {
        assertEquals(image.drop(1), Slice(Crop(), true, 0f, .01f).applyTo(image))
        assertEquals(image.map { it.take(3) }, Slice(Crop(), false, .99f, 1f).applyTo(image))
        val wide = Slice(Crop(), true, .01f, .99f)
        assertEquals(listOf("mnop"), wide.applyTo(image))
        assertEquals(listOf("abcd"), wide.applyTo(image.take(1)))
        assertEquals(20, wide.layout(50, 1000).height)
    }

    @Test fun draggingMovesOrResizesWithoutCrossingEdges() {
        val band = SliceBand(.25f, .75f)
        assertEquals(SliceBand(0f, .5f), band.drag(.5f, -1f, .1f, .01f))
        assertEquals(SliceBand(.5f, 1f), band.drag(.5f, 1f, .1f, .01f))
        val top = band.drag(.25f, -1f, .1f, .01f)
        assertEquals(SliceBand(0f, .75f), top)
        assertTrue(top.drag(.75f, 1f, .1f, .01f).end < 1f)
        assertTrue(top.drag(0f, 1f, .1f, .01f).start < .75f)
    }
}
