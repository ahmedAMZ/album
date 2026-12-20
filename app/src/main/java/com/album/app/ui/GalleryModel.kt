package com.album.app.ui

import android.text.format.DateFormat
import com.album.app.data.GroupBy
import com.album.app.data.Media
import com.album.app.data.SortBy
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

sealed interface Entry {
    val key: String

    data class Header(val title: String) : Entry {
        override val key: String get() = "h-$title"
    }

    data class Item(val media: Media) : Entry {
        override val key: String get() = "m-${media.id}"
    }
}

fun buildEntries(list: List<Media>, group: GroupBy, sort: SortBy): List<Entry> {
    val sorted = when (sort) {
        SortBy.DATE_DESC -> list.sortedByDescending { it.dateTaken }
        SortBy.DATE_ASC -> list.sortedBy { it.dateTaken }
        SortBy.PLACE -> list.sortedWith(compareBy<Media> { it.bucketName.lowercase() }.thenByDescending { it.dateTaken })
    }
    if (group == GroupBy.NONE) return sorted.map { Entry.Item(it) }

    val loc = Locale.getDefault()
    val zone = ZoneId.systemDefault()
    fun fmt(skeleton: String) = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(loc, skeleton), loc)
    val formatter = when (group) {
        GroupBy.DAY -> fmt("EEEdMMMMy")
        GroupBy.MONTH -> fmt("MMMMy")
        else -> fmt("y")
    }
    val out = ArrayList<Entry>(sorted.size + 128)
    var lastKey: Any? = null
    for (m in sorted) {
        val key: Any
        val title: () -> String
        if (sort == SortBy.PLACE) {
            key = m.bucketName
            title = { m.bucketName }
        } else {
            val d = Instant.ofEpochMilli(m.dateTaken).atZone(zone).toLocalDate()
            key = when (group) {
                GroupBy.DAY -> d.toEpochDay()
                GroupBy.MONTH -> d.year * 12L + d.monthValue
                else -> d.year.toLong()
            }
            title = { formatter.format(d) }
        }
        if (key != lastKey) {
            out += Entry.Header(title())
            lastKey = key
        }
        out += Entry.Item(m)
    }
    return out
}
