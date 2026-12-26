package com.album.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.album.app.R

private val Sets: List<Pair<Int, String>> = listOf(
    R.string.st_faces to "😀 😂 🤣 😊 😍 🥰 😘 😜 🤪 😎 🤩 🥳 🤔 😴 😭 😡 🥺 😱 🤯 😇 🙄 😏 🤗 🤭",
    R.string.st_hearts to "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 💔 💕 💖 💘 💝 👍 👎 👏 🙏 💪 ✌️ 🤞 👌 🫶 👋 🤝",
    R.string.st_party to "🎉 🎊 🎂 🎁 🎈 🏆 🥇 👑 🔥 ✨ ⭐ 🌟 💯 🎵 🌙 ☀️ 🌈 ⚡ 💥 💫 🎓 💍 🕌 🏮",
    R.string.st_animals to "🐶 🐱 🐭 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐔 🐧 🐤 🦄 🦋 🐝 🌹 🌸 🌻 🍀",
    R.string.st_things to "🕶️ 👓 🎀 🎩 🧢 💄 💋 👶 🍼 🍕 🍔 🍟 🍩 🍦 🍓 🍉 ☕ ⚽ 🚗 ✈️ 🏖️ 📸 💬 💭",
)

/** Emoji stickers by group; a tap puts one on the picture, where it can be moved, resized or deleted. */
@Composable
fun StickerPanel(selected: EditText?, size: Float, onAdd: (String) -> Unit, onSize: (Float) -> Unit, onDelete: () -> Unit) {
    var group by remember { mutableIntStateOf(0) }
    val all = remember(group) { Sets[group].second.split(' ') }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Sets.forEachIndexed { i, set -> FilterChip(group == i, { group = i }, { Text(stringResource(set.first)) }) }
        }
        LazyHorizontalGrid(GridCells.Fixed(2), Modifier.fillMaxWidth().height(100.dp)) {
            items(all) { e ->
                Box(Modifier.size(50.dp).clickable { onAdd(e) }, contentAlignment = Alignment.Center) { Text(e, fontSize = 30.sp) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.st_size), style = MaterialTheme.typography.labelLarge)
            Slider(size, onSize, Modifier.weight(1f).padding(horizontal = 8.dp), valueRange = 0.05f..0.5f)
            IconButton(onDelete, enabled = selected != null) { Icon(Icons.Outlined.Delete, stringResource(R.string.st_delete)) }
        }
    }
}
