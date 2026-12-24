package com.album.app.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The folders kept at the top of the Folders tab. */
object PinnedFolders {
    var ids by mutableStateOf(emptySet<Long>())
        private set
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pinned_folders", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        ids = prefs(ctx).getStringSet("ids", null).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
        loaded = true
    }

    /** Pins the chosen folders, or unpins them when all of them are pinned already. */
    fun toggle(ctx: Context, chosen: Set<Long>) {
        load(ctx)
        ids = if (ids.containsAll(chosen)) ids - chosen else ids + chosen
        prefs(ctx).edit().putStringSet("ids", ids.map { it.toString() }.toSet()).apply()
    }
}
