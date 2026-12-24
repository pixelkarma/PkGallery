package com.pixelkarma.pkgallery

import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal sealed interface BitmapPreview {
    data object Loading : BitmapPreview
    data object Failed : BitmapPreview
    data class Ready(val image: ImageBitmap, val renderedEdit: Edit? = null) : BitmapPreview

    val bitmap: ImageBitmap? get() = (this as? Ready)?.image
}

@Composable
internal fun loadBitmap(
    vararg keys: Any?,
    initial: BitmapPreview = BitmapPreview.Loading,
    renderedEdit: Edit? = null,
    load: suspend () -> Bitmap,
): State<BitmapPreview> =
    produceState(initial, *keys) {
        if (value == BitmapPreview.Failed) value = BitmapPreview.Loading
        try {
            value = BitmapPreview.Ready(load().asImageBitmap(), renderedEdit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            value = BitmapPreview.Failed
        }
    }

private enum class Tool(val label: String) { FILTERS("Filters"), CROP("Crop"), COLOR("Color") }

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
    save: (Photo, Edit, Bitmap?, (Boolean, Bitmap?) -> Unit) -> Unit,
) {
    var photoKey by rememberSaveable(start.key) { mutableStateOf(start.key) }
    val photo = photos.firstOrNull { it.key == photoKey } ?: start
    var draft by rememberSaveable(photo.key, stateSaver = Saver(
        save = { it?.encode().orEmpty() },
        restore = { decodeEdit(it.takeIf(String::isNotEmpty)) },
    )) { mutableStateOf<Edit?>(null) }
    var tool by rememberSaveable(photo.key) { mutableStateOf(Tool.COLOR) }
    var confirmExit by rememberSaveable(photo.key) { mutableStateOf(false) }
    var adjustment by remember(photo.key) { mutableStateOf(Adjustment.EXPOSURE) }
    var showFilters by remember(photo.key) { mutableStateOf(false) }
    var info by remember(photo.key) { mutableStateOf(false) }
    var sharing by remember(photo.key) { mutableStateOf(false) }
    var saving by remember(photo.key) { mutableStateOf(false) }
    var savedPreview by remember { mutableStateOf<SavedPhotoPreview?>(null) }

    val photoEdits by key(photo.key) {
        produceState<PhotoEdits?>(null, photo, revision) { value = store.photoEdits(photo) }
    }
    val saved = photoEdits?.current
    val reset = photoEdits?.reset
    val edit = draft
    var sourceFailed by remember(photo.key, edit?.rawSource) { mutableStateOf(false) }
    val source = if (edit == null) null else key(photo.key, edit.rawSource) {
        val input by produceState<Bitmap?>(null, photo) {
            try {
                value = store.editSource(photo, 1500, edit.rawSource)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                sourceFailed = true
                feedback("Couldn’t load this photo for editing")
            }
        }
        input
    }
    val cropActive = edit != null && tool == Tool.CROP
    var cropMode by rememberSaveable(photo.key, cropActive) { mutableStateOf(CropMode.NORMAL) }
    var band by rememberSaveable(cropMode, stateSaver = Saver<SliceBand, FloatArray>(
        save = { floatArrayOf(it.start, it.end) }, restore = { SliceBand(it[0], it[1]) },
    )) { mutableStateOf(SliceBand()) }
    val slicing = cropActive && cropMode != CropMode.NORMAL
    val shownEdit = if (cropActive && !slicing) edit?.copy(crop = Crop()) else edit
    val preview = if (source == null || shownEdit == null) BitmapPreview.Loading else key(cropActive, slicing, shownEdit.slices) {
        val state by loadBitmap(source, shownEdit, renderedEdit = shownEdit) {
            withContext(Dispatchers.Default) { render(source, shownEdit) }
        }
        state
    }
    fun openEditor(initial: Edit) {
        tool = Tool.COLOR
        adjustment = Adjustment.EXPOSURE
        draft = initial
    }

    fun leaveEditor() {
        confirmExit = false
        showFilters = false
        draft = null
    }

    fun requestEditorExit() {
        if (saving) return
        val initial = saved ?: return
        if (edit == initial) leaveEditor() else confirmExit = true
    }

    fun saveAndLeaveEditor() {
        val toSave = draft ?: return
        if (saving) return
        confirmExit = false
        saving = true
        val reusable = (preview as? BitmapPreview.Ready)?.takeIf { it.renderedEdit == toSave }
        save(photo, toSave, reusable?.image?.asAndroidBitmap()) { successful, rendered ->
            saving = false
            if (successful) {
                savedPreview = rendered?.let { SavedPhotoPreview(photo.key, it) }
                leaveEditor()
            }
        }
    }

    BackHandler {
        when {
            showFilters -> showFilters = false
            slicing -> cropMode = CropMode.NORMAL
            edit == null -> onClose()
            else -> requestEditorExit()
        }
    }

    val viewerInsets = WindowInsets.safeDrawing
    val contentInsets = if (edit == null) viewerInsets else {
        viewerInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    }
    Box(Modifier.fillMaxSize().background(Color(0xFF0D0E0C))) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(contentInsets)) {
            if (edit == null) {
                CenterAlignedTopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    title = {},
                    navigationIcon = {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to photo grid")
                        }
                    },
                    actions = {
                        IconButton(onClick = { onFavorite(photo) }) {
                            val favorite = photo.key in favorites
                            FavoriteIcon(favorite, if (favorite) "Remove from favorites" else "Add to favorites")
                        }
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
                    },
                )
            }

            if (edit == null) {
                key(start.key) {
                    ViewerContent(store, photos, photo.key, mode, revision, savedPreview,
                        { photoKey = it.key }, Modifier.weight(1f))
                }
            } else {
                val editingPreview = preview.bitmap
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (sourceFailed || preview == BitmapPreview.Failed) Text("Editing preview unavailable")
                    else if (editingPreview == null) CircularProgressIndicator()
                    else if (cropActive && source != null) {
                        Box(
                            Modifier.fillMaxSize()
                                .windowInsetsPadding(viewerInsets.only(WindowInsetsSides.Top))
                                .padding(top = if (photo.raw) 36.dp else 0.dp),
                        ) {
                            if (slicing) {
                                SlicePreview(editingPreview, cropMode == CropMode.HORIZONTAL, band, !saving) {
                                    band = it
                                }
                            } else CropPreview(editingPreview, edit.crop, enabled = !saving) { crop ->
                                draft = edit.copy(crop = crop)
                            }
                        }
                    } else {
                        ZoomablePhoto(editingPreview, photo.name, Modifier.fillMaxSize())
                    }
                    if (photo.raw && reset != null && edit != reset) {
                        Button(
                            onClick = { draft = reset },
                            enabled = !saving,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Black.copy(alpha = 0.65f),
                                contentColor = Color.White,
                            ),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 4.dp),
                            modifier = Modifier.align(Alignment.TopEnd)
                                .windowInsetsPadding(viewerInsets.only(WindowInsetsSides.Top))
                                .padding(12.dp),
                        ) { Text(if (reset.rawSource) "Reset to RAW" else "Reset") }
                    }
                }
            }

            if (edit == null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { sharing = true }) { Text("Share") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { info = true }) { Text("Info") }
                    val initial = saved
                    TextButton(enabled = initial != null, onClick = { initial?.let(::openEditor) }) { Text("Adjust") }
                }
            }

            AnimatedVisibility(
                visible = edit != null, enter = slideInVertically { it }, exit = slideOutVertically { it },
            ) {
                if (edit != null) Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 12.dp)) {
                        when (tool) {
                            Tool.CROP -> {
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                    CropMode.entries.forEachIndexed { index, mode ->
                                        SegmentedButton(
                                            selected = cropMode == mode,
                                            onClick = { cropMode = mode },
                                            enabled = !saving,
                                            shape = SegmentedButtonDefaults.itemShape(index, CropMode.entries.size),
                                            icon = {},
                                        ) { Text(mode.label) }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                    TextButton(
                                        onClick = {
                                            cropMode = CropMode.NORMAL
                                            draft = edit.copy(crop = Crop(), slices = emptyList())
                                        },
                                        enabled = !saving && (edit.crop != Crop() || edit.slices.isNotEmpty() || slicing),
                                    ) { Text("Reset crop") }
                                    if (slicing) {
                                        val horizontal = cropMode == CropMode.HORIZONTAL
                                        val image = preview.bitmap
                                        val canSlice = image != null && (if (horizontal) image.height else image.width) > 1
                                        FilledTonalButton(
                                            enabled = !saving && canSlice,
                                            onClick = {
                                                val slice = Slice(edit.crop, horizontal, band.start, band.end)
                                                draft = edit.copy(crop = Crop(), slices = edit.slices + slice)
                                                cropMode = CropMode.NORMAL
                                            },
                                        ) { Text("Slice") }
                                    } else if (edit.slices.isNotEmpty()) {
                                        TextButton(
                                            enabled = !saving,
                                            onClick = {
                                                draft = if (edit.crop != Crop()) edit.copy(crop = Crop())
                                                else edit.copy(
                                                    crop = edit.slices.last().crop,
                                                    slices = edit.slices.dropLast(1),
                                                )
                                            },
                                        ) { Text(if (edit.crop != Crop()) "Undo crop" else "Undo slice") }
                                    }
                                }
                            }
                            Tool.COLOR -> AdjustmentControls(edit, adjustment, !saving, { adjustment = it }) {
                                draft = edit.with(adjustment, it)
                            }
                            Tool.FILTERS -> Unit
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                            Tool.entries.forEach { item ->
                                FilterChip(
                                    selected = tool == item,
                                    enabled = !saving,
                                    onClick = { tool = item; if (item == Tool.FILTERS) showFilters = true },
                                    label = { Text(item.label) },
                                )
                            }
                            if (slicing) {
                                TextButton(onClick = { cropMode = CropMode.NORMAL }) { Text("Cancel") }
                            } else Button(enabled = !saving && saved != null, onClick = ::requestEditorExit) {
                                if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Text("Done")
                            }
                        }
                    }
                }
            }
        }
        if (source != null && edit != null) {
            FilterPanel(showFilters, source, edit) { filter ->
                if (filter != null) draft = edit.copy(filter = filter)
                showFilters = false
            }
        }
    }
    if (confirmExit && edit != null) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("Save changes?") },
            confirmButton = { TextButton(onClick = ::saveAndLeaveEditor) { Text("Save") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmExit = false }) { Text("Cancel") }
                    TextButton(onClick = ::leaveEditor) { Text("Don’t save") }
                }
            },
        )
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
            dismissButton = if (edit == null && saved != null && reset != null && saved != reset) {
                { TextButton(onClick = { info = false; openEditor(reset) }) { Text("Revert edits") } }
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
private fun AdjustmentControls(
    edit: Edit,
    current: Adjustment,
    enabled: Boolean,
    pick: (Adjustment) -> Unit,
    update: (Int) -> Unit,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = current.ordinal)
    val scope = rememberCoroutineScope()
    val onPick by rememberUpdatedState(pick)
    val centeredIndex by remember(list) {
        derivedStateOf(structuralEqualityPolicy()) {
            val layout = list.layoutInfo
            layout.visibleItemsInfo.minByOrNull { item ->
                abs(item.offset - centeredItemOffset(layout.viewportSize.width, item.size, layout.beforeContentPadding))
            }?.index
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        val style = MaterialTheme.typography.labelLarge
        val horizontalPadding = 12.dp
        val viewportWidth = with(density) { maxWidth.roundToPx() }
        val labelWidths = remember(textMeasurer, style, density, viewportWidth) {
            val padding = with(density) { horizontalPadding.roundToPx() } * 2
            Adjustment.entries.map { item ->
                val textWidth = textMeasurer.measure(item.label, style = style, maxLines = 1, softWrap = false).size.width
                (textWidth + padding).coerceAtMost(viewportWidth)
            }
        }
        val startPadding = (viewportWidth - labelWidths.first()) / 2
        val endPadding = (viewportWidth - labelWidths.last()) / 2
        fun offsetFor(index: Int): Int = -centeredItemOffset(viewportWidth, labelWidths[index], startPadding)

        LaunchedEffect(list, labelWidths, viewportWidth) {
            list.scrollToItem(current.ordinal, offsetFor(current.ordinal))
            snapshotFlow { centeredIndex }.filterNotNull().collect { onPick(Adjustment.entries[it]) }
        }
        LazyRow(
            state = list,
            contentPadding = with(density) { PaddingValues(start = startPadding.toDp(), end = endPadding.toDp()) },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            flingBehavior = rememberSnapFlingBehavior(list, ViewportCenter),
            userScrollEnabled = enabled,
        ) {
            items(Adjustment.entries, key = { it.name }) { item ->
                val active = item.ordinal == (centeredIndex ?: current.ordinal)
                Surface(
                    modifier = Modifier.widthIn(max = maxWidth).padding(vertical = 6.dp),
                    color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Box(
                        Modifier.height(40.dp)
                            .semantics { selected = active }
                            .clickable(enabled = enabled, role = Role.Button) {
                                scope.launch { list.animateScrollToItem(item.ordinal, offsetFor(item.ordinal)) }
                            }
                            .padding(horizontal = horizontalPadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(item.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                            color = if (active) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant, style = style)
                    }
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(current.label, style = MaterialTheme.typography.labelMedium)
        val value = edit.values[current] ?: 0
        Slider(
            value = value.toFloat(), onValueChange = { update(it.roundToInt()) },
            valueRange = (if (current.singleDirection) 0f else -100f)..100f, enabled = enabled && !list.isScrollInProgress,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(value.toString(), Modifier.width(34.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun FilterPanel(visible: Boolean, source: Bitmap, edit: Edit, select: (String?) -> Unit) {
    val close by rememberUpdatedState { select(null) }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.fillMaxSize(),
        enter = slideInHorizontally { it },
        exit = slideOutHorizontally { it },
    ) {
        val sample = remember(source) {
            val scale = minOf(1f, 300f / maxOf(source.width, source.height))
            Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1), true)
        }
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                .semantics { paneTitle = "Filters" }
                .pointerInput(Unit) {
                    var distance = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { distance = 0f },
                        onDragEnd = { if (distance >= 72.dp.toPx()) close() },
                    ) { _, amount -> distance += amount }
                }
                .safeDrawingPadding(),
        ) {
            TextButton(onClick = close, modifier = Modifier.padding(horizontal = 8.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back from Filters")
                Spacer(Modifier.width(8.dp))
                Text("Filters", style = MaterialTheme.typography.titleMedium)
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(PhotoFilter.entries, key = { it.name }) { filter ->
                    val preview by loadBitmap(sample, filter, edit) {
                        withContext(Dispatchers.Default) { render(sample, edit.copy(filter = filter.name)) }
                    }
                    val selected = edit.filter == filter.name
                    val shape = RoundedCornerShape(8.dp)
                    val outline = if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                        else Modifier
                    Column(Modifier.clip(shape).then(outline).selectable(
                        selected = selected, enabled = visible, role = Role.RadioButton, onClick = { select(filter.name) },
                    ),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)) {
                            preview.bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        }
                        Text(filter.label, color = if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
