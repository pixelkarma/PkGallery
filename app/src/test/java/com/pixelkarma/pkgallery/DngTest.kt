package com.pixelkarma.pkgallery

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DngTest {
    @Test fun usesTheEmbeddedCameraJpegUntilAnEditedPreviewIsSaved() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val camera = jpeg(1)
            val file = MemoryDng(fixture(order, camera))
            file.rejectRawReads = true
            val capture = Dng(file)
            assertArrayEquals(camera.bytes, capture.displayPreview())

            val edited = jpeg(2)
            capture.savePreview(edited, "<xmp>edit</xmp>", null)
            val reopened = Dng(file)
            assertArrayEquals(edited.bytes, reopened.displayPreview())
            assertArrayEquals(camera.bytes, reopened.sourcePreview())
        }
    }

    @Test fun savesEmbeddedPreviewAndRecipeWithoutChangingRawBytesOrCameraTags() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val file = MemoryDng(fixture(order))
            val initial = file.bytes.copyOf()
            val camera = Dng(file).cameraRecipe()
            val first = jpeg(1)
            val base = jpeg(2)
            Dng(file).savePreview(first, "<xmp>first</xmp>", base)
            val reopened = Dng(file)
            assertEquals(camera, reopened.cameraRecipe())
            assertEquals(2 to 2, reopened.dimensions())
            assertEquals("<xmp>first</xmp>", reopened.metadata())
            assertArrayEquals(first.bytes, reopened.galleryPreview())
            assertArrayEquals(base.bytes, reopened.sourcePreview())
            assertArrayEquals(initial.copyOfRange(8, initial.size), file.bytes.copyOfRange(8, initial.size))
            val second = jpeg(3)
            reopened.savePreview(second, "<xmp>second</xmp>", null)
            assertArrayEquals(second.bytes, Dng(file).galleryPreview())
            assertArrayEquals(base.bytes, Dng(file).sourcePreview())
            assertEquals("<xmp>second</xmp>", Dng(file).metadata())
        }
    }

    @Test fun resettingEditedDngRestoresItsSourcePreviewAndClearsTheEditRecipe() {
        val file = MemoryDng(fixture(ByteOrder.LITTLE_ENDIAN))
        val originalBytes = file.bytes.copyOf()
        val source = jpeg(1)
        Dng(file).savePreview(jpeg(2), writeXmpRecipe(null, """{"filter":"VIVID"}"""), source)

        val edited = Dng(file)
        edited.savePreview(source, writeXmpRecipe(edited.metadata(), null), null)

        val reset = Dng(file)
        assertArrayEquals(source.bytes, reset.galleryPreview())
        assertArrayEquals(source.bytes, reset.sourcePreview())
        assertNull(reset.metadata()?.takeIf { it.contains("pkgallery:Recipe") })
        assertEquals("PkCamera test recipe", reset.cameraRecipe())
        assertArrayEquals(originalBytes.copyOfRange(8, originalBytes.size), file.bytes.copyOfRange(8, originalBytes.size))
    }

    @Test fun rawDecodeCopyHidesBothJpegsAndRetainsRawDataAndCameraMetadata() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val original = MemoryDng(fixture(order))
            Dng(original).savePreview(jpeg(1), "<xmp>edit</xmp>", jpeg(2))
            val copy = MemoryDng(original.bytes.copyOf())

            assertEquals(6, Dng(copy).prepareRawDecodeCopy())

            val raw = Dng(copy)
            assertNull(raw.galleryPreview())
            assertNull(raw.sourcePreview())
            assertEquals("PkCamera test recipe", raw.cameraRecipe())
            assertEquals("<xmp>edit</xmp>", raw.metadata())
            assertEquals(1, raw.orientation())
            assertEquals(2 to 2, raw.dimensions())
            assertArrayEquals(original.read(220, 8), copy.read(220, 8))
            assertArrayEquals(jpeg(1).bytes, Dng(original).galleryPreview())
            assertArrayEquals(jpeg(2).bytes, Dng(original).sourcePreview())
            assertEquals(6, Dng(original).orientation())
        }
    }

    @Test fun cameraFilterCanBeRemovedIndependentlyOfRawSourceAndFraming() {
        val capture = CameraRecipe("RED_SHIFT", 4f / 3f, 2f)
        val edit = capture.rawEdit(portrait = true)
        assertEquals(Edit(filter = "RED_SHIFT", crop = Crop(ratio = .75f, zoom = 2f), rawSource = true), edit)
        assertEquals(Edit(crop = edit.crop, rawSource = true), edit.copy(filter = "ORIGINAL"))
    }

    @Test fun failedAppendKeepsPreviouslyPublishedDirectoryReadable() {
        val file = MemoryDng(fixture(ByteOrder.LITTLE_ENDIAN))
        val first = jpeg(1)
        Dng(file).savePreview(first, "first", null)
        file.failAt = file.size + 12
        assertThrows(IOException::class.java) { Dng(file).savePreview(jpeg(2), "second", null) }
        assertArrayEquals(first.bytes, Dng(file).galleryPreview())
        assertEquals("first", Dng(file).metadata())
        assertNull(Dng(file).sourcePreview())
    }

    @Test fun rejectsTruncatedAndNonDngTiff() {
        assertThrows(IOException::class.java) { Dng(MemoryDng(byteArrayOf(73, 73, 42, 0))) }
        val bytes = fixture(ByteOrder.LITTLE_ENDIAN)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(8, 0)
        assertThrows(IOException::class.java) { Dng(MemoryDng(bytes)) }
    }

    private fun fixture(order: ByteOrder, cameraPreview: JpegPreview? = null): ByteArray {
        val text = "PkCamera test recipe\u0000".encodeToByteArray()
        val byteOrder: Byte = if (order == ByteOrder.LITTLE_ENDIAN) 73 else 77
        val data = ByteBuffer.allocate(if (cameraPreview == null) 256 else 320 + cameraPreview.bytes.size).order(order)
        data.put(byteOrder).put(byteOrder).putShort(42).putInt(8)
        data.putShort(if (cameraPreview == null) 11 else 12)
        fun int(tag: Int, value: Int) { data.putShort(tag.toShort()).putShort(4).putInt(1).putInt(value) }
        fun short(tag: Int, value: Int) {
            data.putShort(tag.toShort()).putShort(3).putInt(1).putShort(value.toShort()).putShort(0)
        }
        int(256, 2)
        int(257, 2)
        short(258, 16)
        short(259, 1)
        short(262, 32803)
        data.putShort(270).putShort(2).putInt(text.size).putInt(180)
        int(273, 220)
        short(274, 6)
        short(277, 1)
        int(279, 8)
        if (cameraPreview != null) int(330, 256)
        data.putShort(50706.toShort()).putShort(1).putInt(4).put(byteArrayOf(1, 4, 0, 0))
        data.putInt(0)
        data.position(180)
        data.put(text)
        data.position(220)
        data.put(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        if (cameraPreview != null) {
            val name = "PkGallery source\u0000".encodeToByteArray()
            data.position(230)
            data.put(name)
            data.position(256)
            data.putShort(5)
            int(254, 1)
            short(259, 7)
            int(273, 320)
            int(279, cameraPreview.bytes.size)
            data.putShort(50966.toShort()).putShort(2).putInt(name.size).putInt(230)
            data.putInt(0)
            data.position(320)
            data.put(cameraPreview.bytes)
        }
        return data.array()
    }

    private fun jpeg(id: Int) = JpegPreview(byteArrayOf(-1, -40, id.toByte(), -1, -39), 4, 3)

    private class MemoryDng(var bytes: ByteArray) : DngFile {
        override val size: Long get() = bytes.size.toLong()
        var failAt = Long.MAX_VALUE
        var rejectRawReads = false
        override fun read(offset: Long, count: Int): ByteArray {
            if (offset < 0 || offset + count > size) throw IOException("Truncated DNG fixture")
            check(!rejectRawReads || offset >= 228 || offset + count <= 220) { "Unexpected RAW strip read" }
            return bytes.copyOfRange(offset.toInt(), offset.toInt() + count)
        }
        override fun write(offset: Long, bytes: ByteArray) {
            val end = offset.toInt() + bytes.size
            if (end > failAt) throw IOException("Simulated write failure")
            if (end > size) this.bytes = this.bytes.copyOf(end)
            bytes.copyInto(this.bytes, offset.toInt())
        }
        override fun sync() = Unit
    }
}
