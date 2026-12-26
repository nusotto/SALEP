package app.salep.editor.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Looper
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.salep.editor.core.Asset
import app.salep.editor.core.Command
import app.salep.editor.core.EditorSession
import app.salep.editor.core.FrameRate
import app.salep.editor.core.Kind
import app.salep.editor.core.Placement
import app.salep.editor.core.TextStyle
import app.salep.editor.core.TrackFlag
import app.salep.editor.core.Transition
import app.salep.editor.core.TransitionKind
import app.salep.editor.data.DamagedProject
import app.salep.editor.data.ProjectSummary
import app.salep.editor.freeSession
import app.salep.editor.media.Fonts
import app.salep.editor.media.MediaLibrary
import app.salep.editor.media.PreviewEngine
import app.salep.editor.ui.editor.EditorScreen
import app.salep.editor.ui.editor.EditorViewModel
import app.salep.editor.ui.editor.FilmChoice
import app.salep.editor.ui.editor.FilmForm
import app.salep.editor.ui.editor.Panel
import app.salep.editor.ui.editor.Spot
import app.salep.editor.ui.home.HomeScreen
import app.salep.editor.ui.home.NewProjectScreen
import app.salep.editor.ui.theme.SalepTheme
import java.io.File
import java.time.Duration
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Draws every screen into `app/build/screens`, in the sizes that lay out differently. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "tr-w400dp-h860dp-xhdpi")
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private object NoEngine : PreviewEngine {
        override val frame = 0L
        override val playing = false
        override fun setProject(session: EditorSession) = Unit
        override fun setSurface(surface: Surface?, width: Int, height: Int) = Unit
        override fun seek(frame: Long) = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun rest(on: Boolean) = Unit
        override fun release() = Unit
    }

    private object Shelf : MediaLibrary {
        override suspend fun open(uri: Uri): Asset? = null
        override suspend fun isFull() = false
        override suspend fun isMissing(asset: Asset) = asset.name.startsWith("eski")
        override suspend fun nameOf(uri: Uri) = uri.toString()
    }

    private fun shoot(name: String, act: () -> Unit = {}, type: String = "", content: @Composable () -> Unit) {
        compose.setContent { SalepTheme(content) }
        compose.runOnIdle(act)
        if (type.isNotEmpty()) compose.onNodeWithTag("time field").performTextInput(type)
        compose.waitForIdle()
        // Under a finger the timeline never comes to rest, so those screens turn the clock by hand.
        if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeBy(100)
        fun draw() = compose.runOnIdle {
            val window = compose.activity.window.decorView
            Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also { window.draw(Canvas(it)) }
        }
        // Once the playhead is at rest, drawing tells what the timeline needs, which then takes a moment to come.
        fun pass() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        pass()
        draw()
        pass()
        val image = draw()
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(file.length() > 5_000)
    }

    private fun editor(library: MediaLibrary = Shelf): EditorViewModel {
        Fonts.open(compose.activity)
        val rate = FrameRate(30_000, 1001)
        val session = freeSession("Boğaz turu", 1920, 1080, rate)
        fun asset(kind: Kind, name: String, seconds: Int) = session.apply(
            Command.AddAsset(Asset(kind = kind, uri = name, name = name, durationUs = seconds * 1_000_000L, width = 1920, height = 1080)),
        )!!
        fun put(asset: Int, second: Int) = session.apply(Command.InsertMedia(asset, null, rate.frameToSample(second * 30L)))!!
        put(asset(Kind.Audio, "ezgi.m4a", 14), 0)
        val clip = put(asset(Kind.Video, "vapur.mp4", 9), 0)
        session.apply(Command.Split(clip, rate.frameToSample(100)))
        put(asset(Kind.Video, "eski-iskele.mp4", 4), 9)
        put(asset(Kind.Image, "martı.jpg", 0), 4)
        session.apply(Command.InsertText(TextStyle("Boğaz'da bir gün"), null, rate.frameToSample(15)))
        return EditorViewModel(session, NoEngine, library) {}
    }

    @Test
    fun home() = shoot("home") {
        HomeScreen(
            listOf(
                ProjectSummary("a", "Boğaz turu", 1920, 1080, FrameRate(30_000, 1001), 1800),
                ProjectSummary("b", "Tarif: salep", 1080, 1920, FrameRate(30, 1), 1342),
                ProjectSummary("c", "Kare deneme", 1080, 1080, FrameRate(24_000, 1001), 0),
                DamagedProject("d"),
            ),
            {}, {}, { _, _ -> }, {}, {},
        )
    }

    @Test
    fun homeEmpty() = shoot("home-empty") { HomeScreen(emptyList(), {}, {}, { _, _ -> }, {}, {}) }

    @Test
    fun newProject() = shoot("new-project") { NewProjectScreen("Proje 4", {}, {}) }

    @Test
    fun editorIdle() {
        val vm = editor()
        shoot("editor", act = { vm.seek(120) }) { EditorScreen(vm, {}, {}) }
    }

    /** Stand-ins for what decoding gives: a bright and a dark landscape, and a song. */
    private object Scenes : MediaLibrary by Shelf {
        override suspend fun still(asset: Asset, us: Long, height: Int, exact: Boolean): Bitmap {
            val bitmap = Bitmap.createBitmap(height * 16 / 9, height, Bitmap.Config.ARGB_8888)
            val (wide, high) = bitmap.width.toFloat() to height.toFloat()
            fun paint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            val dark = us / 1_000_000 % 4 >= 2
            Canvas(bitmap).run {
                drawColor(if (dark) 0xFF1D2B45.toInt() else 0xFFF3C78A.toInt())
                drawCircle(wide * (0.2f + us % 4_000_000 / 6_000_000f), high * 0.35f, high * 0.16f, paint(if (dark) 0xFFE8E6D8.toInt() else 0xFFFFF4C9.toInt()))
                drawRect(0f, high * 0.68f, wide, high, paint(if (dark) 0xFF0E1626.toInt() else 0xFF3E7C8C.toInt()))
            }
            return bitmap
        }

        override suspend fun loudness(asset: Asset, from: Long, steps: Int) = ByteArray(steps) {
            val at = (from + it) / 100.0
            ((0.35 + 0.3 * abs(sin(at * 3.1)) + 0.3 * abs(sin(at * 17.0)) * abs(sin(at * 0.7))) * 255).toInt().toByte()
        }
    }

    @Test
    fun editorCanvas() {
        val vm = editor(Scenes)
        shoot("editor-canvas", act = { vm.seek(30); vm.setCanvas(1080, 1350); vm.open(Panel.Canvas) }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    @Config(qualifiers = "tr-w360dp-h640dp-xhdpi")
    fun film() {
        val view = editor().state.value
        shoot("film") { Box(Modifier.padding(24.dp)) { FilmForm(view, FilmChoice(edge = 1440), {}, {}, {}) } }
    }

    @Test
    fun editorArt() {
        val vm = editor(Scenes)
        val clip = vm.state.value.tracks.first { it.kind == Kind.Video }.clips[1].id
        shoot("editor-art", act = {
            vm.run(Command.SetSpeed(clip, 2000))
            vm.run(Command.SetKey(clip, vm.state.value.clip(clip)!!.startSample + 20_000, true))
            vm.seek(110)
        }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorArtSelected() {
        val vm = editor(Scenes)
        val clip = vm.state.value.tracks.first { it.kind == Kind.Video }.clips[1].id
        shoot("editor-art-selected", act = {
            vm.run(Command.SetKey(clip, vm.state.value.clip(clip)!!.startSample + 30_000, true))
            vm.seek(120)
            vm.select(clip)
            vm.timeline.zoom(2.4f)
        }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorSelected() {
        val vm = editor()
        shoot("editor-selected", act = {
            vm.seek(107)
            repeat(6) { vm.timeline.zoom(1.7f) }
            vm.select(vm.state.value.tracks[1].clips[1].id)
        }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorTyping() {
        val vm = editor()
        shoot("editor-typing", act = { vm.seek(120); vm.typeTime() }, type = "912") { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorText() {
        val vm = editor()
        shoot("editor-text", act = {
            vm.seek(30)
            vm.select(vm.state.value.tracks.last().clips[0].id)
            vm.open(Panel.Text)
        }) { EditorScreen(vm, {}, {}) }
    }

    /** Further down, with a font, an outline and a shadow. */
    @Test
    @Config(qualifiers = "tr-w411dp-h1600dp-xhdpi")
    fun editorTextWhole() {
        val vm = editor()
        val title = vm.state.value.tracks.last().clips[0]
        val style = title.style!!.copy(font = "pacifico", color = 0xFFF6D34B, outline = 60, outlineColor = 0xFFE2543E, shadow = 0x99000000)
        vm.run(Command.SetText(title.id, style))
        shoot("editor-text-whole", act = { vm.seek(30); vm.select(title.id); vm.open(Panel.Text) }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorMotion() = panel("editor-motion", Panel.Motion, Kind.Text)

    @Test
    @Config(qualifiers = "tr-w360dp-h640dp-xhdpi")
    fun editorMotionNarrow() = panel("editor-motion-narrow", Panel.Motion)

    @Test
    fun editorStickers() {
        val vm = editor()
        shoot("editor-stickers", act = { vm.seek(30); vm.open(Panel.Stickers) }) { EditorScreen(vm, {}, {}) }
    }

    /** Opens a panel for the first clip on the first track that holds [kind]. */
    private fun panel(name: String, panel: Panel, kind: Kind = Kind.Video) {
        val vm = editor()
        shoot(name, act = {
            vm.seek(30)
            vm.select(vm.state.value.tracks.first { it.kind == kind }.clips[0].id)
            vm.open(panel)
        }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorSpeed() = panel("editor-speed", Panel.Speed)

    @Test
    fun editorPlace() = panel("editor-place", Panel.Place)

    @Test
    fun editorCrop() = panel("editor-crop", Panel.Crop)

    @Test
    @Config(qualifiers = "tr-w360dp-h640dp-xhdpi")
    fun editorPlaceNarrow() = panel("editor-place-narrow", Panel.Place)

    @Test
    @Config(qualifiers = "tr-w360dp-h640dp-xhdpi")
    fun editorCropNarrow() = panel("editor-crop-narrow", Panel.Crop)

    @Test
    @Config(qualifiers = "tr-w860dp-h400dp-land-xhdpi")
    fun editorCropSideways() = panel("editor-crop-sideways", Panel.Crop)

    /** A turned picture with keys, as it is selected on the timeline and on the preview. */
    @Test
    fun editorPlaced() {
        val vm = editor()
        val clip = vm.state.value.tracks.first { it.kind == Kind.Video }.clips[0].id
        for ((frame, turn) in listOf(20L to 0, 40L to 150, 70L to -100)) {
            vm.run(Command.SetKey(clip, vm.state.value.rate.frameToSample(frame), true))
            vm.run(Command.SetPlacement(clip, Placement(scale = 600, rotation = turn), vm.state.value.rate.frameToSample(frame)))
        }
        shoot("editor-placed", act = {
            vm.seek(40)
            vm.select(clip)
            repeat(2) { vm.timeline.zoom(1.5f) }
        }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorSound() = panel("editor-sound", Panel.Sound, Kind.Audio)

    /** With a transition on the cut that the split makes. */
    private fun passing(): EditorViewModel = editor().also { vm ->
        val clip = vm.state.value.tracks.first { it.kind == Kind.Video }.clips[1].id
        vm.run(Command.SetTransition(clip, Transition(TransitionKind.Door, 45)))
        vm.editCut(clip)
    }

    @Test
    fun editorCuts() {
        val vm = passing()
        shoot("editor-cuts", act = { vm.closeCut(); vm.timeline.zoom(0.6f); vm.seek(140) }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorTransition() {
        val vm = passing()
        shoot("editor-transition") { EditorScreen(vm, {}, {}) }
    }

    @Test
    @Config(qualifiers = "tr-w400dp-h2400dp-xhdpi")
    fun editorTransitionsAll() {
        val vm = passing()
        shoot("editor-transitions-all") { EditorScreen(vm, {}, {}) }
    }

    @Test
    @Config(qualifiers = "tr-w360dp-h640dp-xhdpi")
    fun editorTransitionNarrow() {
        val vm = passing()
        shoot("editor-transition-narrow") { EditorScreen(vm, {}, {}) }
    }

    @Test
    @Config(qualifiers = "tr-w860dp-h400dp-land-xhdpi")
    fun editorTransitionSideways() {
        val vm = passing()
        shoot("editor-transition-sideways") { EditorScreen(vm, {}, {}) }
    }

    /** More layers than there is room for, some with names, and one on its way between two others. */
    private fun layered(): EditorViewModel {
        val vm = editor()
        fun add(kind: Kind, name: String, sound: Boolean = false): Int {
            val asset = vm.run(Command.AddAsset(Asset(kind = kind, uri = name, name = name, durationUs = 6_000_000, width = 1920, height = 1080, hasAudio = sound)))!!
            val clip = vm.run(Command.InsertMedia(asset, null, 0, over = true))!!
            return vm.state.value.trackOf(clip)!!.id
        }
        vm.run(Command.RenameTrack(add(Kind.Video, "röportaj.mp4", sound = true), "Röportaj"))
        vm.run(Command.RenameTrack(add(Kind.Image, "logo.png"), "Logo"))
        val hidden = add(Kind.Video, "martılar.mp4", sound = true)
        vm.setTrack(hidden, TrackFlag.Visible, false)
        return vm
    }

    @Test
    fun editorLayers() {
        val vm = layered()
        shoot("editor-layers", act = { vm.seek(60) }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    fun editorLayersDragging() {
        val vm = layered()
        val clip = vm.state.value.tracks.last { it.name == "Logo" }.clips.single()
        shoot("editor-layers-dragging", act = {
            compose.mainClock.autoAdvance = false
            vm.seek(60)
            vm.select(clip.id)
            vm.drag(clip, Spot.Between(3), clip.startSample + 24_000)
            // Out of the way of the side, where it would keep the timeline moving.
            vm.timeline.fingerX = 200f
        }) { EditorScreen(vm, {}, {}) }
    }

    /** The least room there is for the longest times. */
    @Test
    @Config(qualifiers = "tr-w360dp-h640dp-xhdpi")
    fun editorNarrow() {
        val vm = editor()
        val picture = vm.state.value.tracks.first { it.kind == Kind.Image }.clips.single()
        vm.run(Command.TrimEnd(picture.id, vm.state.value.rate.frameToSample(120_000)))
        shoot("editor-narrow", act = { vm.seek(111_111) }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    @Config(qualifiers = "tr-w860dp-h400dp-land-xhdpi")
    fun editorSideways() {
        val vm = editor()
        shoot("editor-sideways", act = { vm.seek(120) }) { EditorScreen(vm, {}, {}) }
    }

    @Test
    @Config(qualifiers = "tr-w1280dp-h800dp-land-hdpi")
    fun editorTablet() {
        val vm = editor()
        shoot("editor-tablet", act = { vm.seek(120) }) { EditorScreen(vm, {}, {}) }
    }
}
