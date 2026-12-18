package com.pixelkarma.pkgallery

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun loadBitmap(vararg keys: Any?, load: suspend () -> Bitmap): State<ImageBitmap?> =
    produceState<ImageBitmap?>(null, *keys) {
        try {
            value = load().asImageBitmap()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            value = null
        }
    }

private enum class Tool { FILTERS, CROP, ADJUST }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhotoViewer(
    store: GalleryStore,
    photos: List<Photo>,
    start: Photo,
    favorites: Set<String>,
    revision: Int,
    onClose: () -> Unit,
    onFavorite: (Photo) -> Unit,
    onShare: (Photo, ShareFormat) -> Unit,
    onTrash: (Photo) -> Unit,
    feedback: (String) -> Unit,
    save: (Photo, Edit, (Boolean) -> Unit) -> Unit,
) {
    val pager = key(start.key) {
        rememberPagerState(photos.indexOfFirst { it.key == start.key }.coerceAtLeast(0)) { photos.size }
    }
    val photo = photos.getOrNull(pager.settledPage) ?: start
    var draft by rememberSaveable(photo.key, stateSaver = Saver(
        save = { it?.encode().orEmpty() },
        restore = { decodeEdit(it.takeIf(String::isNotEmpty)) },
    )) { mutableStateOf<Edit?>(null) }
    var toolbar by rememberSaveable(photo.key) { mutableStateOf(false) }
    var tool by rememberSaveable(photo.key) { mutableStateOf<Tool?>(null) }
    var adjustment by remember(photo.key) { mutableStateOf(Adjustment.EXPOSURE) }
    var showFilters by remember(photo.key) { mutableStateOf(false) }
    var info by remember(photo.key) { mutableStateOf(false) }
    var more by remember(photo.key) { mutableStateOf(false) }
    var saving by remember(photo.key) { mutableStateOf(false) }

    val saved by produceState<Edit?>(null, photo, revision) { value = store.savedEdit(photo) }
    val edit = draft
    fun leaveEditor() {
        showFilters = false
        toolbar = false
        tool = null
    }

    BackHandler {
        when {
            saving -> Unit
            toolbar -> leaveEditor()
            draft != null -> draft = null
            else -> onClose()
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF0D0E0C)).windowInsetsPadding(WindowInsets.safeDrawing)) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            windowInsets = WindowInsets(0, 0, 0, 0),
            title = {
                if (edit == null) Text(photo.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall)
            },
            navigationIcon = {
                if (edit == null) IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                } else TextButton(onClick = { draft = null; leaveEditor() }, enabled = !saving) {
                    Text("Cancel")
                }
            },
            actions = {
                if (edit != null) {
                    TextButton(enabled = !saving, onClick = {
                        saving = true
                        save(photo, edit) { successful ->
                            saving = false
                            if (successful) { draft = null; leaveEditor() }
                        }
                    }) { Text(if (saving) "Saving…" else "Save") }
                }
            },
        )

        if (edit == null) {
            HorizontalPager(
                state = pager, key = { photos[it].key }, modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { page ->
                val pagePhoto = photos[page]
                val bitmap by loadBitmap(pagePhoto, revision) { store.display(pagePhoto, 2304) }
                if (bitmap != null) Image(bitmap!!, pagePhoto.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Preview unavailable", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            var sourceFailed by remember(photo.key) { mutableStateOf(false) }
            val source by produceState<Bitmap?>(null, photo) {
                try {
                    value = store.editSource(photo, 1500)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    sourceFailed = true
                    feedback("Couldn’t load this photo for editing")
                }
            }
            val preview by loadBitmap(source, edit) {
                val input = source ?: throw IllegalStateException("Source is loading")
                withContext(Dispatchers.Default) { render(input, edit) }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (sourceFailed) Text("Editing preview unavailable")
                else if (preview == null) CircularProgressIndicator()
                else if (tool == Tool.CROP && toolbar && source != null) {
                    CropPreview(preview!!, source!!, edit) { crop -> draft = edit.copy(crop = crop) }
                } else {
                    Image(preview!!, photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                }
            }
            if (showFilters && source != null) {
                FilterPopup(source!!, edit) { filter ->
                    if (filter != null) draft = edit.copy(filter = filter)
                    showFilters = false
                }
            }
        }

        if (edit == null || !toolbar) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (edit == null) {
                    Box {
                        TextButton(onClick = { more = true }) { Text("More") }
                        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                            DropdownMenuItem(text = { Text("Share JPEG") },
                                onClick = { more = false; onShare(photo, ShareFormat.JPEG) })
                            DropdownMenuItem(text = { Text(if (photo.raw) "Share DNG" else "Share Original") },
                                onClick = { more = false; onShare(photo, ShareFormat.ORIGINAL) })
                            if (saved?.let { it != Edit() } == true) {
                                DropdownMenuItem(text = { Text("Revert edits") },
                                    onClick = { more = false; draft = Edit() })
                            }
                            if (Build.VERSION.SDK_INT >= 30) DropdownMenuItem(text = { Text("Move to Trash") },
                                onClick = { more = false; onTrash(photo) })
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onFavorite(photo) }) {
                    Text(if (photo.key in favorites) "Favorited" else "Favorite")
                }
                TextButton(onClick = { info = true }) { Text("Info") }
                TextButton(enabled = saved != null && !saving, onClick = { draft = draft ?: saved; toolbar = true }) {
                    Text("Adjust")
                }
            }
        }

        AnimatedVisibility(
            visible = edit != null && toolbar, enter = slideInVertically { it }, exit = slideOutVertically { it },
        ) {
            if (edit != null) Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 12.dp)) {
                    when (tool) {
                        Tool.CROP -> CropControls(edit.crop, enabled = !saving) { draft = edit.copy(crop = it) }
                        Tool.ADJUST -> AdjustmentControls(edit, adjustment, !saving, { adjustment = it }) {
                            draft = edit.with(adjustment, it)
                        }
                        Tool.FILTERS, null -> Unit
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(enabled = !saving, onClick = { tool = Tool.FILTERS; showFilters = true }) { Text("Filters") }
                        TextButton(enabled = !saving, onClick = { tool = Tool.CROP }) { Text("Crop") }
                        TextButton(enabled = !saving, onClick = { tool = Tool.ADJUST }) { Text("Adjust") }
                        IconButton(enabled = !saving, onClick = ::leaveEditor) { Icon(Icons.Default.Close, "Close editing tools") }
                    }
                }
            }
        }
    }
    if (info) {
        val details by produceState<PhotoDetails?>(null, photo) { value = store.details(photo) }
        AlertDialog(
            onDismissRequest = { info = false },
            title = { Text("Photo info") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    details?.rows?.forEach { (label, value) ->
                        Column {
                            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text(value)
                        }
                    } ?: CircularProgressIndicator()
                }
            },
            confirmButton = { TextButton(onClick = { info = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun CropPreview(bitmap: ImageBitmap, source: Bitmap, edit: Edit, onCrop: (Crop) -> Unit) {
    val latestCrop by rememberUpdatedState(edit.crop)
    val latestUpdate by rememberUpdatedState(onCrop)
    val aspect = bitmap.width.toFloat() / bitmap.height
    BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
        val frameWidth = minOf(maxWidth, maxHeight * aspect)
        Box(Modifier.width(frameWidth).height(frameWidth / aspect)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val crop = latestCrop
                    if (size.width > 0 && size.height > 0) {
                        val moved = crop.copy(zoom = (crop.zoom * zoom).coerceIn(1f, 8f),
                            x = crop.x + pan.x / size.width, y = crop.y + pan.y / size.height)
                        val bounds = moved.geometry(source.width, source.height)
                        latestUpdate(moved.copy(x = bounds.centerX / bounds.width, y = bounds.centerY / bounds.height))
                    }
                }
            }) {
            Image(bitmap, "Crop preview", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            Canvas(Modifier.matchParentSize()) {
                val line = Color.White.copy(alpha = .65f)
                for (division in 1..2) {
                    val x = size.width * division / 3
                    val y = size.height * division / 3
                    drawLine(line, Offset(x, 0f), Offset(x, size.height))
                    drawLine(line, Offset(0f, y), Offset(size.width, y))
                }
            }
        }
    }
}

@Composable
private fun CropControls(crop: Crop, enabled: Boolean, onCrop: (Crop) -> Unit) {
    val quarterTurn = (crop.degrees / 90f).roundToInt() * 90f
    val straighten = (crop.degrees - quarterTurn).coerceIn(-45f, 45f)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Original" to 0f, "Square" to 1f, "4:3" to 4f / 3, "3:4" to .75f, "16:9" to 16f / 9, "9:16" to 9f / 16)
            .forEach { (label, ratio) ->
                FilterChip(selected = crop.ratio == ratio, enabled = enabled,
                    onClick = { onCrop(crop.copy(ratio = ratio, x = 0f, y = 0f)) }, label = { Text(label) })
            }
        TextButton(enabled = enabled, onClick = {
            var degrees = crop.degrees + 90
            if (degrees > 180) degrees -= 360
            onCrop(crop.copy(degrees = degrees, x = 0f, y = 0f))
        }) { Text("Rotate 90°") }
        TextButton(enabled = enabled, onClick = { onCrop(Crop()) }) { Text("Reset") }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Straighten", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = straighten, onValueChange = { angle ->
                var degrees = quarterTurn + angle
                if (degrees > 180) degrees -= 360
                if (degrees < -180) degrees += 360
                onCrop(crop.copy(degrees = degrees))
            }, valueRange = -44.9f..44.9f, enabled = enabled, modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(String.format(Locale.getDefault(), "%.1f°", straighten), Modifier.width(48.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun AdjustmentControls(
    edit: Edit,
    current: Adjustment,
    enabled: Boolean,
    pick: (Adjustment) -> Unit,
    update: (Int) -> Unit,
) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Adjustment.entries.forEach { item ->
            FilterChip(selected = current == item, enabled = enabled, onClick = { pick(item) }, label = { Text(item.label) })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(current.label, style = MaterialTheme.typography.labelMedium)
        val value = edit.values[current] ?: 0
        Slider(
            value = value.toFloat(), onValueChange = { update(it.roundToInt()) },
            valueRange = (if (current.singleDirection) 0f else -100f)..100f, enabled = enabled,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(value.toString(), Modifier.width(34.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun FilterPopup(source: Bitmap, edit: Edit, select: (String?) -> Unit) {
    val sample = remember(source) {
        val scale = minOf(1f, 300f / maxOf(source.width, source.height))
        Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1), true)
    }
    Dialog(onDismissRequest = { select(null) }) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Filters", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { select(null) }) { Icon(Icons.Default.Close, "Close filters") }
                }
                LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.heightIn(max = 440.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(PhotoFilter.entries, key = { it.name }) { filter ->
                        val bitmap by loadBitmap(sample, filter, edit) {
                            withContext(Dispatchers.Default) { render(sample, edit.copy(filter = filter.name)) }
                        }
                        Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable { select(filter.name) },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            }
                            Text(filter.label, color = if (edit.filter == filter.name) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}
