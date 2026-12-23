package com.album.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Pictures / videos and whole folders the user chose to hide. Hiding only happens inside this app (nothing on the
 * phone is changed or moved): hidden items just stop being listed until they are shown again from Settings.
 */
class HiddenStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("hidden", Context.MODE_PRIVATE)

    /** Ids of hidden pictures / videos. */
    val ids = MutableStateFlow(load("ids"))

    /** Ids of hidden folders (every picture of such a folder is hidden). */
    val folders = MutableStateFlow(load("folders"))

    private fun load(key: String): Set<Long> =
        prefs.getStringSet(key, emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    private fun save(key: String, v: Set<Long>) {
        prefs.edit().putStringSet(key, v.map { it.toString() }.toSet()).apply()
    }

    fun hideMedia(add: Collection<Long>) { ids.value = ids.value + add; save("ids", ids.value) }
    fun hideFolders(add: Collection<Long>) { folders.value = folders.value + add; save("folders", folders.value) }
    fun showMedia(rm: Collection<Long>) { ids.value = ids.value - rm.toSet(); save("ids", ids.value) }
    fun showFolders(rm: Collection<Long>) { folders.value = folders.value - rm.toSet(); save("folders", folders.value) }
    fun showAll() {
        ids.value = emptySet(); folders.value = emptySet()
        save("ids", ids.value); save("folders", folders.value)
    }
}
