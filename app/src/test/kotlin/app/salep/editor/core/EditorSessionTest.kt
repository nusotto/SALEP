package app.salep.editor.core

import app.salep.editor.freeSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs against the real Rust core, built for this computer. */
@RunWith(RobolectricTestRunner::class)
class EditorSessionTest {
    private val ntsc = FrameRate(30_000, 1001)
    private val style = TextStyle(text = "Şekerli salep ☕👋")

    private fun session(rate: FrameRate = FrameRate(30, 1)) = freeSession("Deneme", 1920, 1080, rate)

    private fun video(us: Long = 2_000_000) =
        Asset(kind = Kind.Video, uri = "content://v", name = "v.mp4", durationUs = us, width = 1920, height = 1080, hasAudio = true)

    @Test
    fun `new project keeps its canvas`() {
        val view = session(ntsc).state.value
        assertEquals("Deneme", view.name)
        assertEquals(1920 to 1080, view.width to view.height)
        assertEquals(ntsc, view.rate)
        assertTrue(view.quantize)
        assertTrue(view.tracks.isEmpty())
    }

    @Test
    fun `an edit keeps what it did not touch`() {
        val s = session()
        val asset = s.apply(Command.AddAsset(video()))!!
        val clip = s.apply(Command.InsertMedia(asset, null, 0))!!
        val next = s.apply(Command.InsertMedia(asset, s.state.value.trackOf(clip)!!.id, s.rate.frameToSample(60)))!!
        val title = s.apply(Command.InsertText(style, null, 0))!!

        fun touchesTheClipAlone(edit: () -> Unit) {
            val before = s.state.value
            edit()
            val after = s.state.value
            assertNotSame(before.clip(clip), after.clip(clip))
            assertSame(before.clip(next), after.clip(next))
            assertSame(before.trackOf(title), after.trackOf(title))
            assertSame(before.assets, after.assets)
        }
        touchesTheClipAlone { s.apply(Command.SetSound(clip, Sound(volume = 500))) }
        assertEquals(500, s.state.value.clip(clip)!!.sound.volume)
        touchesTheClipAlone { s.undo() }
        assertEquals(1000, s.state.value.clip(clip)!!.sound.volume)
        touchesTheClipAlone { s.redo() }
        assertEquals(500, s.state.value.clip(clip)!!.sound.volume)
    }

    @Test
    fun `every transition crosses the bridge`() {
        val s = session()
        val clip = s.apply(Command.InsertMedia(s.apply(Command.AddAsset(video()))!!, null, 0))!!
        assertNull(s.state.value.clip(clip)!!.cut)
        val right = s.apply(Command.Split(clip, s.rate.frameToSample(20)))!!
        fun cut() = s.state.value.clip(right)!!.cut!!
        assertEquals(CutView(longest = 20), cut())
        assertEquals(32, TransitionKind.entries.size)
        for (kind in TransitionKind.entries) {
            s.apply(Command.SetTransition(right, Transition(kind, 10)))
            assertEquals(PlayedTransition(kind, 10, 15 * 1600L, 25 * 1600L), cut().transition)
        }
        s.apply(Command.SetTransition(right, null))
        assertNull(cut().transition)
        s.apply(Command.SetTransitions(s.state.value.trackOf(right)!!.id, Transition(TransitionKind.Melt, 4)))
        assertEquals(TransitionKind.Melt, cut().transition!!.kind)
    }

