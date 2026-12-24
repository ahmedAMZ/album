package com.album.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.album.app.ui.ExternalViewer
import com.album.app.ui.MainViewModel
import com.album.app.ui.theme.AlbumTheme

internal const val EXTRA_DEFAULT_VIEWER_SETUP = "com.album.app.extra.DEFAULT_VIEWER_SETUP"

/** A photo / video opened from another app (file manager, camera, chat...). Back returns to that app. */
class ViewActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onStart() {
        super.onStart()
        com.album.app.util.AppState.foreground = true
    }

    override fun onStop() {
        com.album.app.util.AppState.foreground = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Settings > Default app opened Album with a sample file: say that it worked and go back to Settings.
        if (intent?.getBooleanExtra(EXTRA_DEFAULT_VIEWER_SETUP, false) == true) {
            android.widget.Toast.makeText(this, R.string.default_app_opened, android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val uri = intent?.data
        if (uri == null) {
            finish()
            return
        }
        val name = displayName(this, uri)
        val type = intent.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
        val video = type?.startsWith("video/") == true
        setContent {
            AlbumTheme {
                ExternalViewer(vm, uri, name, type.orEmpty(), video, onClose = { finish() })
            }
        }
    }
}

private fun displayName(ctx: Context, uri: Uri): String = runCatching {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()

/** The MediaStore id behind [uri], or null when it does not point into the phone's media library. */
fun mediaStoreId(uri: Uri): Long? = runCatching {
    when (uri.authority) {
        "media" -> if (uri.pathSegments.firstOrNull() == "picker") null else uri.lastPathSegment?.toLongOrNull()
        "com.android.providers.media.documents" -> DocumentsContract.getDocumentId(uri).substringAfter(':').toLongOrNull()
        else -> null
    }
}.getOrNull()
