package com.album.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.album.app.R
import com.album.app.util.VideoEdits

enum class Annotating { NONE, TEXT, DRAW }

/** The pen and text choices of the video editor. */
class AnnotateState {
    var penColor by mutableStateOf(Color(0xFFF44336))
    var penSize by mutableFloatStateOf(0.012f)
    var textColor by mutableStateOf(Color.White)
    var textSize by mutableFloatStateOf(0.07f)
    var selected by mutableStateOf<Long?>(null)
    var live by mutableStateOf(emptyList<Offset>())
}

/** Drawings and texts over the video frame; in text mode a label can be picked and dragged, in draw mode the finger paints. */
@Composable
fun AnnotationLayer(ed: VideoEdits, mode: Annotating, st: AnnotateState, modifier: Modifier, onChange: (VideoEdits) -> Unit) {
    val now by rememberUpdatedState(ed)
    val change by rememberUpdatedState(onChange)
    Canvas(
        modifier
            .pointerInput(mode) {
                fun norm(o: Offset) = Offset((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                fun hit(o: Offset) = now.texts.asReversed()
                    .firstOrNull { textRect(it, size.width.toFloat(), size.height.toFloat()).hits(o.x, o.y, 28f) }
                when (mode) {
                    Annotating.TEXT -> detectTapGestures { o ->
                        val t = hit(o)
                        st.selected = t?.id
                        if (t != null) { st.textColor = Color(t.color); st.textSize = t.size }
                    }
                    Annotating.DRAW -> detectTapGestures { o ->
                        change(now.copy(strokes = now.strokes + EditStroke(st.penColor.toArgb(), st.penSize, listOf(norm(o)))))
                    }
                    Annotating.NONE -> {}
                }
            }
            .pointerInput(mode) {
                fun norm(o: Offset) = Offset((o.x / size.width).coerceIn(0f, 1f), (o.y / size.height).coerceIn(0f, 1f))
                fun commit() {
                    if (st.live.size > 1) change(now.copy(strokes = now.strokes + EditStroke(st.penColor.toArgb(), st.penSize, st.live)))
                    st.live = emptyList()
                }
                when (mode) {
                    Annotating.TEXT -> detectDragGestures(
                        onDragStart = { o ->
                            now.texts.asReversed()
                                .firstOrNull { textRect(it, size.width.toFloat(), size.height.toFloat()).hits(o.x, o.y, 28f) }
                                ?.let { st.selected = it.id }
                        },
                        onDrag = { ch, d ->
                            val id = st.selected
                            if (id != null) {
                                ch.consume()
                                change(now.copy(texts = now.texts.map {
                                    if (it.id == id) it.copy(x = (it.x + d.x / size.width).coerceIn(0f, 1f), y = (it.y + d.y / size.height).coerceIn(0f, 1f)) else it
                                }))
                            }
                        },
                    )
                    Annotating.DRAW -> detectDragGestures(
                        onDragStart = { st.live = listOf(norm(it)) },
                        onDrag = { ch, _ -> ch.consume(); st.live = st.live + norm(ch.position) },
                        onDragEnd = { commit() },
                        onDragCancel = { commit() },
                    )
                    Annotating.NONE -> {}
                }
            },
    ) {
        val strokes = if (st.live.isEmpty()) ed.strokes else ed.strokes + EditStroke(st.penColor.toArgb(), st.penSize, st.live)
        drawIntoCanvas {
            drawAnnotations(it.nativeCanvas, size.width, size.height, strokes, ed.texts, if (mode == Annotating.TEXT) st.selected else null)
        }
    }
}

@Composable
fun VideoTextPanel(ed: VideoEdits, st: AnnotateState, onChange: (VideoEdits) -> Unit) {
    var dialogFor by remember { mutableStateOf<Long?>(null) }        // -1 = new text
    var dialogText by remember { mutableStateOf("") }
    val sel = ed.texts.firstOrNull { it.id == st.selected }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton({ dialogText = ""; dialogFor = -1L }) {
                Icon(Icons.Outlined.TextFields, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.add_text))
            }
            if (sel != null) {
                OutlinedButton({ dialogText = sel.text; dialogFor = sel.id }) { Text(stringResource(R.string.edit_text)) }
                IconButton({ onChange(ed.copy(texts = ed.texts.filter { it.id != sel.id })); st.selected = null }) {
                    Icon(Icons.Outlined.Delete, stringResource(R.string.delete_text))
                }
            }
        }
        ColorRow(st.textColor) { c ->
            st.textColor = c
            if (sel != null) onChange(ed.copy(texts = ed.texts.map { if (it.id == sel.id) it.copy(color = c.toArgb()) else it }))
        }
        LabeledSlider(R.string.text_size, st.textSize, 0.02f..0.2f) { v ->
            st.textSize = v
            if (sel != null) onChange(ed.copy(texts = ed.texts.map { if (it.id == sel.id) it.copy(size = v) else it }))
        }
    }
    dialogFor?.let { target ->
        AlertDialog(
            onDismissRequest = { dialogFor = null },
            title = { Text(stringResource(if (target == -1L) R.string.add_text else R.string.edit_text)) },
            text = {
                OutlinedTextField(dialogText, { dialogText = it }, placeholder = { Text(stringResource(R.string.text_hint)) }, maxLines = 4)
            },
            confirmButton = {
                TextButton({
                    val txt = dialogText.trim()
                    if (txt.isNotEmpty()) {
                        if (target == -1L) {
                            val item = EditText(System.nanoTime(), txt, 0.5f, 0.5f, st.textSize, st.textColor.toArgb())
                            onChange(ed.copy(texts = ed.texts + item))
                            st.selected = item.id
                        } else {
                            onChange(ed.copy(texts = ed.texts.map { if (it.id == target) it.copy(text = txt) else it }))
                        }
                    }
                    dialogFor = null
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton({ dialogFor = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun VideoDrawPanel(ed: VideoEdits, st: AnnotateState, onChange: (VideoEdits) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ColorRow(st.penColor) { st.penColor = it }
        LabeledSlider(R.string.brush_size, st.penSize, 0.004f..0.04f) { st.penSize = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ onChange(ed.copy(strokes = ed.strokes.dropLast(1))) }, enabled = ed.strokes.isNotEmpty()) {
                Icon(Icons.AutoMirrored.Filled.Undo, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.undo))
            }
            OutlinedButton({ onChange(ed.copy(strokes = emptyList())) }, enabled = ed.strokes.isNotEmpty()) {
                Text(stringResource(R.string.ve_clear_drawing))
            }
        }
    }
}
