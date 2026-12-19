package com.pixelkarma.pkgallery

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings as SettingsIcon
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

open class GalleryActivity : ComponentActivity() {
    private var request by mutableStateOf<OpenRequest?>(null)
    private var requestId = 0
    private var resumeCount by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (this is ImageViewerActivity) {
            requestId = savedInstanceState?.getInt("openRequestId")?.takeIf { it > 0 } ?: 1
            request = intent.openRequest(requestId)
        }
        enableEdgeToEdge()
        val store = GalleryStore(applicationContext)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFC7E77A), onPrimary = Color(0xFF283708),
                background = Color(0xFF141513), surface = Color(0xFF191B17),
                surfaceVariant = Color(0xFF292D25), onSurfaceVariant = Color(0xFFC5CBBE),
                secondaryContainer = Color(0xFF364127), onSecondaryContainer = Color(0xFFDFE9D0),
            )) {
                Surface(Modifier.fillMaxSize()) {
                    Gallery(this, store, request, resumeCount)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("openRequestId", requestId)
    }

    override fun onResume() {
        super.onResume()
        resumeCount++
    }

    private fun receive(intent: Intent) {
        request = intent.openRequest(++requestId)
    }

    private fun Intent.openRequest(id: Int): OpenRequest {
        val image = data?.takeIf { action == Intent.ACTION_VIEW && it.scheme == "content" }
        val raw = clipData?.takeIf { image != null && it.itemCount == 1 }?.getItemAt(0)?.uri
        return OpenRequest(id, image, raw)
    }
}

class ImageViewerActivity : GalleryActivity()

private data class OpenRequest(val id: Int, val uri: Uri?, val raw: Uri?)

private enum class Access { NONE, SELECTED, FULL }

private fun Activity.photoAccess(): Access {
    fun has(permission: String) = ContextCompat.checkSelfPermission(this, permission) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT >= 33 && has(READ_MEDIA_IMAGES) -> Access.FULL
        Build.VERSION.SDK_INT >= 34 && has(READ_MEDIA_VISUAL_USER_SELECTED) -> Access.SELECTED
        Build.VERSION.SDK_INT < 33 && has(READ_EXTERNAL_STORAGE) -> Access.FULL
        else -> Access.NONE
    }
}