    @Test
    fun `every command crosses the bridge`() {
        val s = session()
        val asset = s.apply(Command.AddAsset(video()))!!
        val clip = s.apply(Command.InsertMedia(asset, null, 0))!!
        val title = s.apply(Command.InsertText(style, null, 0))!!
        val track = s.state.value.trackOf(clip)!!.id
        val other = s.apply(Command.AddTrack(Kind.Image))!!
        // With a name it stays when its last clip leaves.
        s.apply(Command.RenameTrack(track, "Deniz"))
        assertEquals("Deniz", s.state.value.tracks.single { it.id == track }.name)
        s.apply(Command.MoveClip(clip, other, s.rate.frameToSample(5)))
        assertEquals(other, s.state.value.trackOf(clip)!!.id)
        s.apply(Command.TrimStart(clip, s.rate.frameToSample(8)))
        s.apply(Command.TrimEnd(clip, s.rate.frameToSample(40)))
        assertEquals(8 * 1600L to 40 * 1600L, s.state.value.clip(clip)!!.let { it.startSample to it.endSample })
        val right = s.apply(Command.Split(clip, s.rate.frameToSample(20)))!!
        assertEquals(20 * 1600L, s.state.value.clip(right)!!.startSample)
        s.apply(Command.Nudge(right, 1))
        s.apply(Command.DeleteClip(right))
        assertNull(s.state.value.clip(right))
        s.apply(Command.SetText(title, style.copy(bold = true, align = Align.End)))
        s.apply(Command.SetPlacement(title, Placement(100, 200, 700, 450, 800), 0))
        s.state.value.clip(title)!!.let {
            assertEquals("Şekerli salep ☕👋", it.style!!.text)
            assertTrue(it.style!!.bold)
            assertEquals(Placement(100, 200, 700, 450, 800), it.placement)
        }
        s.apply(Command.MoveTrack(track, 2))
        assertEquals(track, s.state.value.tracks.last().id)
        s.apply(Command.SetTrack(track, TrackFlag.Muted, true))
        assertTrue(s.state.value.tracks.last().muted)
        s.apply(Command.RemoveTrack(track))
        s.apply(Command.SetQuantize(false))
        s.apply(Command.UpdateComposition(Composition(1080, 1920, ntsc)))
        s.state.value.let {
            assertEquals(2, it.tracks.size)
            assertFalse(it.quantize)
            assertEquals(1080, it.width)
            assertEquals(ntsc, it.rate)
        }
    }

    @Test
    fun `a clip gets a track of its own across the bridge`() {
        val s = session()
        val clip = s.apply(Command.InsertMedia(s.apply(Command.AddAsset(video()))!!, null, 0))!!
        s.apply(Command.InsertText(style, null, 0))
        val from = s.state.value.trackOf(clip)!!.id
        val at = s.resolveLift(clip, 2, s.rate.frameToSample(5) + 3)
        assertEquals(s.rate.frameToSample(5), at)
        s.apply(Command.LiftClip(clip, 2, at!!))
        s.state.value.let {
            assertEquals(clip, it.tracks.last().clips.single().id)
            assertEquals(at, it.clip(clip)!!.startSample)
            assertTrue("the track it leaves empty goes", it.tracks.none { t -> t.id == from })
        }
        s.apply(Command.SetTrack(s.state.value.trackOf(clip)!!.id, TrackFlag.Locked, true))
        assertNull(s.resolveLift(clip, 0, 0))
    }

    @Test
    fun `how a clip looks and moves crosses the bridge`() {
        val s = session()
        val clip = s.apply(Command.InsertMedia(s.apply(Command.AddAsset(video()))!!, null, 0))!!
        val title = s.apply(Command.InsertText(style, null, 0))!!
        fun view(id: Int = clip) = s.state.value.clip(id)!!
        for (at in listOf(5L, 20L)) s.apply(Command.SetKey(clip, s.rate.frameToSample(at), true))
        assertEquals(listOf(5 * 1600L, 20 * 1600L), view().keys)
        s.apply(Command.SetKey(clip, s.rate.frameToSample(5), false))
        assertEquals(listOf(20 * 1600L), view().keys)
        s.apply(Command.SetCrop(clip, Crop(100, 200, 300, 400)))
        assertEquals(Crop(100, 200, 300, 400), view().crop)
        s.apply(Command.SetMirror(clip, true))
        assertTrue(view().mirror)
        for (kind in MoveKind.entries) {
            val motion = Motion(enter = Move(kind, 10), leave = Move(kind, 12))
            s.apply(Command.SetMotion(title, motion))
            assertEquals(motion, view(title).motion)
        }
        for (kind in CycleKind.entries) {
            s.apply(Command.SetMotion(clip, Motion(cycle = Cycle(kind, 30))))
            assertEquals(Motion(cycle = Cycle(kind, 30)), view().motion)
        }
        s.apply(Command.SetMotion(clip, Motion()))
        assertEquals(Motion(), view().motion)
    }

