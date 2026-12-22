package com.album.app.util

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat

const val THUMB_PX = 256

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

val mediaPermissions: Array<String>
    get() = if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
    }

fun Context.hasMediaPermission(): Boolean {
    val needed = if (Build.VERSION.SDK_INT >= 33) {
        listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    return needed.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
}

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun saveJpeg(ctx: Context, bmp: Bitmap, name: String, dateTaken: Long? = null): Boolean {
    val r = ctx.contentResolver
    val v = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Album")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
        if (dateTaken != null) put(MediaStore.MediaColumns.DATE_TAKEN, dateTaken)
    }
    val uri = r.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v) ?: return false
    val ok = r.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) } ?: false
    v.clear()
    v.put(MediaStore.MediaColumns.IS_PENDING, 0)
    r.update(uri, v, null, null)
    return ok
}

/** Copies an exported video file into Movies/Album (as a NEW video), keeping the original capture date. */
fun saveVideoCopy(ctx: Context, file: java.io.File, name: String, dateTaken: Long?): Boolean {
    val r = ctx.contentResolver
    val v = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Album")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
        if (dateTaken != null) put(MediaStore.MediaColumns.DATE_TAKEN, dateTaken)
    }
    val uri = r.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v) ?: return false
    val ok = try {
        r.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o, 256 * 1024) }; true } ?: false
    } catch (_: Exception) {
        false
    }
    if (!ok) { try { r.delete(uri, null, null) } catch (_: Exception) {}; return false }
    v.clear()
    v.put(MediaStore.MediaColumns.IS_PENDING, 0)
    r.update(uri, v, null, null)
    return true
}

/** Returns a function that launches a MediaStore consent dialog and calls [onOk] when the user accepts. */
@Composable
fun rememberIntentSenderLauncher(onOk: () -> Unit): (IntentSender) -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) onOk()
    }
    return remember(launcher) { { sender: IntentSender -> launcher.launch(IntentSenderRequest.Builder(sender).build()) } }
}
