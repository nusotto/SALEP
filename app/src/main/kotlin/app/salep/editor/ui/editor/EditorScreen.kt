package app.salep.editor.ui.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.salep.editor.R
import app.salep.editor.core.Command
import app.salep.editor.core.Kind
import app.salep.editor.core.ProjectView
import app.salep.editor.ui.label
import app.salep.editor.ui.theme.Icons
import app.salep.editor.ui.theme.Palette
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun EditorScreen(vm: EditorViewModel, onBack: () -> Unit, onExport: (() -> Unit)? = null) {
    val view by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pauseAndSave() }
    LaunchedEffect(vm.playing) {
        while (vm.playing) withFrameNanos { vm.follow() }
    }
    BackHandler(enabled = vm.panel != null, onBack = vm::closePanel)
    BackHandler(enabled = vm.typingTime, onBack = vm::stopTypingTime)
    BackHandler(enabled = vm.editedCut != EditorViewModel.NONE, onBack = vm::closeCut)

    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Ground).windowInsetsPadding(bars)) {
        // A phone held sideways has no height to share, so the picture moves beside the timeline.
        // The keyboard takes height too, but does not turn the phone.
        if (maxHeight < 480.dp && maxWidth > maxHeight) {
            Row(Modifier.imePadding()) {
                Column(Modifier.weight(0.8f)) {
                    TopBar(view.name, view.durationFrames > 0, onBack, onExport)
                    Preview(vm, view, Modifier.weight(1f))
                    Transport(vm, view)
                }
                Workbench(vm, view, Modifier.weight(1.2f))
            }
        } else {
            Column(Modifier.imePadding()) {
                TopBar(view.name, view.durationFrames > 0, onBack, onExport)
                Preview(vm, view, Modifier.weight(1f))
                Transport(vm, view)
                Workbench(vm, view, Modifier.weight(1.1f))
            }
        }
    }
}

@Composable
private fun Workbench(vm: EditorViewModel, view: ProjectView, modifier: Modifier) {
    val clip = view.clip(vm.selected)
    val cut = view.clip(vm.editedCut)?.cut
    val panel = vm.panel
    Column(modifier) {
        if (panel != null && panel.fits(view, clip)) {
            val space = Modifier.weight(1f)
            when (panel) {
                Panel.Text -> TextPanel(vm, view, clip!!, clip.style!!, space)
                Panel.Speed -> SpeedPanel(vm, view, clip!!, space)
                Panel.Sound -> SoundPanel(vm, clip!!, space)
                Panel.Place -> {
                    Overview(vm, view)
                    PlacePanel(vm, view, clip!!, space)
                }
                Panel.Motion -> MotionPanel(vm, view, clip!!, space)
                Panel.Crop -> CropPanel(vm, clip!!, view.asset(clip.asset)!!, space)
                Panel.Stickers -> StickerPanel(vm, space)
                Panel.Canvas -> CanvasPanel(vm, view, space)
            }
            NoticeStrip(vm)
        } else if (cut != null) {
            TransitionPanel(vm, view, cut, Modifier.weight(1f))
            NoticeStrip(vm)
        } else {
            Overview(vm, view)
            Timeline(vm, view, Modifier.weight(1f))
            NoticeStrip(vm)
            Toolbar(vm, view)
        }
    }
}

@Composable
private fun TopBar(name: String, canExport: Boolean, onBack: () -> Unit, onExport: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.Back, stringResource(R.string.back)) }
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onExport != null) TextButton(onExport, Modifier.testTag("export"), enabled = canExport) { Text(stringResource(R.string.export)) }
    }
}

@Composable
private fun Preview(vm: EditorViewModel, view: ProjectView, modifier: Modifier) {
    val largest = remember { Largest() }
    Box(modifier.fillMaxWidth().background(Palette.Well), contentAlignment = Alignment.Center) {
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val ratio = view.width / view.height.toFloat()
            AndroidExternalSurface(
                Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = maxWidth / maxHeight > ratio),
                surfaceSize = largest.of(IntSize(constraints.maxWidth, constraints.maxHeight), ratio),
            ) {
                onSurface { surface, width, height ->
                    vm.setSurface(surface, width, height)
                    surface.onChanged { w, h -> vm.setSurface(this, w, h) }
                    surface.onDestroyed { vm.setSurface(null, 0, 0) }
                }
            }
        }
        PreviewFrame(vm, view)
    }
}

/**
 * How large the engine draws a film: as large as there has ever been room for it. When the keyboard takes some of that,
 * the system shows the picture smaller, and the window need not be opened again for every step the keyboard makes.
 */
internal class Largest {
    private var ratio = 0f
    private var size = IntSize.Zero

    fun of(room: IntSize, ratio: Float): IntSize {
        val now = if (room.width > room.height * ratio) {
            IntSize((room.height * ratio).roundToInt(), room.height)
        } else {
            IntSize(room.width, (room.width / ratio).roundToInt())
        }
        if (ratio != this.ratio || now.width > size.width || now.height > size.height) size = now
        this.ratio = ratio
        return size
    }
}

@Composable
private fun Transport(vm: EditorViewModel, view: ProjectView) {
    val canGoBack by remember(vm) { derivedStateOf { vm.playhead > 0 } }
    val canGoOn by remember(vm, view.durationFrames) { derivedStateOf { vm.playhead < view.durationFrames } }
    Row(Modifier.fillMaxWidth().testTag("timecode bar").padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { PlayheadTime(vm, view, Modifier.padding(start = 2.dp)) }
        StepButton(Icons.StepBack, stringResource(R.string.playhead_back), canGoBack) { vm.seek(vm.playhead - 1) }
        IconButton(vm::togglePlay, enabled = view.durationFrames > 0) {
            Icon(
                if (vm.playing) Icons.Pause else Icons.Play,
                stringResource(if (vm.playing) R.string.pause else R.string.play),
                Modifier.size(30.dp),
            )
        }
        StepButton(Icons.StepForward, stringResource(R.string.playhead_forward), canGoOn) { vm.seek(vm.playhead + 1) }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
            IconButton(vm::undo, enabled = view.canUndo) { Icon(Icons.Undo, stringResource(R.string.undo)) }
            IconButton(vm::redo, enabled = view.canRedo) { Icon(Icons.Redo, stringResource(R.string.redo)) }
        }
    }
}