    @Test
    fun `clip tools cross the bridge`() {
        val s = session()
        val clip = s.apply(Command.InsertMedia(s.apply(Command.AddAsset(video()))!!, null, 0))!!
        s.apply(Command.SetSpeed(clip, 2000))
        assertEquals(2000 to 30 * 1600L, s.state.value.clip(clip)!!.let { it.speed to it.endSample })
        val sound = Sound(500, 4800, 9600)
        s.apply(Command.SetSound(clip, sound))
        assertEquals(sound, s.state.value.clip(clip)!!.sound)
        val detached = s.apply(Command.DetachSound(clip))!!
        assertEquals(Sound(volume = 0), s.state.value.clip(clip)!!.sound)
        assertEquals(sound, s.state.value.clip(detached)!!.sound)
        assertEquals(Kind.Audio, s.state.value.trackOf(detached)!!.kind)
        s.apply(Command.DeleteClip(detached))
        val still = s.apply(Command.Freeze(clip, s.rate.frameToSample(10)))!!
        assertEquals(0, s.state.value.clip(still)!!.speed)
        val copy = s.apply(Command.Duplicate(clip))!!
        assertEquals(10 * 1600L, s.state.value.clip(copy)!!.startSample)
    }

    @Test
    fun `where a clip lies crosses the bridge`() {
        val s = session()
        val clip = s.apply(Command.InsertMedia(s.apply(Command.AddAsset(video()))!!, null, 0))!!
        assertEquals(CanvasBox(0f, 0f, 1920f, 1080f, 0f), s.outline(clip, 0))
        s.apply(Command.SetKey(clip, 0, true))
        s.apply(Command.SetPlacement(clip, Placement(x = 750, scale = 500, rotation = 900), s.rate.frameToSample(20)))
        val half = s.rate.frameToSample(10)
        assertEquals(Placement(x = 625, scale = 750, rotation = 450), s.placementAt(clip, half))
        assertEquals(CanvasBox(1200f - 720f, 540f - 405f, 1440f, 810f, 45f), s.outline(clip, half))

        // Only the one who draws a text knows how large it is.
        val title = s.apply(Command.InsertText(style, null, 0))!!
        assertEquals(CanvasBox(960f - 100f, 540f - 30f, 200f, 60f, 0f), s.outline(title, 0, textWidth = 200, textHeight = 60))

        val sound = s.apply(Command.DetachSound(clip))!!
        assertNull(s.outline(sound, 0))
        assertNull(s.placementAt(sound, 0))
        assertNull("there is no such clip", s.placementAt(999, 0))
    }

    @Test
    fun `the view tells where a clip begins in its file`() {
        val s = session()
        val clip = s.apply(Command.InsertMedia(s.apply(Command.AddAsset(video()))!!, null, 0))!!
        val right = s.apply(Command.Split(clip, s.rate.frameToSample(15)))!!
        assertEquals(0L to 500_000L, s.state.value.clip(clip)!!.sourceUs to s.state.value.clip(right)!!.sourceUs)
    }

    @Test
    fun `the main track holds together`() {
        val s = EditorSession.create("Deneme", 1920, 1080, FrameRate(30, 1))
        val asset = s.apply(Command.AddAsset(video()))!!
        val (first, second) = List(2) { s.apply(Command.InsertMedia(asset, null, it * 999_999L))!! }
        val main = s.state.value.trackOf(first)!!
        assertTrue(s.state.value.magnet && main.main)
        assertEquals(60 * 1600L, s.state.value.clip(second)!!.startSample)
        val above = s.apply(Command.InsertMedia(asset, null, 0, over = true))!!
        assertFalse(s.state.value.trackOf(above)!!.main)
        // An edge can go to the left of the start, but nothing is possible for a clip that is not there.
        s.apply(Command.TrimStart(first, 1600L * 10))
        assertEquals(-1600L * 4, s.resolveTrim(first, false, -1600L * 4))
        assertNull(s.resolveTrim(999, false, 0))
        assertEquals(0L, s.resolveMove(second, main.id, 0))
        s.apply(Command.SetMagnet(false))
        assertTrue(s.state.value.tracks.none { it.main })
    }

