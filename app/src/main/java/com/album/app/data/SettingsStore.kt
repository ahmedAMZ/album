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
