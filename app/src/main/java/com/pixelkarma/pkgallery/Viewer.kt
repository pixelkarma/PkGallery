package com.pixelkarma.pkgallery

import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    mode: ViewerMode,
    onMode: (ViewerMode) -> Unit,
    onClose: () -> Unit,
    onFavorite: (Photo) -> Unit,
    onShare: (Photo, ShareFormat) -> Unit,
    onTrash: (Photo) -> Unit,
    feedback: (String) -> Unit,
    save: (Photo, Edit, (Boolean) -> Unit) -> Unit,
) {
    var photoKey by rememberSaveable(start.key) { mutableStateOf(start.key) }
    val photo = photos.firstOrNull { it.key == photoKey } ?: start
    var draft by rememberSaveable(photo.key, stateSaver = Saver(
        save = { it?.encode().orEmpty() },
        restore = { decodeEdit(it.takeIf(String::isNotEmpty)) },
    )) { mutableStateOf<Edit?>(null) }
    var toolbar by rememberSaveable(photo.key) { mutableStateOf(false) }
    var tool by rememberSaveable(photo.key) { mutableStateOf<Tool?>(null) }
    var adjustment by remember(photo.key) { mutableStateOf(Adjustment.EXPOSURE) }
    var showFilters by remember(photo.key) { mutableStateOf(false) }
    var info by remember(photo.key) { mutableStateOf(false) }
    var sharing by remember(photo.key) { mutableStateOf(false) }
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
            title = {},
            navigationIcon = {
                if (edit == null) IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to photo grid")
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
                } else {
                    val continuous = mode == ViewerMode.CONTINUOUS
                    IconButton(
                        onClick = { onMode(if (continuous) ViewerMode.PAGED else ViewerMode.CONTINUOUS) },
                        modifier = Modifier.semantics {
                            contentDescription = if (continuous) "Vertical view. Switch to horizontal paging."
                            else "Horizontal view. Switch to vertical scrolling."
                        },
                    ) { ViewDirectionIcon(continuous) }
                    if (Build.VERSION.SDK_INT >= 30 && photo.uri.authority == MediaStore.AUTHORITY) {
                        IconButton(onClick = { onTrash(photo) }) {
                            Icon(Icons.Default.Delete, "Move to Trash")
                        }
                    }
                }
            },
        )

        if (edit == null) {
            key(start.key) {
                ViewerContent(store, photos, photo.key, mode, revision, { photoKey = it.key }, Modifier.weight(1f))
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
            val cropActive = tool == Tool.CROP && toolbar
            val shownEdit = if (cropActive) edit.copy(crop = Crop()) else edit
            val preview by key(cropActive) {
                loadBitmap(source, shownEdit) {
                    val input = source ?: throw IllegalStateException("Source is loading")
                    withContext(Dispatchers.Default) { render(input, shownEdit) }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (sourceFailed) Text("Editing preview unavailable")
                else if (preview == null) CircularProgressIndicator()
                else if (cropActive && source != null) {
                    CropPreview(preview!!, source!!, edit.crop, enabled = !saving) { crop ->
                        draft = edit.copy(crop = crop)
                    }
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
                    TextButton(onClick = { sharing = true }) { Text("Share") }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { onFavorite(photo) }) {
                    val favorite = photo.key in favorites
                    FavoriteIcon(favorite, if (favorite) "Remove from favorites" else "Add to favorites")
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
                        Tool.CROP -> TextButton(
                            onClick = { draft = edit.copy(crop = Crop()) },
                            enabled = !saving && edit.crop != Crop(),
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        ) { Text("Reset") }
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
    if (sharing) {
        AlertDialog(
            onDismissRequest = { sharing = false },
            title = { Text("Share") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { sharing = false; onShare(photo, ShareFormat.JPEG) }) {
                        Text("Share JPEG")
                    }
                    TextButton(onClick = { sharing = false; onShare(photo, ShareFormat.ORIGINAL) }) {
                        Text(if (photo.raw) "Share DNG" else "Share original")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { sharing = false }) { Text("Cancel") } },
        )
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
            dismissButton = if (edit == null && saved?.let { it != Edit() } == true) {
                { TextButton(onClick = { info = false; draft = Edit() }) { Text("Revert edits") } }
            } else null,
        )
    }
}

@Composable
private fun ViewDirectionIcon(vertical: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val stroke = 2.dp.toPx()
        val left = size.width * .16f
        val right = size.width * .84f
        val head = size.width * .19f
        val center = size.height / 2f
        rotate(if (vertical) 90f else 0f) {
            drawLine(color, Offset(left, center), Offset(right, center), stroke, StrokeCap.Round)
            drawLine(color, Offset(left, center), Offset(left + head, center - head), stroke, StrokeCap.Round)
            drawLine(color, Offset(left, center), Offset(left + head, center + head), stroke, StrokeCap.Round)
            drawLine(color, Offset(right, center), Offset(right - head, center - head), stroke, StrokeCap.Round)
            drawLine(color, Offset(right, center), Offset(right - head, center + head), stroke, StrokeCap.Round)
        }
    }
}

@Composable
private fun CropPreview(bitmap: ImageBitmap, source: Bitmap, crop: Crop, enabled: Boolean, onCrop: (Crop) -> Unit) {
    val latestCrop by rememberUpdatedState(crop)
    val latestUpdate by rememberUpdatedState(onCrop)
    val bounds = crop.geometry(source.width, source.height)
    val aspect = bounds.width / bounds.height
    BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
        val frameWidth = minOf(maxWidth, maxHeight * aspect)
        val gestures = if (enabled) Modifier.pointerInput(source.width, source.height) {
            detectTransformGestures { centroid, pan, zoom, rotation ->
                if (size.width > 0 && size.height > 0) latestUpdate(latestCrop.reframe(
                    source.width, source.height, centroid.x / size.width - .5f, centroid.y / size.height - .5f,
                    pan.x / size.width, pan.y / size.height, zoom, rotation,
                ))
            }
        } else Modifier
        Canvas(Modifier.width(frameWidth).height(frameWidth / aspect).clipToBounds().then(gestures)) {
            val frameScale = size.width / bounds.width
            withTransform({
                translate(size.width / 2 + bounds.centerX * frameScale, size.height / 2 + bounds.centerY * frameScale)
                rotate(crop.degrees, pivot = Offset.Zero)
                scale(bounds.scale * frameScale, bounds.scale * frameScale, pivot = Offset.Zero)
            }) {
                drawImage(bitmap, topLeft = Offset(-bitmap.width / 2f, -bitmap.height / 2f))
            }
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

@Composable
private fun AdjustmentControls(
    edit: Edit,
    current: Adjustment,
    enabled: Boolean,
    pick: (Adjustment) -> Unit,
    update: (Int) -> Unit,
) {
    val pager = rememberPagerState(initialPage = current.ordinal) { Adjustment.entries.size }
    val onPick by rememberUpdatedState(pick)
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { onPick(Adjustment.entries[it]) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val itemWidth = minOf(146.dp, maxWidth)
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = (maxWidth - itemWidth) / 2),
            pageSpacing = 8.dp,
            userScrollEnabled = enabled,
        ) { index ->
            val selected = index == pager.currentPage
            Surface(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(24.dp),
            ) {
                Box(Modifier.height(40.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Text(Adjustment.entries[index].label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(current.label, style = MaterialTheme.typography.labelMedium)
        val value = edit.values[current] ?: 0
        Slider(
            value = value.toFloat(), onValueChange = { update(it.roundToInt()) },
            valueRange = (if (current.singleDirection) 0f else -100f)..100f, enabled = enabled && !pager.isScrollInProgress,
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
    Dialog(onDismissRequest = { select(null) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxWidth().fillMaxHeight(.94f).padding(horizontal = 12.dp),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Filters", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { select(null) }) { Icon(Icons.Default.Close, "Close filters") }
                }
                LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.weight(1f).fillMaxWidth(),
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
