package com.pixelkarma.pkgallery

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class ViewerMode { PAGED, CONTINUOUS }

internal class SavedPhotoPreview(private val key: String, bitmap: Bitmap) {
    private var pending: BitmapPreview.Ready? = BitmapPreview.Ready(bitmap.asImageBitmap())

    fun peek(photo: Photo): BitmapPreview.Ready? = pending.takeIf { photo.key == key }

    // Once the viewer owns the bitmap, later loads follow the usual media refresh path.
    fun take(photo: Photo): Bitmap? = peek(photo)?.image?.asAndroidBitmap()?.also { pending = null }
}

@Composable
private fun loadViewerPreview(
    store: GalleryStore, photo: Photo, revision: Int, size: Int, savedPreview: SavedPhotoPreview?,
): State<BitmapPreview> =
    loadBitmap(photo, revision, initial = savedPreview?.peek(photo) ?: BitmapPreview.Loading) {
        savedPreview?.take(photo) ?: store.display(photo, size)
    }

@Composable
internal fun FavoriteIcon(favorite: Boolean, description: String) {
    Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, description,
        tint = if (favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun ViewerContent(
    store: GalleryStore,
    photos: List<Photo>,
    activeKey: String,
    mode: ViewerMode,
    revision: Int,
    savedPreview: SavedPhotoPreview?,
    onPhotoChanged: (Photo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentPhotos by rememberUpdatedState(photos)
    val reportPhoto by rememberUpdatedState(onPhotoChanged)
    key(mode) {
        val initialPage = remember { photos.indexOfFirst { it.key == activeKey }.coerceAtLeast(0) }
        if (mode == ViewerMode.PAGED) {
            var zoomedKey by remember { mutableStateOf<String?>(null) }
            val pager = rememberPagerState(initialPage) { currentPhotos.size }
            LaunchedEffect(pager, photos) {
                snapshotFlow { pager.settledPage }.collect { index ->
                    currentPhotos.getOrNull(index)?.let { photo ->
                        if (zoomedKey != photo.key) zoomedKey = null
                        reportPhoto(photo)
                    }
                }
            }
            HorizontalPager(
                state = pager, key = { photos[it].key }, userScrollEnabled = zoomedKey == null,
                modifier = modifier.fillMaxWidth(),
            ) { page ->
                val photo = photos[page]
                val preview by loadViewerPreview(store, photo, revision, 2304, savedPreview)
                ZoomablePhoto(preview.bitmap, photo.name, Modifier.fillMaxSize(), loading = preview == BitmapPreview.Loading) {
                    if (it && page == pager.currentPage) zoomedKey = photo.key
                    else if (!it && zoomedKey == photo.key) zoomedKey = null
                }
            }
        } else {
            ContinuousPhotos(
                store = store, photos = photos, initialPage = initialPage, revision = revision, savedPreview = savedPreview,
                onCentered = { reportPhoto(it) },
                modifier = modifier.fillMaxWidth(),
            )
        }
    }
}

internal object ViewportCenter : SnapPosition {
    override fun position(
        layoutSize: Int, itemSize: Int, beforeContentPadding: Int, afterContentPadding: Int,
        itemIndex: Int, itemCount: Int,
    ): Int = centeredItemOffset(layoutSize, itemSize, beforeContentPadding)
}

internal fun centeredItemOffset(viewportSize: Int, itemSize: Int, beforePadding: Int): Int =
    (viewportSize - itemSize) / 2 - beforePadding

internal fun fittedPhotoSize(viewportWidth: Int, viewportHeight: Int, ratio: Float): IntSize {
    if (viewportWidth <= 0 || viewportHeight <= 0) return IntSize.Zero
    val width = minOf(viewportWidth.toFloat(), viewportHeight * ratio)
    return IntSize(
        width.roundToInt().coerceIn(1, viewportWidth),
        (width / ratio).roundToInt().coerceIn(1, viewportHeight),
    )
}

private fun LazyListLayoutInfo.distanceToCenter(item: LazyListItemInfo): Int =
    item.offset - centeredItemOffset(viewportSize.height, item.size, beforeContentPadding)

private data class CenteredPhoto(val key: String, val distance: Int)

@Composable
private fun ContinuousPhotos(
    store: GalleryStore,
    photos: List<Photo>,
    initialPage: Int,
    revision: Int,
    savedPreview: SavedPhotoPreview?,
    onCentered: (Photo) -> Unit,
    modifier: Modifier,
) {
    val list = rememberLazyListState(initialPage)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val view = LocalView.current
    val currentPhotos by rememberUpdatedState(photos)
    val reportCenter by rememberUpdatedState(onCentered)
    var dragged by remember(list) { mutableStateOf(false) }
    val center by remember(list) {
        derivedStateOf {
            val layout = list.layoutInfo
            layout.visibleItemsInfo.minByOrNull { abs(layout.distanceToCenter(it)) }?.let {
                CenteredPhoto(it.key as String, layout.distanceToCenter(it))
            }
        }
    }

    val centeredKey by remember(list) {
        derivedStateOf(structuralEqualityPolicy()) { center?.key }
    }

    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true }
    }
    LaunchedEffect(list) {
        val initialKey = currentPhotos.getOrNull(initialPage)?.key
        if (initialKey != null) {
            val distance = snapshotFlow {
                val layout = list.layoutInfo
                layout.visibleItemsInfo.firstOrNull { it.key == initialKey }
                    ?.let { layout.distanceToCenter(it) }
            }.filterNotNull().first()
            list.scrollBy(distance.toFloat())
        }
        var lastSettledKey = center?.key
        snapshotFlow { if (!list.isScrollInProgress) center else null }
            .filterNotNull().collect { selected ->
                // Image dimensions can change when a preview finishes loading.
                if (abs(selected.distance) > 1) {
                    if (abs(list.scrollBy(selected.distance.toFloat())) >= 1f) return@collect
                }
                if (dragged && lastSettledKey != null && lastSettledKey != selected.key) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                dragged = false
                lastSettledKey = selected.key
            }
    }
    LaunchedEffect(list) {
        snapshotFlow { centeredKey }.filterNotNull().collect { key ->
            currentPhotos.firstOrNull { it.key == key }?.let(reportCenter)
        }
    }

    BoxWithConstraints(modifier) {
        val first = photos.firstOrNull()
        val last = photos.lastOrNull()
        val viewport = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        var firstHeight by remember(first?.key, viewport) { mutableIntStateOf(0) }
        var lastHeight by remember(last?.key, viewport) { mutableIntStateOf(0) }
        val gap = with(density) { 10.toDp() }
        val line = with(density) { 1.toDp() }
        val top = with(density) {
            val height = firstHeight.takeIf { it > 0 }
                ?: fittedPhotoSize(viewport.width, viewport.height, first?.aspectRatio ?: 1f).height
            ((viewport.height - height) / 2).toDp()
        }
        val bottom = with(density) {
            val height = lastHeight.takeIf { it > 0 }
                ?: fittedPhotoSize(viewport.width, viewport.height, last?.aspectRatio ?: 1f).height
            ((viewport.height - height) / 2).toDp()
        }
        val primary = MaterialTheme.colorScheme.primary
        val border = MaterialTheme.colorScheme.onSurface.copy(alpha = .65f)

        LazyColumn(
            Modifier.fillMaxSize(), state = list,
            flingBehavior = rememberSnapFlingBehavior(list, ViewportCenter),
            contentPadding = PaddingValues(top = top.coerceAtLeast(0.dp), bottom = bottom.coerceAtLeast(0.dp)),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            itemsIndexed(photos, key = { _, photo -> photo.key }) { index, photo ->
                val preview by loadViewerPreview(store, photo, revision, 1800, savedPreview)
                val bitmap = preview.bitmap
                val ratio = bitmap?.let { it.width.toFloat() / it.height } ?: photo.aspectRatio
                val fitted = fittedPhotoSize(viewport.width, viewport.height, ratio)
                val photoBounds = with(density) { Modifier.size(fitted.width.toDp(), fitted.height.toDp()) }
                    .onSizeChanged {
                        if (index == 0) firstHeight = it.height
                        if (index == photos.lastIndex) lastHeight = it.height
                    }
                val isCentered = centeredKey == photo.key
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ZoomablePhoto(
                        bitmap, photo.name, photoBounds
                            .border(line, if (isCentered) primary else border)
                            .clickable(enabled = !isCentered, onClickLabel = "Center photo", role = Role.Button) {
                                scope.launch {
                                    val layout = list.layoutInfo
                                    val item = layout.visibleItemsInfo.firstOrNull { it.key == photo.key } ?: return@launch
                                    list.animateScrollBy(layout.distanceToCenter(item).toFloat())
                                }
                            },
                        verticalScrollPriority = true,
                        loading = preview == BitmapPreview.Loading,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ZoomablePhoto(
    bitmap: ImageBitmap?,
    label: String,
    modifier: Modifier,
    verticalScrollPriority: Boolean = false,
    loading: Boolean = false,
    onZoomed: (Boolean) -> Unit = {},
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val sendZoom by rememberUpdatedState(onZoomed)
    val currentBitmap by rememberUpdatedState(bitmap)
    val state = rememberTransformableState { zoom, pan, _ ->
        val image = currentBitmap ?: return@rememberTransformableState
        if (viewport.width == 0 || viewport.height == 0) return@rememberTransformableState
        val wasZoomed = scale > 1f
        val newScale = pinchScale(scale, zoom, maximum = 7f)
        val previousOffset = offset.fitInside(viewport, image, scale)
        offset = (previousOffset * (newScale / scale) + pan).fitInside(viewport, image, newScale)
        scale = newScale
        if (wasZoomed != (scale > 1f)) sendZoom(scale > 1f)
    }
    DisposableEffect(Unit) { onDispose { if (scale > 1f) sendZoom(false) } }
    Box(modifier.clipToBounds().onSizeChanged { viewport = it }
        .transformable(
            state = state,
            canPan = { drag -> scale > 1f && (!verticalScrollPriority || abs(drag.x) > abs(drag.y)) },
            enabled = bitmap != null,
        ),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap == null) {
            if (loading) CircularProgressIndicator()
            else Text("Preview unavailable", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Image(bitmap, label, Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                val visibleOffset = offset.fitInside(viewport, bitmap, scale)
                translationX = visibleOffset.x
                translationY = visibleOffset.y
            }, contentScale = ContentScale.Fit)
        }
    }
}

private fun Offset.fitInside(viewport: IntSize, image: ImageBitmap, scale: Float): Offset {
    val fit = min(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
    val maxX = ((image.width * fit * scale - viewport.width) / 2f).coerceAtLeast(0f)
    val maxY = ((image.height * fit * scale - viewport.height) / 2f).coerceAtLeast(0f)
    return Offset(x.coerceIn(-maxX, maxX), y.coerceIn(-maxY, maxY))
}
