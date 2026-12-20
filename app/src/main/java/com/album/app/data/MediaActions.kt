package com.album.app.data

import android.content.Context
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