private val pictures = arrayOf("video/*", "image/*")

@Composable
private fun NoticeStrip(vm: EditorViewModel) {
    val notice = vm.notice ?: return
    LaunchedEffect(notice) {
        delay(4_000)
        vm.dismissNotice()
    }
    Text(
        stringResource(notice.text, notice.name),
        Modifier.fillMaxWidth().background(Palette.Raised).clickable(onClick = vm::dismissNotice)
            .padding(horizontal = 16.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun Toolbar(vm: EditorViewModel, view: ProjectView) {
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addMedia(it) }
    val pickLayer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addMedia(it, over = true) }
    val clip = view.clip(vm.selected)
    val track = view.trackOf(vm.selected)
    Row(
        Modifier.fillMaxWidth().background(Palette.Ground).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        if (clip == null || track == null) {
            Tool(Icons.Picture, R.string.add_media_short, R.string.add_media) { pickMedia.launch(pictures) }
            Tool(Icons.Layer, R.string.add_layer_short, R.string.add_layer) { pickLayer.launch(pictures) }
            Tool(Icons.Sound, R.string.add_sound_short, R.string.add_sound) { pickMedia.launch(arrayOf("audio/*")) }
            val text = stringResource(R.string.new_text)
            Tool(Icons.Text, R.string.add_text_short, R.string.add_text) { vm.addText(text) }
            Tool(Icons.Sticker, R.string.sticker, R.string.add_sticker) { vm.open(Panel.Stickers) }
            Tool(Icons.Canvas, R.string.canvas, R.string.canvas) { vm.open(Panel.Canvas) }
            AddTrack(vm)
        } else {
            if (clip.style != null) Tool(Icons.Pencil, R.string.edit_text_short, R.string.edit_text) { vm.open(Panel.Text) }
            Tool(Icons.Split, R.string.split, R.string.split, onClick = vm::split)
            Tool(Icons.Trash, R.string.delete, R.string.delete_clip, onClick = vm::deleteSelected)
            if (view.hasSpeed(clip)) Tool(Icons.Speed, R.string.speed, R.string.speed) { vm.open(Panel.Speed) }
            if (view.hasSound(clip)) Tool(Icons.Speaker, R.string.sound, R.string.volume) { vm.open(Panel.Sound) }
            if (view.kindOf(clip) != Kind.Audio) {
                Tool(Icons.Place, R.string.place, R.string.place) { vm.open(Panel.Place) }
                Tool(Icons.Motion, R.string.motion, R.string.motion) { vm.open(Panel.Motion) }
                val on by remember(vm, clip) { derivedStateOf { vm.isOnKey(clip) } }
                Tool(if (on) Icons.KeyOn else Icons.Key, R.string.key, if (on) R.string.key_drop else R.string.key_put, onClick = vm::toggleKey)
            }
            if (view.kindOf(clip).isPicture) Tool(Icons.Crop, R.string.crop, R.string.crop) { vm.open(Panel.Crop) }
            Tool(Icons.Copy, R.string.duplicate, R.string.duplicate, onClick = vm::duplicate)
            if (view.kindOf(clip) == Kind.Video && clip.speed > 0) {
                Tool(Icons.Freeze, R.string.freeze, R.string.freeze, onClick = vm::freeze)
                // A silent video may have given its sound away already.
                if (view.hasSound(clip) && clip.sound.volume > 0) {
                    Tool(Icons.Detach, R.string.detach_sound, R.string.detach_sound, onClick = vm::detachSound)
                }
            }
            if (view.cutsOf(clip.id).isNotEmpty()) {
                Tool(Icons.Transition, R.string.transition, R.string.transition_of_clip, onClick = vm::editNearestCut)
            }
            // Clips that hold together have no room to move by a little.
            if (!(track.main && view.magnet)) Nudges(vm, track.sampleAccurate)
        }
    }
}

@Composable
private fun Nudges(vm: EditorViewModel, fine: Boolean) {
    Tool(
        Icons.StepBack,
        if (fine) R.string.ms_back_short else R.string.frame_back_short,
        if (fine) R.string.ms_back else R.string.frame_back,
    ) { vm.nudge(-1) }
    Tool(
        Icons.StepForward,
        if (fine) R.string.ms_forward_short else R.string.frame_forward_short,
        if (fine) R.string.ms_forward else R.string.frame_forward,
    ) { vm.nudge(1) }
}

@Composable
private fun AddTrack(vm: EditorViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        Tool(Icons.Track, R.string.add_track_short, R.string.add_track) { open = true }
        DropdownMenu(open, onDismissRequest = { open = false }, containerColor = Palette.Raised) {
            for (kind in Kind.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(kind.label)) },
                    onClick = {
                        open = false
                        vm.run(Command.AddTrack(kind))
                    },
                    leadingIcon = { Box(Modifier.size(12.dp).background(Palette.of(kind), MaterialTheme.shapes.extraSmall)) },
                )
            }
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, text: Int, description: Int, onClick: () -> Unit) {
    val spoken = stringResource(description)
    Column(
        Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken }
            .widthIn(min = 68.dp).heightIn(min = 60.dp).padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(24.dp))
        Text(stringResource(text), Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelSmall, softWrap = false)
    }
}
