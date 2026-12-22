package com.album.app.data

import android.net.Uri
import androidx.compose.runtime.Immutable

/** Never changes after it is created (a changed picture is a new Media): lets Compose skip cells whose Media is the same. */
@Immutable
data class Media(
    val id: Long,
    val uri: Uri,
    val name: String,
    val isVideo: Boolean,
    val durationMs: Long,
    val dateTaken: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val bucketId: Long,
    val bucketName: String,
    val path: String,
    val mime: String,
    val isFavorite: Boolean,
    /** File modified time (seconds); part of the "already pre-built" key of a thumbnail. */
    val modified: Long = 0L,
)

@Immutable
data class Folder(val id: Long, val name: String, val count: Int, val cover: Media)

enum class GroupBy { NONE, DAY, MONTH, YEAR }
enum class SortBy { DATE_DESC, DATE_ASC, PLACE }

data class ViewSettings(
    val columns: Int = 4,
    val group: GroupBy = GroupBy.MONTH,
    val sort: SortBy = SortBy.DATE_DESC,
)