    @Test
    fun `refusals arrive with their reason and change nothing`() {
        val s = session()
        val clip = s.apply(Command.InsertText(style, null, 0))!!
        val track = s.state.value.trackOf(clip)!!.id
        s.apply(Command.SetTrack(track, TrackFlag.Locked, true))
        val before = s.state.value
        val e = assertThrows(EditException::class.java) { s.apply(Command.DeleteClip(clip)) }
        assertEquals("locked", e.code)
        assertEquals(before, s.state.value)
        assertNull(s.resolveMove(clip, track, 0))
    }

    @Test
    fun `resolving a drag previews the landing without touching the project`() {
        val s = session()
        val clip = s.apply(Command.InsertText(style, null, 0))!!
        val track = s.state.value.trackOf(clip)!!.id
        val before = s.state.value
        assertEquals(1600L * 7, s.resolveMove(clip, track, 1600L * 7 + 500))
        assertEquals(1600L * 4, s.resolveTrim(clip, false, 1600L * 4 - 3))
        assertEquals(1600L * 95, s.resolveTrim(clip, true, 1600L * 95 + 3))
        assertEquals(before, s.state.value)
    }

    @Test
    fun `undo and redo follow the state`() {
        val s = session()
        s.apply(Command.AddTrack(Kind.Audio))
        assertTrue(s.state.value.canUndo)
        s.undo()
        assertTrue(s.state.value.tracks.isEmpty())
        assertTrue(s.state.value.canRedo)
        s.redo()
        assertEquals(1, s.state.value.tracks.size)
    }

    @Test
    fun `saved projects open again`() {
        val s = session(ntsc)
        s.apply(Command.InsertText(style, null, 0))
        val again = EditorSession.load(s.save())
        assertEquals(s.state.value.tracks, again.state.value.tracks)
        assertFalse(again.state.value.canUndo)
    }

    @Test
    fun `damaged files are refused, not crashed on`() {
        for (bad in listOf("", "{", "null", """{"version":1}""", """{"version":99,"project":{}}""")) {
            assertThrows(bad, ProjectLoadException::class.java) { EditorSession.load(bad) }
        }
    }

    @Test
    fun `frame positions come from the core`() {
        assertEquals(1601L, ntsc.frameToSample(1))
        for (rate in FrameRate.Presets) {
            for (f in longArrayOf(0, 1, 29, 1_000_003)) assertEquals(f, rate.sampleToFrame(rate.frameToSample(f)))
        }
        assertEquals(1920 to 1080, canvasSize(1080, 16, 9))
        assertEquals(1080 to 1350, canvasSize(1080, 4, 5))
    }

    @Test
    fun `timecode counts frames`() {
        assertEquals("00:00:00", FrameRate(30, 1).timecode(0))
        assertEquals("00:04:12", FrameRate(30, 1).timecode(4 * 30 + 12))
        assertEquals("01:00:00", ntsc.timecode(1800))
        assertEquals("1:00:00:05", FrameRate(25, 1).timecode(25 * 3600 + 5))
    }

    @Test
    fun `figures fill a timecode from the right`() {
        val rate = FrameRate(30, 1)
        assertEquals(0L, rate.frameAt(""))
        assertEquals(7L, rate.frameAt("7"))
        assertEquals(4L * 30 + 12, rate.frameAt("412"))
        assertEquals(4L * 30 + 12, rate.frameAt("000412"))
        // More than fits counts on: ninety seconds are a minute and a half.
        assertEquals(90L * 30, rate.frameAt("9000"))
        assertEquals(45L, rate.frameAt("45"))
        for (r in FrameRate.Presets) for (frame in longArrayOf(0, 1, 59, 1800, 123_456, 7_000_001)) {
            assertEquals(frame, r.frameAt(r.timecode(frame).replace(":", "")))
        }
    }
}
