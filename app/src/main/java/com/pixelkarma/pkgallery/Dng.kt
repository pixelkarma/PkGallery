package com.pixelkarma.pkgallery

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal interface DngFile {
    val size: Long
    fun read(offset: Long, count: Int): ByteArray
    fun write(offset: Long, bytes: ByteArray)
    fun sync()
}

internal data class JpegPreview(val bytes: ByteArray, val width: Int, val height: Int)

internal class Dng(private val file: DngFile) {
    private data class Directory(val fields: Map<Int, ByteArray>, val next: Long)

    private val header = file.read(0, 8)
    private val order = when (header[0].toInt() to header[1].toInt()) {
        73 to 73 -> ByteOrder.LITTLE_ENDIAN
        77 to 77 -> ByteOrder.BIG_ENDIAN
        else -> throw IOException("Invalid TIFF byte order")
    }
    private val rootOffset = buffer(header).getInt(4).unsigned()
    private val root = directory(rootOffset)

    init {
        if (buffer(header).getShort(2).toInt() != 42 || 50706 !in root.fields) {
            throw IOException("Unsupported DNG container")
        }
    }

    private fun buffer(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(order)
    private fun buffer(size: Int) = buffer(ByteArray(size))
    private fun Int.unsigned() = toLong() and 0xffffffffL
    private fun Short.unsigned() = toInt() and 0xffff

    private fun directory(offset: Long): Directory {
        if (offset < 8) throw IOException("Invalid DNG directory")
        val count = buffer(file.read(offset, 2)).short.unsigned()
        if (count > 4096) throw IOException("DNG directory is too large")
        val bytes = buffer(file.read(offset + 2, count * 12 + 4))
        val fields = buildMap {
            repeat(count) {
                val entry = ByteArray(12)
                bytes.get(entry)
                put(buffer(entry).short.unsigned(), entry)
            }
        }
        return Directory(fields, bytes.int.unsigned())
    }

    private fun data(field: ByteArray, maxSize: Int = 1 shl 20): ByteArray {
        val entry = buffer(field)
        val unitSize = when (entry.getShort(2).unsigned()) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11, 13 -> 4
            5, 10, 12 -> 8
            else -> throw IOException("Unsupported DNG tag type")
        }
        val length = entry.getInt(4).unsigned() * unitSize
        if (length > maxSize) throw IOException("DNG tag is too large")
        return if (length <= 4) field.copyOfRange(8, 8 + length.toInt())
        else file.read(entry.getInt(8).unsigned(), length.toInt())
    }

    private fun numbers(entry: ByteArray?): List<Long> {
        if (entry == null) return emptyList()
        val type = buffer(entry).getShort(2).unsigned()
        val bytes = buffer(data(entry))
        return when (type) {
            3 -> List(bytes.remaining() / 2) { bytes.short.unsigned().toLong() }
            4, 13 -> List(bytes.remaining() / 4) { bytes.int.unsigned() }
            else -> emptyList()
        }
    }

    private fun Directory.value(tag: Int): Long? = numbers(fields[tag]).singleOrNull()
    private fun Directory.text(tag: Int): String? =
        fields[tag]?.let { data(it).decodeToString().trimEnd('\u0000') }

    private val children: List<Pair<Long, Directory>> by lazy {
        numbers(root.fields[330]).map { offset -> offset to directory(offset) }
    }

    fun cameraRecipe(): String? = root.text(270)
    fun metadata(): String? = root.fields[700]?.let { data(it).decodeToString().trimEnd('\u0000') }
    fun orientation(): Int? = root.value(274)?.toInt()
    fun hasRawRoot(): Boolean = root.value(262) in setOf(32803L, 34892L)

    fun dimensions(): Pair<Int, Int>? {
        val raw = (listOf(root) + children.map { it.second })
            .firstOrNull { it.value(262) in setOf(32803L, 34892L) } ?: root
        val width = raw.value(256)?.toInt() ?: return null
        val height = raw.value(257)?.toInt() ?: return null
        return width to height
    }

    fun galleryPreview(): ByteArray? = previewNamed(EDITED)
    // PkCamera writes the original processed JPEG under the same name as our editing source.
    fun sourcePreview(): ByteArray? = previewNamed(SOURCE)
    fun displayPreview(): ByteArray? = galleryPreview() ?: sourcePreview()
    fun hasGalleryPreview(): Boolean = previewDirectory(EDITED) != null

    private fun previewDirectory(name: String): Directory? =
        children.firstOrNull { it.second.text(50966) == name }?.second

