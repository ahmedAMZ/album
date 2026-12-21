package com.album.app.data

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.Intent
import android.content.IntentSender
import android.provider.MediaStore
import android.widget.Toast

/** Actions that need the user's consent go through MediaStore "write requests" (Android 11+). */
object MediaActions {
    fun trash(ctx: Context, items: List<Media>, trash: Boolean): IntentSender =
        MediaStore.createTrashRequest(ctx.contentResolver, items.map { it.uri }, trash).intentSender

    fun favorite(ctx: Context, items: List<Media>, fav: Boolean): IntentSender =
        MediaStore.createFavoriteRequest(ctx.contentResolver, items.map { it.uri }, fav).intentSender

    fun deleteForever(ctx: Context, items: List<Media>): IntentSender =
        MediaStore.createDeleteRequest(ctx.contentResolver, items.map { it.uri }).intentSender

    /** Asks the user once for permission to modify these files (needed before [performMove]). */
    fun writeRequest(ctx: Context, items: List<Media>): IntentSender =
        MediaStore.createWriteRequest(ctx.contentResolver, items.map { it.uri }).intentSender

    /**
     * Moves files to [relPath] (e.g. "Pictures/Trips/") by changing their MediaStore location - the file is renamed,
     * not re-created, so its content and dates stay. The resolved capture date is also written to DATE_TAKEN so the
     * original date is kept even for files that had none. Returns how many files were moved.
     */
    suspend fun performMove(ctx: Context, items: List<Media>, relPath: String): Int = withContext(Dispatchers.IO) {
        var ok = 0
        for (m in items) {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.DATE_TAKEN, m.dateTaken)
            }
            try {
                if (ctx.contentResolver.update(m.uri, v, null, null) > 0) ok++
            } catch (_: Exception) {
            }
        }
        ok
    }

    /** "Pictures/Trips/" for a file at /storage/emulated/0/Pictures/Trips/x.jpg (null if outside primary storage). */
    fun relativeDir(path: String): String? {
        val root = Environment.getExternalStorageDirectory().absolutePath + "/"
        if (!path.startsWith(root)) return null
        val dir = path.substringBeforeLast('/', "")
        if (dir.length < root.length) return null
        return dir.removePrefix(root) + "/"
    }

    fun share(ctx: Context, items: List<Media>) {
        if (items.isEmpty()) return
        val intent = if (items.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = items[0].mime
                putExtra(Intent.EXTRA_STREAM, items[0].uri)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(intent, null))
    }

    fun edit(ctx: Context, m: Media) {
        val intent = Intent(Intent.ACTION_EDIT).setDataAndType(m.uri, m.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try {
            ctx.startActivity(Intent.createChooser(intent, null))
        } catch (_: Exception) {
            Toast.makeText(ctx, "No editor app found", Toast.LENGTH_SHORT).show()
        }
    }
}
