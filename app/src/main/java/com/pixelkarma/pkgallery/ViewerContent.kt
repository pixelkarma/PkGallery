package com.pixelkarma.pkgallery

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.min

internal enum class ViewerMode { PAGED, CONTINUOUS }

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
    onPhotoChanged: (Photo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentPhotos by rememberUpdatedState(photos)
    val reportPhoto by rememberUpdatedState(onPhotoChanged)
    key(mode) {
        val initialPage = remember { photos.indexOfFirst { it.key == activeKey }.coerceAtLeast(0) }
        var zoomedKey by remember { mutableStateOf<String?>(null) }

        fun report(index: Int) {
            currentPhotos.getOrNull(index)?.let { photo ->
                if (zoomedKey != photo.key) zoomedKey = null
                reportPhoto(photo)
            }
        }
        if (mode == ViewerMode.PAGED) {
            val pager = rememberPagerState(initialPage) { currentPhotos.size }
            LaunchedEffect(pager, photos) {
                snapshotFlow { pager.settledPage }.collect(::report)
            }
            HorizontalPager(
                state = pager, key = { photos[it].key }, userScrollEnabled = zoomedKey == null,
                modifier = modifier.fillMaxWidth(),
            ) { page ->
                val photo = photos[page]
                val bitmap by loadBitmap(photo, revision) { store.display(photo, 2304) }
                ZoomablePhoto(bitmap, photo.name, Modifier.fillMaxSize()) {
                    if (it && page == pager.currentPage) zoomedKey = photo.key
                    else if (!it && zoomedKey == photo.key) zoomedKey = null
                }
            }
        } else {
            val list = rememberLazyListState(initialPage)
            // The exact gap is expressed in physical pixels.
            val gap = with(LocalDensity.current) { 2.toDp() }
            LaunchedEffect(list, photos) {
                snapshotFlow { list.firstVisibleItemIndex }.collect(::report)
            }
            LazyColumn(
                modifier = modifier.fillMaxWidth(), state = list, userScrollEnabled = zoomedKey == null,
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                items(photos, key = Photo::key) { photo ->
                    val bitmap by loadBitmap(photo, revision) { store.display(photo, 1800) }
                    val ratio = bitmap?.let { it.width.toFloat() / it.height } ?: photo.aspectRatio
                    ZoomablePhoto(bitmap, photo.name, Modifier.fillMaxWidth().aspectRatio(ratio)) {
                        if (it) {
                            zoomedKey = photo.key
                            reportPhoto(photo)
                        } else if (zoomedKey == photo.key) {
                            zoomedKey = null
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomablePhoto(
    bitmap: ImageBitmap?,
    label: String,
    modifier: Modifier,
    onZoomed: (Boolean) -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val sendZoom by rememberUpdatedState(onZoomed)
    val currentBitmap by rememberUpdatedState(bitmap)
    val state = rememberTransformableState { zoom, pan, _ ->
        val image = currentBitmap ?: return@rememberTransformableState
        val fit = min(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
        if (fit <= 0f) return@rememberTransformableState
        val wasZoomed = scale > 1f
        val newScale = (scale * zoom).coerceIn(1f, 7f).let { if (zoom < 1f && it < 1.015f) 1f else it }
        val maxX = ((image.width * fit * newScale - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((image.height * fit * newScale - viewport.height) / 2f).coerceAtLeast(0f)
        offset = Offset((offset.x * newScale / scale + pan.x).coerceIn(-maxX, maxX),
            (offset.y * newScale / scale + pan.y).coerceIn(-maxY, maxY))
        scale = newScale
        if (wasZoomed != (scale > 1f)) sendZoom(scale > 1f)
    }
    DisposableEffect(Unit) { onDispose { if (scale > 1f) sendZoom(false) } }
    Box(modifier.clipToBounds().onSizeChanged { viewport = it }
        .transformable(state = state, canPan = { scale > 1f }, enabled = bitmap != null),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap == null) {
            Text("Preview unavailable", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Image(bitmap, label, Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }, contentScale = ContentScale.Fit)
        }
    }
}
