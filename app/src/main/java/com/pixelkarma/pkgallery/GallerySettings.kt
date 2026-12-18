package com.pixelkarma.pkgallery

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun GallerySettings(store: GalleryStore, onDismiss: () -> Unit, feedback: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var existingDefault by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column {
                Text("Set PkGallery as your image viewer. Choose PkGallery and tap Always when Android asks.")
                Spacer(Modifier.height(12.dp))
                Button(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        try {
                            val intent = store.defaultViewerIntent()
                            val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                                ?.activityInfo?.packageName
                            when (resolved) {
                                context.packageName -> feedback("PkGallery is already the image viewer.")
                                null, "android" -> {
                                    onDismiss()
                                    context.startActivity(intent)
                                }
                                else -> existingDefault = resolved
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            feedback("Android couldn’t open the image viewer picker.")
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Set as default") }
                existingDefault?.let { packageName ->
                    Spacer(Modifier.height(12.dp))
                    Text("An image viewer is already selected. Clear its defaults, then tap Set as default again.")
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", packageName, null)))
                        }.onFailure { feedback("Android couldn’t open the current viewer’s settings.") }
                    }) { Text("Open current viewer settings") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
