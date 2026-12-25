package app.salep.editor.ui.editor

import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.salep.editor.R
import app.salep.editor.ui.theme.Palette

internal val stickers = listOf(
    R.string.stickers_faces to listOf(
        "😀", "😂", "🤣", "😊", "😍", "🥰", "😘", "😎", "🤩", "🥳", "😜", "🤔", "🤫", "😴",
        "😭", "😱", "😡", "🤯", "🥺", "😇", "🤗", "🙄", "😏", "🤠", "👻", "💀", "🤖", "👽",
    ),
    R.string.stickers_hands to listOf(
        "👍", "👎", "👏", "🙌", "🙏", "💪", "👌", "🤞", "👋", "🤝", "👉", "👈", "👆", "👇",
        "🤟", "👀", "🗣️", "👑",
    ),
    R.string.stickers_signs to listOf(
        "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "💕", "💯", "🔥", "✨", "⭐",
        "💥", "💢", "💦", "💤", "💬", "❗", "❓", "✅", "❌", "➡️", "⬅️", "⬆️", "⬇️", "🚫",
    ),
    R.string.stickers_party to listOf(
        "🎉", "🎊", "🎂", "🎁", "🎈", "🏆", "🥇", "🎵", "🎶", "🎤", "🎬", "📷", "🎮", "⚽",
        "🏀", "🎯",
    ),
    R.string.stickers_food to listOf(
        "☕", "🍵", "🥤", "🍕", "🍔", "🍟", "🌮", "🥙", "🍰", "🍩", "🍪", "🍫", "🍓", "🍉",
        "🍋", "🍎",
    ),
    R.string.stickers_nature to listOf(
        "🐱", "🐶", "🐻", "🐼", "🦁", "🐸", "🦄", "🐝", "🦋", "🐢", "🌸", "🌹", "🌻", "🌈",
        "☀️", "🌙", "⚡", "❄️", "🌊", "🌍",
    ),
    R.string.stickers_travel to listOf(
        "✈️", "🚗", "🚲", "🛵", "🚀", "⛵", "🏖️", "🏔️", "🏠", "🗺️", "📍", "⏰", "💡", "💰",
        "📱", "💻",
    ),
)

/** Stickers are large titles of a single character, drawn with the emoji of the device. */
@Composable
fun StickerPanel(vm: EditorViewModel, modifier: Modifier = Modifier) {
    // Older devices do not have them all.
    val known = remember {
        val paint = Paint()
        stickers.map { (title, all) -> title to all.filter(paint::hasGlyph) }
    }
    Column(modifier.fillMaxWidth().background(Palette.Ground)) {
        PanelHead(R.string.stickers, vm::closePanel)
        LazyVerticalGrid(GridCells.Adaptive(52.dp), Modifier.weight(1f), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            for ((title, all) in known) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(title), Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp).semantics { heading() },
                        color = Palette.Dim, style = MaterialTheme.typography.labelLarge,
                    )
                }
                items(all) { sticker ->
                    Box(
                        Modifier.size(52.dp).clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) { vm.addSticker(sticker) },
                        contentAlignment = Alignment.Center,
                    ) { Text(sticker, fontSize = 30.sp) }
                }
            }
        }
    }
}