    private fun previewNamed(name: String): ByteArray? {
        val image = previewDirectory(name) ?: return null
        val offset = image.value(273) ?: return null
        val count = image.value(279) ?: return null
        if (image.value(259) != 7L || count !in 4..MAX_PREVIEW.toLong()) return null
        return file.read(offset, count.toInt())
    }

    fun prepareRawDecodeCopy(): Int {
        if (!hasRawRoot()) throw IOException("DNG has no RAW image in its main directory")
        val orientation = orientation() ?: 1
        if (330 !in root.fields && root.next == 0L && orientation == 1) return orientation
        // Android may decode the attached JPEG and can ignore orientation in its RAW path.
        // Decode the sensor in IFD0 and apply orientation to the bitmap ourselves.
        val fields = root.fields.toMutableMap()
        fields.remove(330)
        if (orientation != 1) {
            fields[274] = buffer(12).putShort(274).putShort(3).putInt(1).putShort(1).array()
        }
        file.write(rootOffset, directoryBytes(fields.values, 0))
        return orientation
    }

    private fun directoryBytes(entries: Collection<ByteArray>, next: Long): ByteArray {
        val bytes = buffer(2 + entries.size * 12 + 4)
        bytes.putShort(entries.size.toShort())
        entries.sortedBy { buffer(it).short.unsigned() }.forEach { bytes.put(it) }
        return bytes.putInt(next.toInt()).array()
    }

    fun savePreview(preview: JpegPreview, xmp: String, original: JpegPreview?) {
        val originalIndex = children.firstOrNull { it.second.text(50966) == SOURCE }?.first
        val appendAt = file.size
        var end = appendAt

        fun append(bytes: ByteArray): Long {
            if (end % 2 != 0L) end++
            val position = end
            end += bytes.size
            if (end > 0xffffffffL) throw IOException("DNG exceeds the TIFF offset limit")
            file.write(position, bytes)
            return position
        }

        fun field(tag: Int, type: Int, count: Int, value: ByteArray): ByteArray {
            val entry = buffer(12)
            entry.putShort(tag.toShort()).putShort(type.toShort()).putInt(count)
            if (value.size <= 4) entry.put(value) else entry.putInt(append(value).toInt())
            return entry.array()
        }

        fun long(tag: Int, number: Long) = field(tag, 4, 1, buffer(4).putInt(number.toInt()).array())
        fun short(tag: Int, number: Int) = field(tag, 3, 1, buffer(2).putShort(number.toShort()).array())
        fun ascii(tag: Int, value: String): ByteArray {
            val bytes = (value + '\u0000').encodeToByteArray()
            return field(tag, 2, bytes.size, bytes)
        }
        fun writeDirectory(entries: Collection<ByteArray>, next: Long) = append(directoryBytes(entries, next))
        fun writeJpeg(image: JpegPreview, name: String, subfile: Long): Long {
            val offset = append(image.bytes)
            val bits = buffer(6).putShort(8).putShort(8).putShort(8).array()
            return writeDirectory(listOf(
                long(254, subfile), long(256, image.width.toLong()), long(257, image.height.toLong()),
                field(258, 3, 3, bits), short(259, 7), short(262, 6), long(273, offset),
                short(274, 1), short(277, 3), long(278, image.height.toLong()),
                long(279, image.bytes.size.toLong()), short(284, 1), ascii(50966, name),
            ), 0)
        }

        val updated = writeJpeg(preview, EDITED, 1)
        val base = originalIndex ?: original?.let { writeJpeg(it, SOURCE, 0x10001) }
        val otherOffsets = children.filter { (_, image) -> image.text(50966) !in setOf(EDITED, SOURCE) }
            .map { it.first }
        val offsets = listOf(updated) + otherOffsets + listOfNotNull(base)
        val offsetBytes = buffer(offsets.size * 4)
        offsets.forEach { offsetBytes.putInt(it.toInt()) }

        val tags = root.fields.toMutableMap()
        tags[330] = field(330, 4, offsets.size, offsetBytes.array())
        val metadata = xmp.encodeToByteArray()
        tags[700] = field(700, 1, metadata.size, metadata)
        val updatedRoot = writeDirectory(tags.values, root.next)

        // Publish only after the new preview, metadata and directories are written.
        // Existing RAW strips, offsets, and camera metadata are retained byte-for-byte.
        file.sync()
        try {
            file.write(4, buffer(4).putInt(updatedRoot.toInt()).array())
            file.sync()
        } catch (failure: Exception) {
            runCatching {
                file.write(4, buffer(4).putInt(rootOffset.toInt()).array())
                file.sync()
            }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    private companion object {
        const val EDITED = "PkGallery"
        const val SOURCE = "PkGallery source"
        const val MAX_PREVIEW = 96 * 1024 * 1024
    }
}