private fun photoPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(READ_MEDIA_IMAGES)
    else -> arrayOf(READ_EXTERNAL_STORAGE)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Gallery(activity: Activity, store: GalleryStore, request: OpenRequest?, resume: Int) {
    val context = activity
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val gridState = rememberLazyGridState()
    val tileLocations = remember { mutableMapOf<String, LayoutCoordinates>() }
    val gridLocation = remember { mutableStateOf<LayoutCoordinates?>(null) }
    var painting by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var access by remember { mutableStateOf(activity.photoAccess()) }
    var photos by remember { mutableStateOf<List<Photo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(store.favorites()) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var gridScale by rememberSaveable { mutableFloatStateOf(1f) }
    var openKey by rememberSaveable { mutableStateOf<String?>(null) }
    var external by remember { mutableStateOf<Photo?>(null) }
    var consumedRequest by rememberSaveable { mutableIntStateOf(0) }
    var viewMode by remember { mutableStateOf(store.viewerMode()) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var overlay by remember { mutableStateOf(false) }

    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = activity.photoAccess()
        revision++
    }
    val actionRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        val onApproved = pending
        pending = null
        val approved = it.resultCode == Activity.RESULT_OK
        onApproved?.invoke(approved)
        if (approved) revision++
    }
    LaunchedEffect(resume) { access = activity.photoAccess() }

    DisposableEffect(store, access) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { revision++ }
        }
        if (access != Access.NONE) context.contentResolver.registerContentObserver(store.collection, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(access, resume, revision) {
        loadFailed = false
        if (access == Access.NONE) {
            photos = emptyList()
            selected = emptySet()
            loading = false
        } else {
            delay(100)
            try {
                val library = store.library()
                photos = library
                selected = selected.intersect(library.mapTo(mutableSetOf(), Photo::key))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                photos = emptyList()
                selected = emptySet()
                loadFailed = true
            } finally {
                loading = false
            }
        }
    }
    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        val uri = request.uri
        if (uri == null) {
            openKey = null
            external = null
            selecting = false
            selected = emptySet()
            settings = false
            consumedRequest = request.id
            return@LaunchedEffect
        }
        try {
            val incoming = store.external(uri, request.raw)
            if (consumedRequest != request.id) openKey = incoming.key
            external = incoming
            consumedRequest = request.id
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            snackbar.showSnackbar("Couldn’t open this photo")
        }
    }

    fun share(items: List<Photo>, format: ShareFormat) {
        if (items.isEmpty() || overlay) return
        scope.launch {
            overlay = true
            try {
                context.startActivity(Intent.createChooser(store.share(items, format), "Share photos"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showSnackbar("Couldn’t share the selected photos")
            } finally {
                overlay = false
            }
        }
    }

    fun trash(items: List<Photo>, closeViewer: Boolean = false) {
        if (Build.VERSION.SDK_INT < 30 || items.isEmpty()) return
        try {
            val request = MediaStore.createTrashRequest(context.contentResolver, items.flatMap(Photo::originals).distinct(), true)
            pending = { approved ->
                if (approved) {
                    if (closeViewer) openKey = null
                    selected = emptySet()
                    selecting = false
                }
            }
            actionRequest.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } catch (_: Exception) {
            pending = null
            scope.launch { snackbar.showSnackbar("Android couldn’t move these photos to Trash") }
        }
    }

    val visible = if (favoritesOnly) photos.filter { it.key in favorites } else photos
    val requested = openKey
    val viewerFavorites = remember(requested, favoritesOnly) { favorites.takeIf { favoritesOnly } }
    val current = requested?.let { key ->
        val incoming = external?.takeIf { it.key == key }
        val listed = photos.find { it.key == key || it.companion?.key == key }
        if (listed != null && listed.companion == null && incoming?.companion != null) {
            listed.withCompanion(incoming.companion)
        } else listed ?: incoming
    }
    val viewerLibrary = photos.filter {
        it.key != current?.companion?.key && (viewerFavorites == null || it.key in viewerFavorites)
    }
    val viewerPhotos = when {
        current == null -> viewerLibrary
        viewerLibrary.none { it.key == current.key } -> listOf(current) + viewerLibrary
        else -> viewerLibrary.map { if (it.key == current.key) current else it }
    }
    val onClose: () -> Unit = { openKey = null }
    BackHandler(enabled = current == null && selecting) {
        selecting = false
        selected = emptySet()
    }

    Box(Modifier.fillMaxSize()) {
        if (current != null) {
            PhotoViewer(
                store = store, photos = viewerPhotos, start = current, favorites = favorites, revision = revision,
                mode = viewMode, onMode = {
                    viewMode = it
                    store.setViewerMode(it)
                },
                onClose = onClose, onFavorite = { photo ->
                    favorites = if (photo.key in favorites) favorites - photo.key else favorites + photo.key
                    store.setFavorites(favorites)
                },
                onShare = { photo, format -> share(listOf(photo), format) },
                onTrash = { trash(listOf(it), closeViewer = true) },
                feedback = { scope.launch { snackbar.showSnackbar(it) } },
                save = { photo, edit, preview, done ->
                    fun startSave(allowRequest: Boolean) {
                        scope.launch {
                            try {
                                val savedPreview = store.save(photo, edit, preview)
                                revision++
                                done(true, savedPreview)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (err: Exception) {
                                val sender = when {
                                    !allowRequest || !photo.raw || photo.uri.authority != MediaStore.AUTHORITY -> null
                                    Build.VERSION.SDK_INT >= 30 && err is SecurityException ->
                                        runCatching { MediaStore.createWriteRequest(context.contentResolver, listOf(photo.uri)).intentSender }.getOrNull()
                                    err is RecoverableSecurityException -> err.userAction.actionIntent.intentSender
                                    else -> null
                                }
                                if (sender != null) {
                                    pending = { approved -> if (approved) startSave(false) else done(false, null) }
                                    runCatching { actionRequest.launch(IntentSenderRequest.Builder(sender).build()) }
                                        .onFailure {
                                            pending = null
                                            done(false, null)
                                            snackbar.showSnackbar("Couldn’t request permission to save")
                                        }
                                } else {
                                    done(false, null)
                                    snackbar.showSnackbar("Couldn’t save this photo")
                                }
                            }
                        }
                    }
                    startSave(true)
                },
            )
        } else Scaffold(
            topBar = {
                val toolbarShade = Color.Black.copy(alpha = .70f)
                Column(Modifier.fillMaxWidth().background(toolbarShade)) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent,
                        ),
                        title = { if (selecting) Text("${selected.size} selected") },
                        navigationIcon = {
                            if (!selecting) IconButton(onClick = { settings = true }) {
                                Icon(Icons.Default.SettingsIcon, "Settings")
                            }
                        },
                        actions = {
                            if (selecting) {
                                if (Build.VERSION.SDK_INT >= 30) IconButton(
                                    onClick = { trash(photos.filter { it.key in selected }) },
                                    enabled = selected.isNotEmpty(),
                                ) { Icon(Icons.Default.Delete, "Move selected photos to Trash") }
                                IconButton(onClick = { selecting = false; selected = emptySet() }) {
                                    Icon(Icons.Default.Close, contentDescription = "Exit selection")
                                }
                            } else {
                                IconButton(onClick = { favoritesOnly = !favoritesOnly }) {
                                    FavoriteIcon(favoritesOnly, if (favoritesOnly) "Show all photos" else "Show favorites")
                                }
                                TextButton(onClick = { selecting = true }, enabled = visible.isNotEmpty()) { Text("Select") }
                            }
                        },
                    )
                    if (access == Access.SELECTED) {
                        TextButton(
                            onClick = { permissionRequest.launch(photoPermissions()) },
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) { Text("Change photo access") }
                    }
                }
            },
            bottomBar = {
                if (selecting) {
                    // Keep photo positions stable between the two taps of a selection stroke.
                    BottomAppBar(
                        containerColor = if (selected.isEmpty()) Color.Transparent else BottomAppBarDefaults.containerColor,
                    ) {
                        if (selected.isNotEmpty()) {
                            TextButton(onClick = { share(photos.filter { it.key in selected }, ShareFormat.AUTO) },
                                enabled = !overlay) {
                                Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }
                        }
                    }
                }
            },
        ) { padding ->
            val showGrid = access != Access.NONE && !loading && !loadFailed && visible.isNotEmpty()
            val layoutDirection = LocalLayoutDirection.current
            val toolbarHeight = with(LocalDensity.current) { padding.calculateTopPadding().toPx() }
            Column(
                Modifier.fillMaxSize().padding(
                    start = padding.calculateStartPadding(layoutDirection),
                    top = if (showGrid) 0.dp else padding.calculateTopPadding(),
                    end = padding.calculateEndPadding(layoutDirection),
                    bottom = padding.calculateBottomPadding(),
                ),
            ) {
                when {
                    access == Access.NONE -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Allow photo access to open your gallery", textAlign = TextAlign.Center,
                                    style = MaterialTheme.typography.titleMedium)
                                Button(onClick = { permissionRequest.launch(photoPermissions()) }) { Text("Allow access") }
                                TextButton(onClick = {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null)))
                                }) { Text("Open settings") }
                            }
                        }
                    }
                    loading -> GalleryMessage("Loading photos")
                    loadFailed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = { revision++ }) { Text("Couldn’t load photos · Retry") }
                    }
                    visible.isEmpty() -> GalleryMessage(if (favoritesOnly) "No favorites" else "No photos")
                    else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                        val density = LocalDensity.current
                        val spacing = with(density) { 2.dp.roundToPx() }
                        val gridWidth = (with(density) { maxWidth.roundToPx() } - 2 * spacing).coerceAtLeast(1)
                        fun columns(scale: Float): Int = galleryColumnCount(
                            gridWidth, spacing, with(density) { (105 * scale).dp.roundToPx() }.coerceAtLeast(1),
                        )
                        fun rowHeight(columns: Int): Int = ((gridWidth - spacing * (columns - 1)) / columns).coerceAtLeast(1)
                        var anchor by remember { mutableStateOf<GridZoomAnchor?>(null) }
                        val rowDirection = if (layoutDirection == LayoutDirection.Ltr) LayoutDirection.Rtl else LayoutDirection.Ltr

                        // Reverse the scan direction within each row as well as reversing the rows.
                        CompositionLocalProvider(LocalLayoutDirection provides rowDirection) {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(columns(gridScale)),
                                state = gridState,
                                userScrollEnabled = !painting,
                                reverseLayout = true,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom),
                                contentPadding = PaddingValues(
                                    start = 2.dp, top = padding.calculateTopPadding() + 2.dp, end = 2.dp, bottom = 48.dp,
                                ),
                                modifier = Modifier.fillMaxSize()
                                    .onGloballyPositioned { gridLocation.value = it }
                                    .paintPhotoSelection(
                                        enabled = selecting,
                                        photosUnder = { from, to ->
                                            gridLocation.value?.let { photosAlongStroke(it, tileLocations, toolbarHeight, from, to) }
                                                .orEmpty()
                                        },
                                        onPaint = { if (!selected.containsAll(it)) selected = selected + it },
                                        onPainting = { painting = it },
                                    )
                                    .gridPinch { zoom, started ->
                                        if (!painting) {
                                            val oldColumns = columns(gridScale)
                                            if (started) {
                                                val index = gridState.firstVisibleItemIndex
                                                val key = visible.getOrNull(index)?.key
                                                val rowHeight = gridState.layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == key }?.size?.height ?: rowHeight(oldColumns)
                                                anchor = GridZoomAnchor(key, index, gridState.firstVisibleItemScrollOffset /
                                                    rowHeight.coerceAtLeast(1).toFloat())
                                            }
                                            val nextScale = (gridScale * zoom).coerceIn(.55f, 2.7f)
                                            val newColumns = columns(nextScale)
                                            if (newColumns != oldColumns) anchor?.let { position ->
                                                val index = visible.indexOfFirst { it.key == position.key }.takeIf { it >= 0 }
                                                    ?: position.index.coerceAtMost(visible.lastIndex)
                                                gridState.requestScrollToItem(galleryRowStart(index, newColumns),
                                                    (position.rowOffset * rowHeight(newColumns)).roundToInt())
                                            }
                                            gridScale = nextScale
                                        }
                                    },
                            ) {
                                items(visible, key = Photo::key) { photo ->
                                    val thumbnailSize = if (gridScale > 1.8f) 576 else 360
                                    val thumbnail by loadBitmap(photo, revision, thumbnailSize) {
                                        store.thumbnail(photo, thumbnailSize)
                                    }
                                    val checked = photo.key in selected
                                    if (selecting) DisposableEffect(photo.key) {
                                        onDispose { tileLocations.remove(photo.key) }
                                    }
                                    val locateTile = if (selecting) Modifier.onGloballyPositioned {
                                        tileLocations[photo.key] = it
                                    } else Modifier
                                    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                                        Box(
                                            Modifier.aspectRatio(1f).then(locateTile).clip(RoundedCornerShape(2.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                                .combinedClickable(
                                                    role = if (selecting) Role.Checkbox else Role.Button,
                                                    onClickLabel = if (checked) "Deselect" else if (selecting) "Select" else "Open photo",
                                                    onLongClickLabel = "Select photo",
                                                    onLongClick = {
                                                        selecting = true
                                                        selected = selected + photo.key
                                                    },
                                                ) {
                                                    if (selecting) selected = if (checked) selected - photo.key else selected + photo.key
                                                    else openKey = photo.key
                                                },
                                        ) {
                                            thumbnail.bitmap?.let {
                                                Image(it, photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                            }
                                            if (selecting) {
                                                if (checked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .28f)))
                                                Checkbox(checked = checked, onCheckedChange = null,
                                                    Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color.Black.copy(alpha = .55f), RoundedCornerShape(4.dp)))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (settings && current == null) {
            GallerySettings(store, onDismiss = { settings = false },
                feedback = { scope.launch { snackbar.showSnackbar(it) } })
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 56.dp))
    }
}

@Composable
private fun GalleryMessage(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private data class GridZoomAnchor(val key: String?, val index: Int, val rowOffset: Float)

@Composable
private fun Modifier.gridPinch(onZoom: (scale: Float, started: Boolean) -> Unit): Modifier {
    val updateZoom by rememberUpdatedState(onZoom)
    return pointerInput(Unit) {
        awaitEachGesture {
            var pinching = false
            do {
                val event = awaitPointerEvent()
                val hasTwoFingers = event.changes.count { it.pressed } >= 2
                if (hasTwoFingers) {
                    updateZoom(event.calculateZoom(), !pinching)
                    event.changes.forEach { it.consume() }
                }
                pinching = hasTwoFingers
            } while (event.changes.any { it.pressed })
        }
    }
}
