package com.album.app.ui

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.album.app.R
import com.album.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = MediaRepository(app)
    private val store = SettingsStore(app)

    private val hidden = HiddenStore(app)

    /** Everything on the phone, including what the user hid. */
    private val rawMedia = MutableStateFlow<List<Media>>(emptyList())

    /** What the app shows: [rawMedia] without the hidden pictures and folders. */
    val media: StateFlow<List<Media>> = combine(rawMedia, hidden.ids, hidden.folders) { m, ids, fs ->
        if (ids.isEmpty() && fs.isEmpty()) m else m.filter { it.id !in ids && it.bucketId !in fs }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Hidden single files (those inside a hidden folder are covered by their folder). */
    val hiddenFiles: StateFlow<List<Media>> = combine(rawMedia, hidden.ids, hidden.folders) { m, ids, fs ->
        if (ids.isEmpty()) emptyList() else m.filter { it.id in ids && it.bucketId !in fs }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val hiddenFolders: StateFlow<List<Folder>> = combine(rawMedia, hidden.folders) { m, fs ->
        if (fs.isEmpty()) emptyList() else m.filter { it.bucketId in fs }.groupBy { it.bucketId }
            .map { (id, l) -> Folder(id, l.first().bucketName, l.size, l.first()) }
            .sortedBy { it.name.lowercase() }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Hides one picture (from the viewer). */
    fun hideMedia(id: Long) { hidden.hideMedia(listOf(id)) }
    fun hideSelected() { hidden.hideMedia(selected.value); selected.value = emptySet() }
    fun hideSelectedFolders() { hidden.hideFolders(selectedFolders.value); selectedFolders.value = emptySet() }
    fun showHidden(files: Collection<Long>, folders: Collection<Long>) { hidden.showMedia(files); hidden.showFolders(folders) }
    fun showAllHidden() = hidden.showAll()
    val trash = MutableStateFlow<List<Media>>(emptyList())
    val loaded = MutableStateFlow(false)
    /** True while a manual or automatic media-library refresh is running. */
    val refreshing = MutableStateFlow(false)
    val selected = MutableStateFlow<Set<Long>>(emptySet())

    val settings: StateFlow<ViewSettings> =
        store.flow.stateIn(viewModelScope, SharingStarted.Eagerly, ViewSettings())

    private val layout = settings.map { it.group to it.sort }.distinctUntilChanged()

    // ---- Places (where the photos were taken) ----
    private val placeIndex = PlaceIndex(app)
    private val unknownPlace = app.getString(R.string.place_unknown)
    val placeOf = MutableStateFlow<Map<Long, String>>(emptyMap())
    val placeMode = MutableStateFlow<PlaceMode>(PlaceMode.Off)
    val placeScan = MutableStateFlow<Pair<Int, Int>?>(null)   // (done, total); (0,0) = looking up names
    private var placeJob: Job? = null

    val places: StateFlow<List<Pair<String, Int>>> = combine(media, placeOf) { m, po ->
        m.mapNotNull { po[it.id] }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private fun entriesFor(list: List<Media>, g: GroupBy, s: SortBy, pm: PlaceMode, po: Map<Long, String>): List<Entry> = when (pm) {
        PlaceMode.Off -> buildEntries(list, g, s)
        PlaceMode.All -> buildPlaceEntries(list, s, po, unknownPlace)
        is PlaceMode.Only -> buildEntries(list.filter { po[it.id] == pm.name }, g, s)
    }

    fun scanPlaces() {
        if (placeJob?.isActive == true) return
        val list = media.value
        if (list.isEmpty()) return
        placeJob = viewModelScope.launch {
            placeScan.value = 0 to list.size
            try {
                placeOf.value = placeIndex.resolve(list) { d, t -> placeScan.value = d to t }
            } finally {
                placeScan.value = null
            }
        }
    }

    fun setPlaceMode(m: PlaceMode) {
        placeMode.value = m
        if (m !is PlaceMode.Off) scanPlaces()
    }

    val allEntries: StateFlow<List<Entry>> = combine(media, layout, placeMode, placeOf) { m, (g, s), pm, po -> entriesFor(m, g, s, pm, po) }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val videoEntries: StateFlow<List<Entry>> = combine(media, layout, placeMode, placeOf) { m, (g, s), pm, po ->
        entriesFor(m.filter { it.isVideo }, g, s, pm, po)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val favoriteEntries: StateFlow<List<Entry>> = combine(media, layout, placeMode, placeOf) { m, (g, s), pm, po ->
        entriesFor(m.filter { it.isFavorite }, g, s, pm, po)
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

    private var trashWanted = false

    /** The trash is only loaded once somebody looks at it (Folders tab / trash folder), then kept up to date. */
    fun ensureTrash() {
        if (trashWanted) return
        trashWanted = true
        viewModelScope.launch { loadTrash() }
    }

    // ---- publishing a freshly loaded list ---------------------------------------------------------------------------
    // Comparing two lists of thousands of pictures with != cost a noticeable time on the main thread. Now a small
    // fingerprint of the list is computed on a background thread; when it is the same nothing is touched at all, and a
    // changed list is swapped in only once the grid has stopped moving (never under a finger / fling).

    private var shownMediaFp = Long.MIN_VALUE
    private var shownTrashFp = Long.MIN_VALUE

    private fun fingerprint(list: List<Media>): Long {
        var h = list.size.toLong()
        for (m in list) {
            h = h * 31 + m.id
            h = h * 31 + m.modified
            h = h * 31 + m.size
            h = h * 31 + m.dateTaken
            h = h * 31 + m.bucketId
            h = h * 31 + m.name.hashCode()
            if (m.isFavorite) h += 7
        }
        return h
    }

    private suspend fun publishMedia(list: List<Media>) {
        val fp = withContext(Dispatchers.Default) { fingerprint(list) }
        if (fp == shownMediaFp) return
        com.album.app.util.PerfGate.awaitIdle()
        withContext(Dispatchers.Default) { rawMedia.value = list }
        shownMediaFp = fp
    }

    private suspend fun publishTrash(list: List<Media>) {
        val fp = withContext(Dispatchers.Default) { fingerprint(list) }
        if (fp == shownTrashFp) return
        com.album.app.util.PerfGate.awaitIdle()
        withContext(Dispatchers.Default) { trash.value = list }
        shownTrashFp = fp
    }

    private suspend fun loadTrash() {
        val t = repo.loadProgressive(true) { fast -> publishTrash(fast) }
        if (t != null) publishTrash(t)
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            refreshing.value = true
            try {
                // One query. The list is shown at once (cached dates); EXIF / video dates are read only for items that are
                // new, and the list is published a second time only if that really changed something.
                val refined = repo.loadProgressive(false) { fast ->
                    publishMedia(fast)
                    loaded.value = true
                }
                if (refined != null) publishMedia(refined)
                if (trashWanted) loadTrash()
                if (placeMode.value !is PlaceMode.Off) { placeJob?.cancel(); scanPlaces() }
            } finally {
                refreshing.value = false
            }
        }
    }

    fun setColumns(n: Int) { viewModelScope.launch { store.setColumns(n) } }
    fun setGroup(g: GroupBy) { viewModelScope.launch { store.setGroup(g) } }
    fun setSort(s: SortBy) { viewModelScope.launch { store.setSort(s) } }

    fun toggle(id: Long) { selected.update { if (id in it) it - id else it + id } }
    fun clearSelection() { selected.value = emptySet() }

    // folders selected (long press) on the Folders page
    val selectedFolders = MutableStateFlow<Set<Long>>(emptySet())
    fun toggleFolder(id: Long) { selectedFolders.update { if (id in it) it - id else it + id } }
    fun clearFolders() { selectedFolders.value = emptySet() }
    fun setSelection(ids: Set<Long>) { selected.value = ids }
}
