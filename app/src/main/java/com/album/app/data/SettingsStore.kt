package com.album.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore("album_settings")

class SettingsStore(private val ctx: Context) {
    private val cols = intPreferencesKey("columns")
    private val group = stringPreferencesKey("group")
    private val sort = stringPreferencesKey("sort")

    val flow = ctx.dataStore.data.map { p ->
        ViewSettings(
            columns = p[cols] ?: 4,
            group = p[group]?.let { runCatching { GroupBy.valueOf(it) }.getOrNull() } ?: GroupBy.MONTH,
            sort = p[sort]?.let { runCatching { SortBy.valueOf(it) }.getOrNull() } ?: SortBy.DATE_DESC,
        )
    }

    suspend fun setColumns(n: Int) { ctx.dataStore.edit { it[cols] = n } }
    suspend fun setGroup(g: GroupBy) { ctx.dataStore.edit { it[group] = g.name } }
    suspend fun setSort(s: SortBy) { ctx.dataStore.edit { it[sort] = s.name } }
}

/**
 * Which tab the app opens on. Kept in SharedPreferences because it is needed at the very first frame,
 * before DataStore has read anything.
 */
object StartPage {
    const val MEDIA = 0
    const val FOLDERS = 2

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("start_page", Context.MODE_PRIVATE)
    fun get(ctx: Context): Int = prefs(ctx).getInt("page", MEDIA)
    fun set(ctx: Context, page: Int) { prefs(ctx).edit().putInt("page", page).apply() }
}
