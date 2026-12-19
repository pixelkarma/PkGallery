package com.pixelkarma.pkgallery

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.util.Size
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class Photo(
    val uri: Uri,
    val name: String,
    val mime: String,
    val folder: String = "",
    val chronology: PhotoChronology = PhotoChronology(),
    val modified: Long = 0,
    val bytes: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val companion: Photo? = null,
) {
    val aspectRatio: Float get() = if (width > 0 && height > 0) width.toFloat() / height else 1f
    val key: String get() = uri.toString()
    val raw: Boolean get() = mime == "image/x-adobe-dng" || name.endsWith(".dng", ignoreCase = true)
    val originals: List<Uri> get() = listOfNotNull(uri, companion?.uri)

    fun withCompanion(jpeg: Photo): Photo = copy(companion = jpeg, chronology = chronology.withCompanion(jpeg.chronology))
}

internal enum class ShareFormat { AUTO, JPEG, ORIGINAL }

internal data class PhotoDetails(val rows: List<Pair<String, String>>)

internal data class PhotoEdits(val current: Edit = Edit(), val reset: Edit = Edit())

internal class GalleryStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences("gallery", Context.MODE_PRIVATE)
    private val saveLock = Mutex()
    private val exportRoot = File(context.cacheDir, "exports")
    val collection: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    fun viewerMode(): ViewerMode = if (preferences.getBoolean("continuous_view", false)) {
        ViewerMode.CONTINUOUS
    } else ViewerMode.PAGED

    fun setViewerMode(mode: ViewerMode) {
        preferences.edit().putBoolean("continuous_view", mode == ViewerMode.CONTINUOUS).apply()
    }

    // Resolve an image using its usual Android association without sending a library photo.
    suspend fun defaultViewerIntent(): Intent = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "default-viewer").apply { mkdirs() }
        val sample = File(directory, "PkGallery.jpg")
        val icon = BitmapFactory.decodeResource(context.resources, R.drawable.appicon)
        try {
            sample.outputStream().use { output -> check(icon.compress(Bitmap.CompressFormat.JPEG, 85, output)) }
        } finally {
            icon.recycle()
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", sample)
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun favorites(): Set<String> = preferences.getStringSet("favorites", emptySet()).orEmpty().toSet()

    fun setFavorites(favorites: Set<String>) {
        preferences.edit().putStringSet("favorites", favorites.toSet()).apply()
    }

    suspend fun library(): List<Photo> = withContext(Dispatchers.IO) {
        val photos = resolver.query(collection, IMAGE_FIELDS, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toPhoto())
            }
        } ?: emptyList()
        val pairs = cameraPairs(photos.map { it.pairCandidate() })
        val byKey = photos.associateBy(Photo::key)
        val pairedJpegs = pairs.values.toSet()
        photos.filterNot { it.key in pairedJpegs }.map { photo ->
            val companion = byKey[pairs[photo.key]]
            if (companion == null) photo else photo.withCompanion(companion)
        }.sortedWith(compareByDescending<Photo> { it.chronology }.thenByDescending { it.key })
    }

    suspend fun external(uri: Uri, rawUri: Uri?): Photo = withContext(Dispatchers.IO) {
        val image = mediaPhoto(uri) ?: return@withContext externalImage(uri)
        val raw = rawUri?.let(::mediaPhoto)
        if (raw != null && cameraPairs(listOf(raw.pairCandidate(), image.pairCandidate()))[raw.key] == image.key) {
            raw.withCompanion(image)
        } else image
    }

    private fun Photo.pairCandidate() = PairCandidate(key, folder, name, raw)

    private fun mediaPhoto(uri: Uri): Photo? {
        val path = uri.pathSegments
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY || path.size != 4 ||
            path[1] != "images" || path[2] != "media" || path[3].toLongOrNull() == null
        ) return null
        return runCatching {
            resolver.query(uri, IMAGE_FIELDS, null, null, null)?.use { if (it.moveToFirst()) it.toPhoto(uri) else null }
        }.getOrNull()
    }

    private fun Cursor.toPhoto(incomingUri: Uri? = null): Photo {
        val id = getLong(0)
        val volume = getString(3) ?: MediaStore.VOLUME_EXTERNAL
        val uri = incomingUri ?: ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(volume), id)
        val sideways = getInt(11) % 180 != 0
        return Photo(uri, getString(1) ?: "Photo", getString(2) ?: "image/*", "$volume/${getString(4).orEmpty()}",
            PhotoChronology(takenAt = getLong(5), addedAt = getLong(6) * 1000, mediaId = id),
            getLong(7), getLong(8), getInt(if (sideways) 10 else 9), getInt(if (sideways) 9 else 10))
    }

    private fun externalImage(uri: Uri): Photo {
        var name = uri.lastPathSegment ?: "Photo"
        var bytes = 0L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { if (it.moveToFirst()) { name = it.getString(0) ?: name; bytes = it.getLong(1) } }
        }
        return Photo(uri, name, resolver.getType(uri) ?: "image/*", bytes = bytes)
    }

    private fun savedJpegEdit(photo: Photo): Edit =
        decodeEdit(preferences.getString("edit:${photo.key}", null)) ?: Edit()

    suspend fun photoEdits(photo: Photo): PhotoEdits = withContext(Dispatchers.IO) {
        if (!photo.raw) return@withContext PhotoEdits(savedJpegEdit(photo))
        safeDng(photo) { dng ->
            val saved = xmpEdit(dng.metadata())
            val capture = cameraRecipe(dng.cameraRecipe())
            if (capture == null || !dng.hasRawRoot()) return@safeDng PhotoEdits(saved ?: Edit())
            val dimensions = dng.dimensions()
            val sensorPortrait = dimensions != null && dimensions.first < dimensions.second
            val portrait = sensorPortrait xor ((dng.orientation() ?: 1) in 5..8)
            // Older gallery edits were made against the filtered JPEG.
            val current = saved ?: if (dng.hasGalleryPreview()) Edit() else capture.rawEdit(portrait)
            PhotoEdits(current, reset = Edit(rawSource = true))
        } ?: PhotoEdits()
    }

    suspend fun save(photo: Photo, edit: Edit, editorPreview: Bitmap?): Bitmap? = saveLock.withLock {
        withContext(Dispatchers.IO) {
            if (photo.raw) {
                val source = editSource(photo, EXPORT_SIZE, edit.rawSource)
                val rendered = render(source, edit)
                val preview = rendered.jpeg()
                val displayPreview = rendered.fitForDisplay(2304)
                val original = if (edit.rawSource || safeDng(photo) { it.sourcePreview() != null } == true) {
                    null
                } else source.jpeg()
                withDng(photo, "rw") { dng ->
                    dng.savePreview(preview, writeXmp(dng.metadata(), edit), original)
                }
                displayPreview
            } else {
                check(preferences.edit().putString("edit:${photo.key}", edit.encode()).commit()) {
                    "Couldn’t save the photo adjustments"
                }
                editorPreview
            }
        }
    }

    private fun Bitmap.fitForDisplay(limit: Int): Bitmap {
        val longest = maxOf(width, height)
        if (longest <= limit) return this
        val scale = limit.toFloat() / longest
        return Bitmap.createScaledBitmap(this, (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1), true)
    }

    suspend fun thumbnail(photo: Photo, size: Int): Bitmap = withContext(Dispatchers.IO) {
        if (photo.raw) {
            val preview = safeDng(photo) { dng ->
                if (photo.companion == null) dng.displayPreview() else dng.galleryPreview()
            }
            if (preview != null) return@withContext decode(preview, size)
        } else {
            val edit = savedJpegEdit(photo)
            if (edit != Edit()) return@withContext render(decode(photo.uri, size * 2), edit)
        }
        val uri = photo.companion?.uri ?: photo.uri
        try {
            resolver.loadThumbnail(uri, Size(size, size), null)
        } catch (_: IOException) {
            display(photo, size)
        }
    }

    suspend fun display(photo: Photo, size: Int): Bitmap = withContext(Dispatchers.IO) {
        if (photo.raw) {
            safeDng(photo) { it.displayPreview() }?.let { return@withContext decode(it, size) }
            return@withContext decodeDngFallback(photo, size)
        }
        val source = decode(photo.uri, size)
        val edit = savedJpegEdit(photo)
        if (edit == Edit()) source else render(source, edit)
    }

    suspend fun editSource(photo: Photo, size: Int, rawSource: Boolean = false): Bitmap = withContext(Dispatchers.IO) {
        if (!photo.raw) return@withContext decode(photo.uri, size)
        if (rawSource) return@withContext decodeRaw(photo, size)
        safeDng(photo) { it.sourcePreview() }?.let { return@withContext decode(it, size) }
        decodeDngFallback(photo, size)
    }

    private suspend fun decodeDngFallback(photo: Photo, size: Int): Bitmap {
        photo.companion?.let { return decode(it.uri, size) }
        val source = decode(photo.uri, size)
        val capture = safeDng(photo) { cameraRecipe(it.cameraRecipe()) }
        return if (capture == null) source else {
            render(source, Edit(filter = capture.filter, crop = Crop(ratio = capture.ratio)))
        }
    }

    private fun decodeRaw(photo: Photo, size: Int): Bitmap {
        val copy = File.createTempFile("PkGallery-raw-", ".dng", context.cacheDir)
        try {
            val input = resolver.openInputStream(photo.uri) ?: throw IOException("Couldn’t open DNG")
            input.use { source -> copy.outputStream().use { source.copyTo(it) } }
            val orientation = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_WRITE).use {
                Dng(DescriptorDngFile(it)).prepareRawDecodeCopy()
            }
            val image = decode(ImageDecoder.createSource(copy), size)
            val transform = Matrix().apply {
                when (orientation) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> {
                        setRotate(90f)
                        postScale(-1f, 1f)
                    }
                    ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                    ExifInterface.ORIENTATION_TRANSVERSE -> {
                        setRotate(270f)
                        postScale(-1f, 1f)
                    }
                    ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
                }
            }
            return Bitmap.createBitmap(image, 0, 0, image.width, image.height, transform, true).also {
                if (it !== image) image.recycle()
            }
        } finally {
            copy.delete()
        }
    }

    @SuppressLint("ExifInterface")
    suspend fun details(photo: Photo): PhotoDetails = withContext(Dispatchers.IO) {
        val exif = runCatching { resolver.openInputStream(photo.uri)?.use(::ExifInterface) }.getOrNull()
        val rows = buildList {
            add("File" to photo.name)
            add("Type" to if (photo.raw) "DNG RAW" else photo.mime)
            if (photo.bytes > 0) add("Size" to android.text.format.Formatter.formatFileSize(context, photo.bytes))
            if (photo.folder.contains('/')) add("Folder" to photo.folder.substringAfter('/').trimEnd('/'))
            photo.companion?.let { add("Camera JPEG" to it.name) }
            val width = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0) ?: 0
            val height = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0) ?: 0
            val dimensions = if (photo.raw) safeDng(photo) { it.dimensions() } else width to height
            if (dimensions != null && dimensions.first > 0 && dimensions.second > 0) {
                add("Dimensions" to "${dimensions.first} × ${dimensions.second}")
            }
            listOf(
                "Taken" to ExifInterface.TAG_DATETIME_ORIGINAL, "Make" to ExifInterface.TAG_MAKE,
                "Model" to ExifInterface.TAG_MODEL, "Lens" to "LensModel", "ISO" to ExifInterface.TAG_ISO_SPEED_RATINGS,
                "Exposure (s)" to ExifInterface.TAG_EXPOSURE_TIME, "Aperture" to ExifInterface.TAG_F_NUMBER,
                "Focal length (mm)" to ExifInterface.TAG_FOCAL_LENGTH, "Orientation" to ExifInterface.TAG_ORIENTATION,
            ).forEach { (label, tag) ->
                exif?.getAttribute(tag)?.takeIf { it.isNotBlank() }?.let { add(label to it) }
            }
            if (photo.raw) safeDng(photo) { cameraRecipe(it.cameraRecipe()) }?.let {
                add("Camera filter" to (PhotoFilter.entries.firstOrNull { filter -> filter.name == it.filter }?.label ?: it.filter))
                add("Camera crop" to it.ratio.toString())
                add("Camera zoom" to "${it.zoom}×")
            }
        }
        PhotoDetails(rows)
    }

    suspend fun share(photos: List<Photo>, format: ShareFormat): Intent = withContext(Dispatchers.IO) {
        val uris = ArrayList<Uri>(photos.size)
        if (format != ShareFormat.ORIGINAL) exportRoot.mkdirs()
        exportRoot.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600 * 1000 }
            ?.forEach { it.delete() }
        for (photo in photos) {
            if (format == ShareFormat.ORIGINAL ||
                (format == ShareFormat.AUTO && !photo.raw && savedJpegEdit(photo) == Edit())) {
                uris.add(photo.uri)
            } else {
                val file = File.createTempFile("PkGallery-", ".jpg", exportRoot)
                try {
                    val preview = if (photo.raw) safeDng(photo) { it.galleryPreview() } else null
                    file.outputStream().use { stream ->
                        if (preview != null) stream.write(preview) else {
                            check(display(photo, EXPORT_SIZE).compress(Bitmap.CompressFormat.JPEG, 95, stream))
                        }
                    }
                    uris.add(FileProvider.getUriForFile(context, "${context.packageName}.exports", file))
                } catch (error: Exception) {
                    file.delete()
                    throw error
                }
            }
        }
        require(uris.isNotEmpty())
        Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = when {
                format == ShareFormat.JPEG -> "image/jpeg"
                photos.size == 1 && uris.first() == photos.first().uri -> photos.first().mime
                else -> "image/*"
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newUri(resolver, "Photos", uris.first()).also { clip ->
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            }
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
    }

    private fun decode(uri: Uri, size: Int) = decode(ImageDecoder.createSource(resolver, uri), size)
    private fun decode(bytes: ByteArray, size: Int) = decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), size)
    private fun decode(source: ImageDecoder.Source, size: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (width, height) = info.size.let { it.width to it.height }
            val scale = minOf(1f, size.toFloat() / maxOf(width, height))
            decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    private fun Bitmap.jpeg(): JpegPreview = ByteArrayOutputStream().use { output ->
        check(compress(Bitmap.CompressFormat.JPEG, 95, output))
        JpegPreview(output.toByteArray(), width, height)
    }

    private fun <T> safeDng(photo: Photo, block: (Dng) -> T): T? =
        runCatching { withDng(photo, "r", block) }.getOrNull()

    private fun <T> withDng(photo: Photo, mode: String, block: (Dng) -> T): T =
        (resolver.openFileDescriptor(photo.uri, mode) ?: throw IOException("Couldn’t open DNG")).use { handle ->
            block(Dng(DescriptorDngFile(handle)))
        }

    private companion object {
        const val EXPORT_SIZE = 4608
        val IMAGE_FIELDS = arrayOf(
            MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.VOLUME_NAME, MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.DATE_MODIFIED, MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT, MediaStore.Images.Media.ORIENTATION,
        )
    }
}

private class DescriptorDngFile(private val handle: ParcelFileDescriptor) : DngFile {
    private val fd: FileDescriptor get() = handle.fileDescriptor
    override val size: Long get() = Os.fstat(fd).st_size

    override fun read(offset: Long, count: Int): ByteArray {
        val size = size
        if (offset < 0 || count < 0 || offset > size - count) throw IOException("Incomplete DNG")
        val bytes = ByteArray(count)
        var copied = 0
        while (copied < count) {
            val read = Os.pread(fd, bytes, copied, count - copied, offset + copied)
            if (read <= 0) throw IOException("Incomplete DNG")
            copied += read
        }
        return bytes
    }

    override fun write(offset: Long, bytes: ByteArray) {
        var copied = 0
        while (copied < bytes.size) {
            val written = Os.pwrite(fd, bytes, copied, bytes.size - copied, offset + copied)
            if (written <= 0) throw IOException("Couldn’t update DNG")
            copied += written
        }
    }

    override fun sync() = fd.sync()
}
