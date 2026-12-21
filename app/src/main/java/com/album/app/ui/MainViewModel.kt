package com.album.app.ui

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.album.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = MediaRepository(app)
    private val store = SettingsStore(app)

    val media = MutableStateFlow<List<Media>>(emptyList())
    val trash = MutableStateFlow<List<Media>>(emptyList())
    val loaded = MutableStateFlow(false)
    val selected = MutableStateFlow<Set<Long>>(emptySet())

    val settings: StateFlow<ViewSettings> =
        store.flow.stateIn(viewModelScope, SharingStarted.Eagerly, ViewSettings())

    private val layout = settings.map { it.group to it.sort }.distinctUntilChanged()

    val allEntries: StateFlow<List<Entry>> = combine(media, layout) { m, (g, s) -> buildEntries(m, g, s) }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val videoEntries: StateFlow<List<Entry>> = combine(media, layout) { m, (g, s) ->
        buildEntries(m.filter { it.isVideo }, g, s)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val favoriteEntries: StateFlow<List<Entry>> = combine(media, layout) { m, (g, s) ->
        buildEntries(m.filter { it.isFavorite }, g, s)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val folders: StateFlow<List<Folder>> = media.map { list ->
        list.groupBy { it.bucketId }
            .map { (id, l) -> Folder(id, l.first().bucketName, l.size, l.first()) }
            .sortedBy { it.name.lowercase() }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val byId: StateFlow<Map<Long, Media>> = combine(media, trash) { a, b ->
        HashMap<Long, Media>(a.size + b.size).apply {
            a.forEach { put(it.id, it) }
            b.forEach { put(it.id, it) }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private var refreshJob: Job? = null
    private var debounceJob: Job? = null

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            debounceJob?.cancel()
            debounceJob = viewModelScope.launch { delay(400); refresh() }
        }
    }

    init {
        val r = app.contentResolver
        r.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        r.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
    }

    override fun onCleared() {
        getApplication<Application>().contentResolver.unregisterContentObserver(observer)
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            // Pass 1: fast (cached dates). Pass 2: reads EXIF / video metadata for new items and re-sorts.
            val a = repo.load(false)
            val b = repo.load(true)
            media.value = a
            trash.value = b
            loaded.value = true
            media.value = repo.load(false, deep = true)
            trash.value = repo.load(true, deep = true)
        }
    }

    fun setColumns(n: Int) { viewModelScope.launch { store.setColumns(n) } }
    fun setGroup(g: GroupBy) { viewModelScope.launch { store.setGroup(g) } }
    fun setSort(s: SortBy) { viewModelScope.launch { store.setSort(s) } }

    fun toggle(id: Long) { selected.update { if (id in it) it - id else it + id } }
    fun clearSelection() { selected.value = emptySet() }
    fun setSelection(ids: Set<Long>) { selected.value = ids }
}
