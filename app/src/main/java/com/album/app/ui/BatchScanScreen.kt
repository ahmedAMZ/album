package com.album.app.ui

import com.album.app.ui.theme.albumDarkScheme
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.data.Media
import com.album.app.util.DocumentScan
import com.album.app.util.PdfWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One sheet of the document. [corners] is null until the sheet has been looked for. */
private data class ScanPage(val media: Media, val corners: List<Offset>? = null, val found: Boolean = true)

/** Several photos of papers: each is cropped and cleaned, then all of them are saved as one PDF. */
@Composable
fun BatchScanScreen(items: List<Media>, onClose: () -> Unit, onExported: () -> Unit) {
    MaterialTheme(colorScheme = albumDarkScheme(), typography = MaterialTheme.typography) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest, contentColor = MaterialTheme.colorScheme.onSurface) {
            BatchContent(items, onClose, onExported)
        }
    }
}

@Composable
private fun BatchContent(items: List<Media>, onClose: () -> Unit, onExported: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pages by remember { mutableStateOf(items.map { ScanPage(it) }) }
    var look by remember { mutableStateOf(DocumentScan.Look.COLOR) }
    var editing by remember { mutableStateOf<Long?>(null) }              // id of the page whose corners are being set
    var progress by remember { mutableStateOf<Int?>(null) }              // pages already written while exporting
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<Pair<Uri, String>?>(null) }

    // automatic cropping of all the pictures, one after the other
    LaunchedEffect(Unit) {
        for (m in pages.map { it.media }) {
            if (pages.none { it.media.id == m.id && it.corners == null }) continue
            val found = withContext(Dispatchers.Default) {
                try { autoCorners(loadEditBitmap(ctx, m.uri, 1000)) } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
            }
            // a corner set by hand in the meantime wins
            pages = pages.map {
                if (it.media.id == m.id && it.corners == null) it.copy(corners = found ?: WholePicture, found = found != null) else it
            }
        }
    }

    val ready = pages.count { it.corners != null }

    fun export() {
        val list = pages
        progress = 0
        job = scope.launch {
            try {
                val name = "Album_scan_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".pdf"
                val uri = writePdf(ctx, name, list, look) { progress = it }
                result = uri to name
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                Toast.makeText(ctx, R.string.scan_failed, Toast.LENGTH_LONG).show()
            } finally {
                progress = null
            }
        }
    }

    val editPage = pages.firstOrNull { it.media.id == editing }
    if (editPage != null) {
        CornerEditor(
            editPage.media, editPage.corners ?: WholePicture,
            onCancel = { editing = null },
            onDone = { c ->
                pages = pages.map { if (it.media.id == editPage.media.id) it.copy(corners = c, found = true) else it }
                editing = null
            },
        )
        return
    }

    BackHandler { if (progress == null) onClose() }

    fun move(i: Int, by: Int) {
        val j = i + by
        if (j !in pages.indices) return
        pages = pages.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ onClose() }) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
            Text(stringResource(R.string.scan_title, pages.size), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { export() },
                enabled = progress == null && pages.isNotEmpty() && ready == pages.size,
                modifier = Modifier.padding(end = 8.dp),
            ) {
                Icon(Icons.Outlined.PictureAsPdf, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.scan_export))
            }
        }
        if (ready < pages.size) {
            Text(stringResource(R.string.scan_detecting, ready, pages.size), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(progress = { ready / pages.size.toFloat() }, modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp))
        }

        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(pages, key = { _, p -> p.media.id }) { i, p ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PageThumb(p, look, Modifier.size(110.dp, 150.dp).clickable { editing = p.media.id })
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(stringResource(R.string.scan_page, i + 1), style = MaterialTheme.typography.titleSmall)
                            Text(p.media.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            if (!p.found) {
                                Text(stringResource(R.string.scan_not_found), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                            TextButton({ editing = p.media.id }, contentPadding = PaddingValues(0.dp)) {
                                Text(stringResource(R.string.scan_adjust))
                            }
                        }
                        Column {
                            IconButton({ move(i, -1) }, enabled = i > 0) { Icon(Icons.Outlined.KeyboardArrowUp, stringResource(R.string.scan_up)) }
                            IconButton({ move(i, 1) }, enabled = i < pages.lastIndex) { Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.scan_down)) }
                            IconButton({ pages = pages.filter { it.media.id != p.media.id } }, enabled = pages.size > 1) {
                                Icon(Icons.Outlined.Delete, stringResource(R.string.scan_remove))
                            }
                        }
                    }
                }
            }
        }

        // the look applies to every page
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(16.dp, 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DocumentScan.Look.entries.forEach { l -> FilterChip(look == l, { look = l }, { Text(stringResource(lookLabel(l))) }) }
        }
    }

    progress?.let { n ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.scan_exporting)) },
            text = {
                Column {
                    LinearProgressIndicator(progress = { n / pages.size.coerceAtLeast(1).toFloat() }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text("$n / ${pages.size}")
                }
            },
            confirmButton = { TextButton({ job?.cancel() }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    result?.let { (uri, name) ->
        fun start(i: Intent) {
            try { ctx.startActivity(i) } catch (_: Exception) { Toast.makeText(ctx, R.string.scan_no_app, Toast.LENGTH_SHORT).show() }
        }
        AlertDialog(
            onDismissRequest = { onExported() },
            title = { Text(stringResource(R.string.scan_saved)) },
            text = { Text("Documents/Album/$name") },
            confirmButton = {
                Row {
                    TextButton({
                        start(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }) { Text(stringResource(R.string.scan_open)) }
                    TextButton({
                        val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        start(Intent.createChooser(send, null))
                    }) { Text(stringResource(R.string.share)) }
                }
            },
            dismissButton = { TextButton({ onExported() }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/** The cropped and cleaned page in small. Before it is ready, a spinner. */
@Composable
private fun PageThumb(page: ScanPage, look: DocumentScan.Look, modifier: Modifier) {
    val ctx = LocalContext.current
    val thumb by produceState<Bitmap?>(null, page.media.id, page.corners, look) {
        val c = page.corners ?: return@produceState
        value = withContext(Dispatchers.Default) {
            try { buildPage(loadEditBitmap(ctx, page.media.uri, 700), c, look, 500) }
            catch (e: CancellationException) { throw e }
            catch (_: Throwable) { null }
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val t = thumb
        if (t == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        else Image(t.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

/** Corners of one page set by hand. */
@Composable
private fun CornerEditor(media: Media, start: List<Offset>, onCancel: () -> Unit, onDone: (List<Offset>) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var corners by remember(media.id) { mutableStateOf(start) }
    val source by produceState<Bitmap?>(null, media.id) {
        value = try { loadEditBitmap(ctx, media.uri, 1600) } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
    }
    BackHandler { onCancel() }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ onCancel() }) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
            Text(stringResource(R.string.scan_adjust), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            Button({ onDone(corners) }, Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.ok)) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val b = source
            if (b == null) CircularProgressIndicator() else CornerPicker(b, corners) { corners = it }
        }
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                {
                    val b = source ?: return@FilledTonalButton
                    scope.launch {
                        val found = withContext(Dispatchers.Default) { runCatching { autoCorners(b) }.getOrNull() }
                        if (found != null) corners = found
                        else Toast.makeText(ctx, R.string.doc_not_found, Toast.LENGTH_SHORT).show()
                    }
                },
                enabled = source != null,
            ) { Text(stringResource(R.string.doc_auto)) }
            OutlinedButton({ corners = WholePicture }) { Text(stringResource(R.string.doc_full)) }
        }
    }
}

/** Builds the pages one at a time into Documents/Album/[name]. A failed or cancelled export leaves no file behind. */
private suspend fun writePdf(
    ctx: Context, name: String, pages: List<ScanPage>, look: DocumentScan.Look, onPage: suspend (Int) -> Unit,
): Uri = withContext(Dispatchers.IO) {
    val r = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Album")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = r.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: error("no file")
    var done = false
    try {
        val out = r.openOutputStream(uri) ?: error("no stream")
        out.buffered().use { stream ->
            val pdf = PdfWriter(stream)
            pages.forEachIndexed { i, p ->
                ensureActive()
                val source = loadEditBitmap(ctx, p.media.uri, 3072)
                val page = buildPage(source, p.corners ?: WholePicture, look, 2200)
                val jpeg = ByteArrayOutputStream()
                check(page.compress(Bitmap.CompressFormat.JPEG, 88, jpeg))
                pdf.addPage(jpeg.toByteArray(), page.width, page.height)
                if (page !== source) page.recycle()
                source.recycle()
                withContext(Dispatchers.Main) { onPage(i + 1) }
            }
            ensureActive()
            pdf.finish()
        }
        r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        done = true
        uri
    } finally {
        if (!done) runCatching { r.delete(uri, null, null) }
    }
}
