package `is`.xyz.mpv

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.content.ContentValues
import android.content.Intent
import android.content.ActivityNotFoundException
import android.app.ActivityManager
import android.app.Activity
import android.app.Instrumentation
import android.content.pm.ActivityInfo
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import android.os.Environment
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.provider.Settings
import android.preference.PreferenceManager
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class PlaybackIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var directory: File
    private var scenario: ActivityScenario<MPVActivity>? = null

    @Before fun prepare() {
        context.getSharedPreferences("playback_history", Context.MODE_PRIVATE).edit().clear().commit()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear()
            .putString("background_play", "never").putBoolean("hardware_decoding", false).commit()
        File(context.filesDir, "mpv.conf").delete()
        directory = File(context.cacheDir, "playback-integration").apply { mkdirs() }
        listOf("a.mkv", "B.mkv", "c.mkv").forEach { name ->
            instrumentation.context.assets.open("playback.mkv").use { input ->
                File(directory, name).outputStream().use { input.copyTo(it) }
            }
        }
    }

    @After fun cleanup() {
        close()
        directory.listFiles()?.forEach { it.delete() }
        directory.delete()
    }

    private fun open(path: String = File(directory, "B.mkv").path, resume: Double? = null) {
        val intent = Intent(context, MPVActivity::class.java).putExtra("filepath", path)
        resume?.let { intent.putExtra("resume_position", it) }
        scenario = ActivityScenario.launch(intent)
        await { (MPVLib.getPropertyInt("track-list/count") ?: 0) >= 7 &&
            MPVLib.getPropertyDouble("duration")?.let { it > 29 } == true }
        MPVLib.setPropertyBoolean("pause", true)
        // FILE_LOADED is processed on mpv's event thread after tracks first become available.
        await { BackgroundPlaybackService.canNavigate &&
            PlaybackHistory(context).read(MPVLib.getPropertyString("path") ?: "")?.audio != null }
    }

    private fun close() {
        scenario?.close()
        scenario = null
    }

    private fun await(description: () -> String = { "playback state" }, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15000
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) fail("Timed out waiting for ${description()}")
            SystemClock.sleep(50)
        }
    }

    private fun seek(seconds: Double) {
        MPVLib.command(arrayOf("seek", seconds.toString(), "absolute+exact"))
        await { kotlin.math.abs((MPVLib.getPropertyDouble("time-pos") ?: -100.0) - seconds) < 0.5 }
    }

    private fun remote(next: Boolean) {
        await(description = { "enabled ${if (next) "next" else "previous"} control" }) {
            var enabled = false
            scenario!!.onActivity {
                enabled = it.findViewById<View>(if (next) R.id.nextBtn else R.id.prevBtn).isEnabled
            }
            enabled
        }
        instrumentation.sendKeyDownUpSync(if (next) KeyEvent.KEYCODE_MEDIA_NEXT
            else KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    private fun focusToolbarButton(id: Int) {
        await {
            var focused = false
            if (scenario!!.state == Lifecycle.State.RESUMED)
                scenario!!.onActivity { focused = it.window.decorView.hasWindowFocus() }
            focused
        }
        var visible = false
        scenario!!.onActivity { visible = it.findViewById<View>(R.id.controls).isShown }
        if (visible) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await {
            var hidden = false
            scenario!!.onActivity { hidden = !it.findViewById<View>(R.id.controls).isShown }
            hidden
        }
        instrumentation.waitForIdleSync()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        var state = ""
        await(description = { "Play button ready: $state" }) {
            var ready = false
            scenario!!.onActivity {
                ready = !it.findViewById<View>(R.id.controls).isLayoutRequested &&
                    it.findViewById<View>(R.id.playBtn).hasFocus()
                state = "focus=${it.currentFocus?.id}, shown=${it.findViewById<View>(R.id.controls).isShown}"
            }
            ready
        }
        repeat(6) {
            var focused = false
            scenario!!.onActivity { focused = it.findViewById<View>(id).hasFocus() }
            if (focused) return
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        }
        scenario!!.onActivity { assertTrue(it.findViewById<View>(id).hasFocus()) }
    }

    @Test fun smartTracksPreferEnglishAndFullSimplifiedChinese() {
        open()
        await { MPVLib.getPropertyInt("aid") == 2 && MPVLib.getPropertyInt("sid") == 4 }
    }

    @Test fun existingLanguageSettingsTakePrecedence() {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString("default_audio_language", "zho")
            .putString("default_subtitle_language", "eng").commit()
        open()
        assertEquals(1, MPVLib.getPropertyInt("aid"))
        assertEquals(1, MPVLib.getPropertyInt("sid"))
    }

    @Test fun explicitMpvConfigurationCanDisableSubtitles() {
        File(context.filesDir, "mpv.conf").writeText(
            "sid=no\nalang=zho\nslang=eng\nsub-color='#AABBCC'\nsecondary-sub-ass-override=strip\n")
        try {
            open()
            assertEquals(1, MPVLib.getPropertyInt("aid"))
            assertEquals("no", MPVLib.getPropertyString("sid"))
            assertEquals(Color.rgb(170, 187, 204),
                Color.parseColor(MPVLib.getPropertyString("sub-color")!!))
            assertEquals("strip", MPVLib.getPropertyString("secondary-sub-ass-override"))
        } finally {
            File(context.filesDir, "mpv.conf").delete()
        }
    }

    private fun subtitlePixels(name: String): IntArray {
        val file = File(directory, "$name.png")
        MPVLib.command(arrayOf("screenshot-to-file", file.path, "subtitles"))
        await(description = { "rendered subtitle screenshot $name" }) { file.length() > 0 }
        val bitmap = BitmapFactory.decodeFile(file.path) ?: error("Cannot decode subtitle screenshot")
        return IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            bitmap.recycle()
        }
    }

    @Test fun plainSubtitlesRenderDarkerOnBothTracksWithoutChangingTheVideo() {
        open()
        seek(5.0)
        MPVLib.setPropertyString("osd-level", "0")
        for (secondary in listOf(false, true)) {
            MPVLib.setPropertyString("sid", if (secondary) "no" else "4")
            MPVLib.setPropertyString("secondary-sid", if (secondary) "4" else "no")
            SystemClock.sleep(300)
            val defaultPeak = subtitlePixels("default-$secondary").maxOf { Color.red(it) }
            MPVLib.setPropertyString("sub-color", "#FFFFFF")
            // Paused subtitle changes are redrawn asynchronously by the video output.
            SystemClock.sleep(300)
            val white = subtitlePixels("white-$secondary")
            MPVLib.setPropertyString("sub-color", "#CCCCCC")
            SystemClock.sleep(300)
            val gray = subtitlePixels("gray-$secondary")
            val whitePeak = white.maxOf { Color.red(it) }
            val grayPeak = gray.maxOf { Color.red(it) }
            assertTrue("No rendered white subtitles: $whitePeak", whitePeak >= 150)
            assertTrue("Text not dimmed: white=$whitePeak gray=$grayPeak",
                grayPeak > 50 && grayPeak <= whitePeak * 0.85 && whitePeak - grayPeak >= 20)
            assertEquals("Default subtitle style differs from the intended gray", grayPeak, defaultPeak)
            assertTrue(gray.count { Color.red(it) > 40 } > 20)
            assertEquals("Video changed outside subtitles", white.first(), gray.first())
        }
    }

    @Test fun authoredAssColorsArePreservedForPrimaryAndSecondarySubtitles() {
        open()
        seek(5.0)
        MPVLib.setPropertyString("osd-level", "0")
        val ass = File(directory, "authored.ass")
        ass.writeText("""
            [Script Info]
            ScriptType: v4.00+
            PlayResX: 640
            PlayResY: 360
            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,sans-serif,36,&H0000FF00,&H0000FF00,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,0,2,10,10,10,1
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:00.00,0:00:30.00,Default,,0,0,0,,Authored green subtitle
        """.trimIndent())
        MPVLib.command(arrayOf("sub-add", ass.path, "select"))
        await { MPVLib.getPropertyInt("track-list/count") == 8 }
        val sid = MPVLib.getPropertyInt("sid")!!
        for (secondary in listOf(false, true)) {
            MPVLib.setPropertyString("secondary-sid", "no")
            MPVLib.setPropertyString("sid", if (secondary) "no" else sid.toString())
            MPVLib.setPropertyString("secondary-sid", if (secondary) sid.toString() else "no")
            SystemClock.sleep(300)
            val pixels = subtitlePixels("ass-$secondary")
            assertTrue("ASS green replaced on secondary=$secondary",
                pixels.count { Color.green(it) > 100 && Color.green(it) > Color.red(it) * 2 &&
                    Color.green(it) > Color.blue(it) * 2 } > 20)
        }
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        fun checkbox() = automation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByViewId("${context.packageName}:id/assComfort")
            ?.singleOrNull()
        fun openStyle() {
            focusToolbarButton(R.id.subDelayBtn)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await(description = { "ASS comfort checkbox" }) { checkbox()?.isVisibleToUser == true }
        }
        openStyle()
        assertFalse(checkbox()!!.isChecked)
        assertTrue(checkbox()!!.performAction(
            android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await { MPVLib.getPropertyString("secondary-sub-ass-override") == "force" }
        for (secondary in listOf(false, true)) {
            MPVLib.setPropertyString("secondary-sid", "no")
            MPVLib.setPropertyString("sid", if (secondary) "no" else sid.toString())
            MPVLib.setPropertyString("secondary-sid", if (secondary) sid.toString() else "no")
            SystemClock.sleep(300)
            val pixels = subtitlePixels("ass-soft-$secondary")
            assertTrue("ASS color not softened on secondary=$secondary",
                pixels.none { Color.green(it) > 100 && Color.green(it) > Color.red(it) * 2 })
            assertTrue("Soft ASS text disappeared: secondary=$secondary, " +
                "red=${pixels.maxOf { Color.red(it) }}, green=${pixels.maxOf { Color.green(it) }}, " +
                "sid=${MPVLib.getPropertyString("sid")}, secondary-sid=${MPVLib.getPropertyString("secondary-sid")}",
                pixels.count { Color.red(it) > 50 && Color.red(it) in
                    (Color.green(it) - 2)..(Color.green(it) + 2) } > 20)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { MPVLib.getPropertyString("sub-ass-override") == "scale" &&
            MPVLib.getPropertyString("secondary-sub-ass-override") == "scale" }
        assertFalse(PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean("subtitle_ass_comfort", false))
        openStyle()
        assertFalse(checkbox()!!.isChecked)
        assertTrue(checkbox()!!.performAction(
            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        val ok = automation.rootInActiveWindow.findAccessibilityNodeInfosByText(
            context.getString(R.string.dialog_ok)).first()
        assertTrue(ok.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        await { PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean("subtitle_ass_comfort", false) }
        close()
        open()
        assertEquals("force", MPVLib.getPropertyString("sub-ass-override"))
        assertEquals("force", MPVLib.getPropertyString("secondary-sub-ass-override"))
        openStyle()
        assertTrue(checkbox()!!.isChecked)
        assertTrue(checkbox()!!.performAction(
            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        await { MPVLib.getPropertyString("sub-ass-override") == "scale" &&
            MPVLib.getPropertyString("secondary-sub-ass-override") == "scale" }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { MPVLib.getPropertyString("sub-ass-override") == "force" }
    }

    private fun openMediaFiles(): List<String> =
        requireNotNull(File("/proc/self/fd").listFiles()).mapNotNull { fd ->
            try {
                Os.readlink(fd.path).takeIf { it.startsWith('/') &&
                    File(it).canonicalPath.startsWith(directory.canonicalPath + "/") }
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.ENOENT) throw e
                null
            }
        }

    @Suppress("DEPRECATION")
    private fun backgroundServiceRunning(): Boolean =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getRunningServices(Int.MAX_VALUE).any {
                it.service.className == BackgroundPlaybackService::class.java.name
            }

    @Test fun backExitClosesMediaDescriptorsNativeThreadAndBackgroundService() {
        for (background in listOf("never", "always")) {
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString("background_play", background).commit()
            open()
            seek(2.0)
            assertTrue("Playback has no open media descriptor", openMediaFiles().isNotEmpty())
            if (background == "always") {
                MPVLib.setPropertyBoolean("pause", false)
                scenario!!.moveToState(Lifecycle.State.CREATED)
                await(description = { "background service running" }) { backgroundServiceRunning() }
                assertTrue(openMediaFiles().isNotEmpty())
                scenario!!.moveToState(Lifecycle.State.RESUMED)
            }
            focusToolbarButton(R.id.playBtn)
            var activity: MPVActivity? = null
            scenario!!.onActivity { activity = it }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await { scenario!!.state == Lifecycle.State.DESTROYED }
            await(description = { "closed media files: ${openMediaFiles()}" }) {
                openMediaFiles().isEmpty() && !backgroundServiceRunning()
            }
            assertNull(BackgroundPlaybackService.mediaToken)
            assertNull(BackgroundPlaybackService.thumbnail)
            assertNull(BackgroundPlaybackService.thumbnailChanged)
            assertNull(BackgroundPlaybackService.navigate)
            assertFalse(BackgroundPlaybackService.canNavigate)
            assertEquals(0, activity!!.window.attributes.flags and
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val threads = requireNotNull(File("/proc/self/task").listFiles()).mapNotNull {
                try {
                    File(it, "comm").readText().trim()
                } catch (_: FileNotFoundException) {
                    null // A thread can terminate while enumerating /proc.
                }
            }
            assertFalse("Native event thread survived exit: $threads", threads.contains("event_thread"))
            close()
        }
    }

    @Test fun cancelledDirectoryScanDoesNotTouchStorage() {
        val cancelled = CancellationSignal().apply { cancel() }
        assertThrows(OperationCanceledException::class.java) {
            MediaDirectory(context).list(File(directory, "B.mkv").path, cancelled)
        }
    }

    @Test fun filePickerReleasesDirectoryWatchWhileStoppedAndAfterBack() {
        assumeTrue("Grant all-files access before starting instrumentation",
            Environment.isExternalStorageManager())
        val watchDirectory = File(requireNotNull(context.getExternalFilesDir(null)),
            "watch-${SystemClock.elapsedRealtime()}")
        assertTrue(watchDirectory.mkdir())
        val inode = Os.stat(watchDirectory.path).st_ino.toString(16)
        fun watches(): Int = requireNotNull(File("/proc/self/fd").listFiles()).sumOf { fd ->
            try {
                if (Os.readlink(fd.path) == "anon_inode:inotify")
                    File("/proc/self/fdinfo", fd.name).readLines().count {
                        it.startsWith("inotify ") && it.split(' ').contains("ino:$inode")
                    }
                else 0
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.ENOENT) throw e
                0
            } catch (_: FileNotFoundException) {
                0 // The system can close unrelated descriptors during enumeration.
            }
        }
        assertEquals(0, watches())
        val intent = Intent(context, FilePickerActivity::class.java)
            .putExtra("skip", FilePickerActivity.FILE_PICKER)
            .putExtra("default_path", watchDirectory.path)
        try {
            ActivityScenario.launch<FilePickerActivity>(intent).use { picker ->
                repeat(3) {
                    await(description = { "one active directory watch: ${watches()}" }) { watches() == 1 }
                    picker.moveToState(Lifecycle.State.CREATED)
                    await(description = { "no stopped directory watches: ${watches()}" }) { watches() == 0 }
                    picker.moveToState(Lifecycle.State.RESUMED)
                }
                await { watches() == 1 }
                await {
                    var focused = false
                    picker.onActivity { focused = it.window.decorView.hasWindowFocus() }
                    focused
                }
                picker.onActivity {
                    val fragment = it.supportFragmentManager.findFragmentById(R.id.fragment_container_view)
                        as MPVFilePickerFragment
                    fragment.root = watchDirectory
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await { picker.state == Lifecycle.State.DESTROYED }
                await { watches() == 0 }
            }
        } finally {
            assertTrue(watchDirectory.delete())
        }
    }

    @Test fun remembersManualAudioSubtitlesOffAndSecondarySubtitle() {
        open()
        MPVLib.setPropertyInt("aid", 1)
        MPVLib.setPropertyString("sid", "no")
        MPVLib.setPropertyInt("secondary-sid", 2)
        await { PlaybackHistory(context).read(File(directory, "B.mkv").path)?.let {
            it.audio == 1 && it.subtitle == -1 && it.secondarySubtitle == 2
        } == true }
        close()
        open()
        assertEquals(1, MPVLib.getPropertyInt("aid"))
        assertEquals("no", MPVLib.getPropertyString("sid"))
        assertEquals(2, MPVLib.getPropertyInt("secondary-sid"))
    }

    @Test fun reattachesSelectedExternalSubtitle() {
        open()
        val subtitle = File(directory, "external.srt").apply {
            writeText("1\n00:00:00,000 --> 00:00:30,000\nExternal test\n")
        }
        MPVLib.command(arrayOf("sub-add", subtitle.path, "select"))
        await { PlaybackHistory(context).read(File(directory, "B.mkv").path)
            ?.externalTracks?.any { it.second == subtitle.path } == true }
        val selected = MPVLib.getPropertyInt("sid")
        close()
        open()
        assertEquals(selected, MPVLib.getPropertyInt("sid"))
        assertEquals(8, MPVLib.getPropertyInt("track-list/count"))
    }

    @Test fun localPickerFiltersVideosAndSubtitlesIndependently() {
        assumeTrue(Environment.isExternalStorageManager())
        val folder = File(requireNotNull(context.getExternalFilesDir(null)),
            "filters-${SystemClock.elapsedRealtime()}")
        assertTrue(folder.mkdir())
        val videos = listOf("video.MKV", "movie.mp4", "recording.ts")
        val subtitles = listOf("captions.SRT", "styled.ass", "dual.ssa", "web.vtt",
            "bitmap.sup", "bitmap.idx", "bitmap.sub")
        val others = listOf("song.mp3", "cover.jpg", "notes.txt")
        (videos + subtitles + others).forEach { File(folder, it).writeText("fixture") }
        val child = File(folder, "subdirectory").apply { assertTrue(mkdir()) }
        try {
            for (subtitleMode in listOf(false, true)) {
                PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putBoolean("MainActivity_filter_state", false).commit()
                val intent = Intent(context, FilePickerActivity::class.java)
                    .putExtra("skip", FilePickerActivity.FILE_PICKER)
                    .putExtra("default_path", folder.path)
                    .putExtra("subtitle_picker", subtitleMode)
                ActivityScenario.launch<FilePickerActivity>(intent).use { picker ->
                    val wanted = (if (subtitleMode) subtitles else videos) + child.name
                    val unwanted = (if (subtitleMode) videos else subtitles) + others
                    await(description = { "filtered ${if (subtitleMode) "subtitle" else "video"} list" }) {
                        var correct = false
                        picker.onActivity {
                            val recycler = it.findViewById<androidx.recyclerview.widget.RecyclerView>(
                                android.R.id.list)
                            val fragment = it.supportFragmentManager.findFragmentById(
                                R.id.fragment_container_view) as? `is`.xyz.filepicker.FilePickerFragment
                            val filter = fragment?.filterPredicate
                            correct = recycler?.adapter?.itemCount == wanted.size + 1 &&
                                filter != null && wanted.all { name -> filter.accept(File(folder, name)) } &&
                                unwanted.none { name -> filter.accept(File(folder, name)) }
                        }
                        correct
                    }
                }
            }
        } finally {
            folder.listFiles()?.forEach { assertTrue(it.delete()) }
            assertTrue(folder.delete())
        }
    }

    @Test fun remoteNavigatesChaptersThenAlphabeticalFilesStartingAtZero() {
        open()
        await { MPVLib.getPropertyInt("chapter-list/count") == 3 }
        remote(true)
        await { (MPVLib.getPropertyDouble("time-pos") ?: 0.0) in 9.5..10.5 }
        seek(25.0)
        remote(false)
        await { (MPVLib.getPropertyDouble("time-pos") ?: 0.0) in 9.5..10.5 }
        seek(25.0)
        remote(true)
        await { MPVLib.getPropertyString("path") == File(directory, "c.mkv").path }
        await { (MPVLib.getPropertyDouble("time-pos") ?: 100.0) < 1.0 }
        remote(false)
        await { MPVLib.getPropertyString("path") == File(directory, "B.mkv").path }
    }

    @Test fun existingPlaylistTakesPrecedenceOverFolderOrder() {
        val first = File(directory, "c.mkv").path
        val second = File(directory, "a.mkv").path
        open(Utils.makeMemoryPlaylist(listOf(first, second)))
        await { MPVLib.getPropertyInt("playlist-count") == 2 }
        seek(25.0)
        remote(true)
        await { MPVLib.getPropertyString("path") == second }
        await { (MPVLib.getPropertyDouble("time-pos") ?: 100.0) < 1.0 }
        remote(false)
        await { MPVLib.getPropertyString("path") == first }
    }

    @Test fun directoryDiscoveryAndTvButtonPlacement() {
        open()
        val path = File(directory, "B.mkv").path
        val listing = MediaDirectory(context).list(path)
        assertEquals(directory.canonicalPath, listing.location?.path)
        assertEquals(listOf("a.mkv", "B.mkv", "c.mkv"), listing.videos.map { File(it).name })
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        scenario!!.onActivity {
            val previous = it.findViewById<View>(R.id.prevBtn)
            val play = it.findViewById<View>(R.id.playBtn)
            val next = it.findViewById<View>(R.id.nextBtn)
            val openSubtitles = it.findViewById<View>(R.id.openSubsBtn)
            val selectSubtitles = it.findViewById<View>(R.id.cycleSubsBtn)
            val subtitleDelay = it.findViewById<View>(R.id.subDelayBtn)
            assertTrue(previous.isShown && next.isShown)
            assertTrue(previous.isFocusable && next.isFocusable)
            assertTrue(previous.right <= play.left)
            assertTrue(next.left >= play.right)
            assertTrue(openSubtitles.isShown && openSubtitles.isFocusable)
            assertSame(selectSubtitles.parent, openSubtitles.parent)
            assertTrue(selectSubtitles.right <= openSubtitles.left)
            assertTrue(openSubtitles.right <= previous.left)
            assertTrue(subtitleDelay.isShown && subtitleDelay.isFocusable)
            assertTrue(openSubtitles.right <= subtitleDelay.left)
            assertTrue(subtitleDelay.right <= previous.left)
            val outside = it.findViewById<ViewGroup>(R.id.outside)
            assertEquals(listOf(R.id.controls, R.id.statsTextView, R.id.gestureTextView),
                (0 until outside.childCount).map { index -> outside.getChildAt(index).id })
        }
    }

    @Test
    fun subtitleToolbarOpensVideoFolderAndLoadsSubtitleWithoutChangingMediaFilter() {
        assumeTrue("Grant all-files access before starting instrumentation",
            Environment.isExternalStorageManager())
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("MainActivity_filter_state", true).commit()
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            "mpv-subtitle-toolbar-${SystemClock.elapsedRealtime()}")
        assertTrue(folder.mkdirs())
        val video = File(directory, "B.mkv").copyTo(File(folder, "video.mkv"), overwrite = true)
        val subtitle = File(folder, "toolbar.srt").apply {
            writeText("1\n00:00:00,000 --> 00:00:30,000\nToolbar subtitle\n")
        }
        val videoPath = File("/sdcard",
            video.relativeTo(Environment.getExternalStorageDirectory()).path).path
        var picker: FilePickerActivity? = null
        fun openPicker(): FilePickerActivity {
            focusToolbarButton(R.id.openSubsBtn)
            val monitor = instrumentation.addMonitor(FilePickerActivity::class.java.name, null, false)
            val opened = try {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 10000)
                    as? FilePickerActivity) { "Subtitle toolbar did not launch the file picker" }
            } finally {
                instrumentation.removeMonitor(monitor)
            }
            picker = opened
            assertEquals(folder.path, opened.intent.getStringExtra("default_path"))
            assertEquals(FilePickerActivity.FILE_PICKER, opened.intent.getIntExtra("skip", -1))
            assertTrue(opened.intent.getBooleanExtra("subtitle_picker", false))
            await(description = { "subtitle picker browsing the video folder" }) {
                var current: String? = null
                instrumentation.runOnMainSync {
                    val fragment = opened.supportFragmentManager.findFragmentById(R.id.fragment_container_view)
                        as? `is`.xyz.filepicker.FilePickerFragment
                    current = fragment?.currentDir?.path
                }
                current == folder.path
            }
            return opened
        }
        try {
            open(videoPath)
            seek(15.0)
            MPVLib.setPropertyBoolean("pause", false)
            await { MPVLib.getPropertyBoolean("pause") == false }
            val cancelled = openPicker()
            assertEquals(true, MPVLib.getPropertyBoolean("pause"))
            instrumentation.runOnMainSync { cancelled.onCancelled() }
            await { scenario!!.state == Lifecycle.State.RESUMED &&
                MPVLib.getPropertyBoolean("pause") == false }
            MPVLib.setPropertyBoolean("pause", true)
            await { MPVLib.getPropertyBoolean("pause") == true }
            openPicker()
            val automation = instrumentation.uiAutomation
            await(description = { "external subtitle visible despite saved media-only filter" }) {
                automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(subtitle.name)?.isNotEmpty() == true
            }
            var node = automation.rootInActiveWindow.findAccessibilityNodeInfosByText(subtitle.name).first()
            while (!node.isClickable) node = requireNotNull(node.parent)
            assertTrue(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            await { scenario!!.state == Lifecycle.State.RESUMED &&
                MPVLib.getPropertyInt("track-list/count") == 8 &&
                MPVLib.getPropertyInt("sid") == MPVLib.getPropertyInt("track-list/7/id") }
            assertEquals(subtitle.path, MPVLib.getPropertyString("track-list/7/external-filename"))
            assertEquals(true, MPVLib.getPropertyBoolean("pause"))
            assertTrue(PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("MainActivity_filter_state", false))
            await { PlaybackHistory(context).read(videoPath)?.externalTracks
                ?.any { it.second == subtitle.path } == true }
            val automationIds = instrumentation.uiAutomation
            automationIds.serviceInfo = automationIds.serviceInfo.apply {
                flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
            focusToolbarButton(R.id.subDelayBtn)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await { automationIds.rootInActiveWindow?.findAccessibilityNodeInfosByViewId(
                "${context.packageName}:id/btnPlus")?.isNotEmpty() == true }
            repeat(3) {
                assertTrue(automationIds.rootInActiveWindow.findAccessibilityNodeInfosByViewId(
                    "${context.packageName}:id/btnPlus").single()
                    .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            }
            val ok = automationIds.rootInActiveWindow.findAccessibilityNodeInfosByText(
                context.getString(R.string.dialog_ok)).first()
            assertTrue(ok.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            await { PlaybackHistory(context).read(videoPath)?.let {
                it.subtitleFile == subtitle.path && kotlin.math.abs((it.subtitleDelay ?: -1.0) - 0.3) < 0.0001
            } == true }
            close()
            val saved = PlaybackHistory(context).read(videoPath)!!
            assertEquals(subtitle.path, saved.subtitleFile)
            assertEquals(0.3, saved.subtitleDelay!!, 0.0001)
            // A new auto-discovered track shifts the manually loaded subtitle's numeric ID.
            File(folder, "video.en.srt").writeText(subtitle.readText())
            val resume = requireNotNull(PlaybackHistory(context).resumeIntent(context))
            assertEquals(videoPath, resume.getStringExtra("filepath"))
            scenario = ActivityScenario.launch(resume)
            await(description = { "external subtitle and timing restored after cold resume" }) {
                val count = MPVLib.getPropertyInt("track-list/count") ?: 0
                val selected = MPVLib.getPropertyInt("sid")
                (0 until count).any {
                    MPVLib.getPropertyInt("track-list/$it/id") == selected &&
                        MPVLib.getPropertyString("track-list/$it/type") == "sub" &&
                        MPVLib.getPropertyString("track-list/$it/external-filename") == subtitle.path
                } && kotlin.math.abs((MPVLib.getPropertyDouble("sub-delay") ?: -1.0) - 0.3) < 0.0001
            }
            MPVLib.setPropertyBoolean("pause", true)
            assertTrue((MPVLib.getPropertyDouble("time-pos") ?: 0.0) >= 14.0)
            assertNotEquals("Test must exercise changed subtitle IDs", saved.subtitle,
                MPVLib.getPropertyInt("sid"))
            MPVLib.command(arrayOf("loadfile", File(directory, "c.mkv").path))
            await { MPVLib.getPropertyString("path") == File(directory, "c.mkv").path &&
                MPVLib.getPropertyDouble("sub-delay") == 0.0 }
        } finally {
            instrumentation.runOnMainSync { picker?.finish() }
            instrumentation.waitForIdleSync()
            close()
            folder.listFiles()?.forEach { it.delete() }
            folder.delete()
        }
    }

    @Test fun subtitleButtonSingleClickListsEveryTrackAndSelectsIt() {
        open()
        seek(15.0)
        focusToolbarButton(R.id.cycleSubsBtn)
        val tracks = mutableListOf<MPVView.Track>()
        scenario!!.onActivity {
            tracks.addAll(it.findViewById<MPVView>(R.id.player).tracks.getValue("sub"))
        }
        assertEquals(5, tracks.size)
        val original = MPVLib.getPropertyInt("sid")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        val automation = instrumentation.uiAutomation
        await(description = { "all subtitle tracks in the single-click dialog" }) {
            tracks.all { automation.rootInActiveWindow
                ?.findAccessibilityNodeInfosByText(it.name)?.isNotEmpty() == true }
        }
        assertEquals(original, MPVLib.getPropertyInt("sid"))
        val selected = tracks.first { it.mpvId == 1 }
        val node = automation.rootInActiveWindow.findAccessibilityNodeInfosByText(selected.name).first()
        assertTrue(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        await { MPVLib.getPropertyInt("sid") == selected.mpvId }
        assertEquals(true, MPVLib.getPropertyBoolean("pause"))
        await { PlaybackHistory(context).read(File(directory, "B.mkv").path)?.subtitle == selected.mpvId }
        MPVLib.setPropertyBoolean("pause", false)
        focusToolbarButton(R.id.cycleSubsBtn)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await(description = { "subtitle dialog visible and focused before cancelling" }) {
            var focused = false
            scenario!!.onActivity { focused = !it.window.decorView.hasWindowFocus() }
            focused && tracks.all { automation.rootInActiveWindow
                ?.findAccessibilityNodeInfosByText(it.name)?.isNotEmpty() == true }
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { MPVLib.getPropertyBoolean("pause") == false }
        assertEquals(selected.mpvId, MPVLib.getPropertyInt("sid"))
    }

    private fun assertSubtitlePermissionCancelled(unavailableActions: Set<String>) {
        assumeFalse("Revoke all-files access before starting permission-denial tests",
            Environment.isExternalStorageManager())
        val folder = File(context.getExternalFilesDir(null), "subtitle-permission-integration").apply { mkdirs() }
        val video = File(directory, "B.mkv").copyTo(File(folder, "video.mkv"), overwrite = true)
        val launched = CopyOnWriteArrayList<String>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                val action = intent.action ?: return null
                if (action !in setOf(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION, Intent.ACTION_OPEN_DOCUMENT))
                    return null
                launched.add(action)
                if (action in unavailableActions)
                    throw ActivityNotFoundException("Unavailable permission settings in TV test")
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            open(video.path)
            seek(15.0)
            MPVLib.setPropertyBoolean("pause", false)
            focusToolbarButton(R.id.openSubsBtn)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await(description = { "all-files permission cancellation and playback restoration: $launched" }) {
                launched.isNotEmpty() && scenario!!.state == Lifecycle.State.RESUMED &&
                    MPVLib.getPropertyBoolean("pause") == false
            }
            val expected = mutableListOf(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            if (Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION in unavailableActions)
                expected.add(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            assertEquals(expected, launched.toList())
        } finally {
            instrumentation.removeMonitor(monitor)
            close()
            video.delete()
            folder.delete()
        }
    }

    @Test
    fun subtitleToolbarRequestsAllFilesAccessAndRestoresOnCancel() {
        assertSubtitlePermissionCancelled(emptySet())
    }

    @Test
    fun subtitlePermissionFallsBackWhenPerAppSettingsAreMissing() {
        assertSubtitlePermissionCancelled(setOf(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION))
    }

    @Test
    fun subtitlePermissionWithoutSettingsReturnsWithoutDocumentPicker() {
        assertSubtitlePermissionCancelled(setOf(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }

    @Test fun tvRemoteFocusMovesBetweenRowsAndBackHidesBeforeExiting() {
        open()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        scenario!!.onActivity {
            val play = it.findViewById<View>(R.id.playBtn)
            assertTrue(play.hasFocus())
            assertTrue(play.width >= 56 * it.resources.displayMetrics.density)
            assertTrue(play.height >= 56 * it.resources.displayMetrics.density)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.playbackSeekbar).hasFocus()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.playbackSeekbar).hasFocus()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.playBtn).hasFocus()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.nextBtn).hasFocus()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        scenario!!.onActivity {
            assertEquals(View.GONE, it.findViewById<View>(R.id.controls).visibility)
            assertFalse(it.isFinishing)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { scenario!!.state == Lifecycle.State.DESTROYED }
    }

    @Test fun remoteSeeksTenSecondsAndConfirmStillTogglesPlayback() {
        open()
        seek(5.0)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        await(description = {
            var ui = ""
            scenario!!.onActivity {
                ui = "focus=${it.currentFocus?.id}, controls=${it.findViewById<View>(R.id.controls).visibility}"
            }
            "right seek: position=${MPVLib.getPropertyDouble("time-pos")}, $ui"
        }) { (MPVLib.getPropertyDouble("time-pos") ?: 0.0) in 14.5..15.5 }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        await { (MPVLib.getPropertyDouble("time-pos") ?: 0.0) in 4.5..5.5 }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await { MPVLib.getPropertyBoolean("pause") == false }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await { MPVLib.getPropertyBoolean("pause") == true }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        scenario!!.onActivity {
            assertTrue("Expected Play focus; actual=${it.currentFocus?.id}",
                it.findViewById<View>(R.id.playBtn).hasFocus())
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await(description = { "focused Play click: pause=${MPVLib.getPropertyBoolean("pause")}, " +
            "position=${MPVLib.getPropertyDouble("time-pos")}" }) {
            MPVLib.getPropertyBoolean("pause") == false
        }
    }

    @Test fun holdingRemoteConfirmOpensAudioTrackPicker() {
        open()
        seek(15.0)
        await {
            var ready = false
            scenario!!.onActivity { ready = it.findViewById<View>(R.id.prevBtn).isEnabled }
            ready
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        await {
            var ready = false
            scenario!!.onActivity {
                ready = !it.findViewById<View>(R.id.controls).isLayoutRequested &&
                    it.findViewById<View>(R.id.playBtn).hasFocus()
            }
            ready
        }
        for (expected in listOf(R.id.prevBtn, R.id.subDelayBtn, R.id.openSubsBtn,
            R.id.cycleSubsBtn, R.id.cycleAudioBtn)) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            scenario!!.onActivity {
                assertEquals("Left focus from Play", expected, it.currentFocus?.id)
            }
        }
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.cycleAudioBtn).hasFocus()) }
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val down = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        SystemClock.sleep(800)
        instrumentation.sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(),
            KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        await { automation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByViewId("${context.packageName}:id/select_dialog_listview")
            ?.isNotEmpty() == true }
        assertEquals(2, MPVLib.getPropertyInt("aid"))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        scenario!!.onActivity { assertFalse(it.isFinishing) }
    }

    private fun assertToolbarHidesAfterEightSeconds(start: Long) {
        SystemClock.sleep((start + 7600 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        scenario!!.onActivity {
            assertTrue(it.findViewById<View>(R.id.controls).isShown)
            assertEquals(1f, it.findViewById<View>(R.id.controls).alpha, 0.001f)
        }
        await(description = { "toolbar hidden after eight idle seconds" }) {
            var hidden = false
            scenario!!.onActivity { hidden = !it.findViewById<View>(R.id.controls).isShown }
            hidden
        }
        val elapsed = SystemClock.elapsedRealtime() - start
        assertTrue("Eight-second timeout plus fade took $elapsed ms", elapsed in 7900L..9500L)
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.player).hasFocus()) }
    }

    @Test fun focusedPausedToolbarHidesAfterEightSecondsAndReturnsRemoteSeekingToPlayer() {
        open()
        seek(15.0)
        focusToolbarButton(R.id.playBtn)
        assertToolbarHidesAfterEightSeconds(SystemClock.elapsedRealtime())
        assertEquals(true, MPVLib.getPropertyBoolean("pause"))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        await { (MPVLib.getPropertyDouble("time-pos") ?: -100.0) in 4.5..5.5 }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        await { (MPVLib.getPropertyDouble("time-pos") ?: -100.0) in 14.5..15.5 }
    }

    @Test fun remoteNavigationRestartsTheFullEightSecondToolbarTimeout() {
        open()
        focusToolbarButton(R.id.playBtn)
        SystemClock.sleep(4000)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.prevBtn).hasFocus()) }
        assertToolbarHidesAfterEightSeconds(SystemClock.elapsedRealtime())
    }

    @Test fun audioOnlyToolbarAlsoHidesAndBackDismissesAnUnfocusedOverlay() {
        val config = File(context.filesDir, "mpv.conf")
        config.writeText("vid=no\n")
        try {
            open()
            await(description = { "audio-only toolbar" }) {
                var audioOnly = false
                scenario!!.onActivity {
                    audioOnly = it.findViewById<View>(R.id.cycleSubsBtn)?.isShown != true
                }
                audioOnly
            }
            scenario!!.onActivity {
                assertTrue(it.findViewById<View>(R.id.controls).isShown)
                assertTrue(it.findViewById<View>(R.id.player).requestFocus())
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            scenario!!.onActivity {
                assertFalse(it.isFinishing)
                assertFalse(it.findViewById<View>(R.id.controls).isShown)
            }
            focusToolbarButton(R.id.playBtn)
            assertToolbarHidesAfterEightSeconds(SystemClock.elapsedRealtime())
        } finally {
            config.delete()
        }
    }

    @Test fun heldRemoteKeyKeepsToolbarVisibleUntilEightSecondsAfterRelease() {
        open()
        focusToolbarButton(R.id.playBtn)
        val downTime = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, 0))
        SystemClock.sleep(9000)
        scenario!!.onActivity {
            assertTrue(it.findViewById<View>(R.id.controls).isShown)
            assertEquals(1f, it.findViewById<View>(R.id.controls).alpha, 0.001f)
        }
        instrumentation.sendKeySync(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP,
            KeyEvent.KEYCODE_DPAD_LEFT, 0))
        assertToolbarHidesAfterEightSeconds(SystemClock.elapsedRealtime())
    }

    @Test fun subtitleDelayToolbarAdjustsBothTracksAndCancelKeepsTimingAndFontSize() {
        open()
        seek(2.0)
        MPVLib.setPropertyInt("secondary-sid", 2)
        MPVLib.setPropertyDouble("sub-delay", 0.25)
        MPVLib.setPropertyDouble("secondary-sub-delay", -0.5)
        MPVLib.setPropertyDouble("sub-scale", 1.0)
        MPVLib.setPropertyDouble("secondary-sub-scale", 1.3)
        val originalKeepOpen = MPVLib.getPropertyString("keep-open")
        MPVLib.setPropertyBoolean("pause", false)
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        fun nodes(id: String) = automation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByViewId("${context.packageName}:id/$id").orEmpty()
        fun openDelay() {
            await {
                var enabled = false
                scenario!!.onActivity { enabled = it.findViewById<View>(R.id.subDelayBtn).isEnabled }
                enabled
            }
            focusToolbarButton(R.id.subDelayBtn)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await(description = { "subtitle-delay dialog ready" }) { nodes("btnPlus").isNotEmpty() }
            scenario!!.onActivity {
                assertEquals(View.GONE, it.findViewById<View>(R.id.controls).visibility)
            }
        }
        openDelay()
        assertEquals(context.getString(R.string.sub_delay_seconds, 0.25),
            nodes("delayValue").single().text.toString())
        assertEquals(context.getString(R.string.sub_delay_seconds, -0.5),
            nodes("delayValue2").single().text.toString())
        assertFalse(nodes("editText").any { it.isVisibleToUser })
        assertFalse(nodes("editText2").any { it.isVisibleToUser })
        assertEquals(false, MPVLib.getPropertyBoolean("pause"))
        val playingPosition = MPVLib.getPropertyDouble("time-pos")!!
        await { (MPVLib.getPropertyDouble("time-pos") ?: 0.0) > playingPosition + 1.0 }
        scenario!!.onActivity {
            val root = WindowInspector.getGlobalWindowViews().single {
                it.findViewById<View>(R.id.delayValue)?.isShown == true
            }
            val params = root.layoutParams as? WindowManager.LayoutParams
                ?: error("Subtitle dialog has no window parameters")
            assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            assertEquals(Gravity.TOP or Gravity.END, params.gravity)
        }
        assertEquals("100%", nodes("fontScaleValue").single().text.toString())
        assertEquals("130%", nodes("fontScaleValue2").single().text.toString())
        assertTrue(nodes("btnPlus").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await { kotlin.math.abs(MPVLib.getPropertyDouble("sub-delay")!! - 0.35) < 0.0001 }
        assertEquals(context.getString(R.string.sub_delay_seconds, 0.35),
            nodes("delayValue").single().text.toString())
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        await { nodes("fontPlus").single().isFocused }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await { nodes("fontScaleValue").single().text.toString() == "110%" }
        assertTrue(nodes("fontPlus").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals("120%", nodes("fontScaleValue").single().text.toString())
        assertTrue(nodes("fontMinus2").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals("120%", nodes("fontScaleValue2").single().text.toString())
        assertEquals(1.2, MPVLib.getPropertyDouble("sub-scale")!!, 0.0001)
        assertEquals(1.2, MPVLib.getPropertyDouble("secondary-sub-scale")!!, 0.0001)
        assertTrue(nodes("btnMinus2").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals(0.35, MPVLib.getPropertyDouble("sub-delay")!!, 0.0001)
        assertEquals(-0.6, MPVLib.getPropertyDouble("secondary-sub-delay")!!, 0.0001)
        val ok = automation.rootInActiveWindow.findAccessibilityNodeInfosByText(
            context.getString(R.string.dialog_ok)).first()
        assertTrue(ok.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        await { MPVLib.getPropertyString("keep-open") == originalKeepOpen }
        assertEquals(false, MPVLib.getPropertyBoolean("pause"))
        assertEquals(1.2, MPVLib.getPropertyDouble("sub-scale")!!, 0.0001)
        assertEquals(1.2, MPVLib.getPropertyDouble("secondary-sub-scale")!!, 0.0001)
        openDelay()
        assertTrue(nodes("fontMinus").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertTrue(nodes("fontPlus2").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertTrue(nodes("btnMinus").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertTrue(nodes("btnPlus2").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals(0.25, MPVLib.getPropertyDouble("sub-delay")!!, 0.0001)
        assertEquals(-0.5, MPVLib.getPropertyDouble("secondary-sub-delay")!!, 0.0001)
        assertEquals(1.1, MPVLib.getPropertyDouble("sub-scale")!!, 0.0001)
        assertEquals(1.3, MPVLib.getPropertyDouble("secondary-sub-scale")!!, 0.0001)
        assertEquals(false, MPVLib.getPropertyBoolean("pause"))
        await {
            var focused = false
            scenario!!.onActivity { focused = !it.window.decorView.hasWindowFocus() }
            focused
        }
        SystemClock.sleep(9000)
        scenario!!.onActivity {
            assertEquals(View.GONE, it.findViewById<View>(R.id.controls).visibility)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { MPVLib.getPropertyString("keep-open") == originalKeepOpen }
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.controls).isShown) }
        assertEquals(false, MPVLib.getPropertyBoolean("pause"))
        MPVLib.setPropertyBoolean("pause", true)
        assertToolbarHidesAfterEightSeconds(SystemClock.elapsedRealtime())
        assertEquals(0.35, MPVLib.getPropertyDouble("sub-delay")!!, 0.001)
        assertEquals(-0.6, MPVLib.getPropertyDouble("secondary-sub-delay")!!, 0.001)
        assertEquals(1.2, MPVLib.getPropertyDouble("sub-scale")!!, 0.0001)
        assertEquals(1.2, MPVLib.getPropertyDouble("secondary-sub-scale")!!, 0.0001)
        openDelay()
        assertTrue(nodes("btnPlus").single()
            .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals(true, MPVLib.getPropertyBoolean("pause"))
        assertEquals(0.45, MPVLib.getPropertyDouble("sub-delay")!!, 0.0001)
        val cancel = automation.rootInActiveWindow.findAccessibilityNodeInfosByText(
            context.getString(R.string.dialog_cancel)).first()
        assertTrue(cancel.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        await { MPVLib.getPropertyString("keep-open") == originalKeepOpen }
        assertEquals(true, MPVLib.getPropertyBoolean("pause"))
        assertEquals(0.35, MPVLib.getPropertyDouble("sub-delay")!!, 0.0001)
    }

    @Test fun subtitleFontMinimumAndSecondaryVisibilityDoNotAffectOtherDecimalPickers() {
        open()
        scenario!!.onActivity {
            val picker = SubDelayDialog(-600.0, 600.0)
            val view = picker.buildView(it.layoutInflater)
            picker.delay1 = 0.0
            picker.delay2 = null
            picker.fontScale1 = 0.1
            picker.fontScale2 = null
            assertEquals(View.GONE, view.findViewById<View>(R.id.editText).visibility)
            assertFalse(view.findViewById<View>(R.id.delayValue).isFocusable)
            repeat(10) { view.findViewById<View>(R.id.btnMinus).performClick() }
            assertEquals(-1.0, picker.delay1, 0.0)
            repeat(10) { view.findViewById<View>(R.id.btnPlus).performClick() }
            assertEquals(0.0, picker.delay1, 0.0)
            picker.delay1 = 600.0
            assertFalse(view.findViewById<View>(R.id.btnPlus).isEnabled)
            picker.delay1 = -600.0
            assertFalse(view.findViewById<View>(R.id.btnMinus).isEnabled)
            picker.delay2 = 599.95
            view.findViewById<View>(R.id.btnPlus2).performClick()
            assertEquals(600.0, picker.delay2!!, 0.0)
            assertFalse(view.findViewById<View>(R.id.btnPlus2).isEnabled)
            picker.delay2 = null
            assertFalse(view.findViewById<View>(R.id.fontMinus).isEnabled)
            assertEquals(View.GONE, view.findViewById<View>(R.id.rowFontSecondary).visibility)
            view.findViewById<View>(R.id.fontPlus).performClick()
            assertEquals(0.2, picker.fontScale1, 0.0001)
            view.findViewById<View>(R.id.fontMinus).performClick()
            assertEquals(0.1, picker.fontScale1, 0.0001)
            assertFalse(view.findViewById<View>(R.id.fontMinus).isEnabled)
            picker.fontScale1 = 1.0
            repeat(9) { view.findViewById<View>(R.id.fontMinus).performClick() }
            assertEquals(0.1, picker.fontScale1, 0.0001)
            assertFalse(view.findViewById<View>(R.id.fontMinus).isEnabled)
            picker.fontScale1 = 100.0
            assertFalse(view.findViewById<View>(R.id.fontPlus).isEnabled)
            picker.fontScale2 = 1.0
            assertEquals(View.VISIBLE, view.findViewById<View>(R.id.rowFontSecondary).visibility)
            val decimalView = DecimalPickerDialog(-600.0, 600.0).buildView(it.layoutInflater)
            assertEquals(View.GONE, decimalView.findViewById<View>(R.id.rowFontPrimary).visibility)
            assertEquals(View.GONE, decimalView.findViewById<View>(R.id.rowFontSecondary).visibility)
            assertEquals(View.VISIBLE, decimalView.findViewById<View>(R.id.editText).visibility)
            assertEquals(View.GONE, decimalView.findViewById<View>(R.id.delayValue).visibility)
        }
    }

    @Test fun subtitleDelayButtonFollowsPrimaryAndSecondarySelectionAndMenuOnlyTogglesControls() {
        open()
        seek(15.0)
        fun enabled(expected: Boolean) = await {
            var value = !expected
            scenario!!.onActivity { value = it.findViewById<View>(R.id.subDelayBtn).isEnabled }
            value == expected
        }
        enabled(true)
        MPVLib.setPropertyString("sid", "no")
        MPVLib.setPropertyString("secondary-sid", "no")
        enabled(false)
        MPVLib.setPropertyInt("secondary-sid", 2)
        enabled(true)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
        await {
            var shown = false
            scenario!!.onActivity { shown = it.findViewById<View>(R.id.controls).isShown }
            shown
        }
        assertEquals(true, MPVLib.getPropertyBoolean("pause"))
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.playBtn).hasFocus()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_GUIDE)
        await {
            var shown = true
            scenario!!.onActivity { shown = it.findViewById<View>(R.id.controls).isShown }
            !shown
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_INFO)
        await {
            var playFocused = false
            scenario!!.onActivity { playFocused = it.findViewById<View>(R.id.playBtn).hasFocus() }
            playFocused
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.prevBtn).hasFocus()) }
    }

    @Test fun heldRemoteConfirmRepeatsDelayStepsAndStopsOnReleaseOrDismissal() {
        open()
        MPVLib.setPropertyInt("secondary-sid", 2)
        focusToolbarButton(R.id.subDelayBtn)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        fun focus(id: String) {
            await {
                automation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId(
                    "${context.packageName}:id/$id")?.singleOrNull()?.performAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS) == true
            }
        }
        fun hold(keyCode: Int, expectedProperty: String, sign: Double) {
            val before = MPVLib.getPropertyDouble(expectedProperty)!!
            val downTime = SystemClock.uptimeMillis()
            instrumentation.sendKeySync(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0))
            try {
                SystemClock.sleep(150)
                assertEquals(before + sign * 0.1, MPVLib.getPropertyDouble(expectedProperty)!!, 0.0001)
                // Hold without repeat events: even remotes that send only one key-down must repeat.
                await { (MPVLib.getPropertyDouble(expectedProperty)!! - before) * sign >= 0.5 }
            } finally {
                instrumentation.sendKeySync(KeyEvent(downTime, SystemClock.uptimeMillis(),
                    KeyEvent.ACTION_UP, keyCode, 0))
            }
            val released = MPVLib.getPropertyDouble(expectedProperty)!!
            SystemClock.sleep(400)
            assertEquals(released, MPVLib.getPropertyDouble(expectedProperty)!!, 0.0001)
            assertEquals("Repeat must retain 0.1-second steps", 0.0,
                kotlin.math.abs(released * 10 - kotlin.math.round(released * 10)), 0.0001)
        }
        focus("btnPlus")
        hold(KeyEvent.KEYCODE_DPAD_CENTER, "sub-delay", 1.0)
        focus("btnMinus2")
        hold(KeyEvent.KEYCODE_ENTER, "secondary-sub-delay", -1.0)
        focus("btnPlus")
        val heldAtFocusLoss = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(heldAtFocusLoss, heldAtFocusLoss, KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, 0))
        try {
            focus("fontPlus")
            val afterFocusLoss = MPVLib.getPropertyDouble("sub-delay")!!
            SystemClock.sleep(600)
            assertEquals(afterFocusLoss, MPVLib.getPropertyDouble("sub-delay")!!, 0.0001)
        } finally {
            instrumentation.sendKeySync(KeyEvent(heldAtFocusLoss, SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        }
        focus("btnPlus")
        val heldAtDismiss = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(KeyEvent(heldAtDismiss, heldAtDismiss, KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, 0))
        try {
            val cancel = automation.rootInActiveWindow.findAccessibilityNodeInfosByText(
                context.getString(R.string.dialog_cancel)).first()
            assertTrue(cancel.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        } finally {
            instrumentation.sendKeySync(KeyEvent(heldAtDismiss, SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        }
        await { MPVLib.getPropertyDouble("sub-delay") == 0.0 &&
            MPVLib.getPropertyDouble("secondary-sub-delay") == 0.0 }
        SystemClock.sleep(600)
        assertEquals(0.0, MPVLib.getPropertyDouble("sub-delay")!!, 0.0)
        assertEquals(0.0, MPVLib.getPropertyDouble("secondary-sub-delay")!!, 0.0)
    }

    @Test fun tvOnlyManifestHomeFocusAndSettings() {
        val pm = context.packageManager
        assertEquals(31, context.applicationInfo.minSdkVersion)
        val features = pm.getPackageInfo(context.packageName, PackageManager.GET_CONFIGURATIONS).reqFeatures!!
        assertTrue(features.any { it.name == PackageManager.FEATURE_LEANBACK &&
            it.flags and FeatureInfo.FLAG_REQUIRED != 0 })
        assertTrue(pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(context.packageName), 0).isEmpty())
        assertTrue(pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            .setPackage(context.packageName), 0).isNotEmpty())
        for (resource in listOf(R.xml.preferences_root, R.xml.pref_ui)) {
            context.resources.getXml(resource).use { parser ->
                while (parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                        for (index in 0 until parser.attributeCount) {
                            val value = parser.getAttributeValue(index)
                            assertFalse(value.contains("GesturePreference"))
                            assertFalse(value in listOf("auto_rotation", "remember_brightness"))
                        }
                    }
                    parser.next()
                }
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { home ->
            home.onActivity {
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, it.requestedOrientation)
                assertTrue(it.findViewById<View>(R.id.filepickerBtn).hasFocus())
                assertTrue(it.findViewById<View>(R.id.logo).isShown)
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            home.onActivity { assertTrue(it.findViewById<View>(R.id.urlBtn).hasFocus()) }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            home.onActivity { assertTrue(it.findViewById<View>(R.id.settingsBtn).hasFocus()) }
        }
    }

    @Test
    fun mediaStoreVideosAreListedInTheirOwnFolder() {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relative = "Movies/mpv-integration-${SystemClock.elapsedRealtime()}/"
        val inserted = mutableListOf<android.net.Uri>()
        try {
            listOf("c.mkv", "a.mkv", "B.mkv").forEach { name ->
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/x-matroska")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                }
                val uri = requireNotNull(context.contentResolver.insert(collection, values))
                inserted.add(uri)
                context.contentResolver.openOutputStream(uri)!!.use { output ->
                    File(directory, name).inputStream().use { it.copyTo(output) }
                }
            }
            val listing = MediaDirectory(context).list(inserted.last().toString())
            assertEquals(3, listing.videos.size)
            assertEquals(1, listing.videos.indexOf(listing.current))
        } finally {
            inserted.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    @Test fun coldResumeRestoresPositionButReturningFromHomeStaysPaused() {
        open()
        seek(15.0)
        MPVLib.command(arrayOf("loadfile", File(directory, "c.mkv").path, "append"))
        scenario!!.moveToState(Lifecycle.State.STARTED)
        assertTrue(openMediaFiles().isNotEmpty())
        scenario!!.moveToState(Lifecycle.State.CREATED)
        await(description = { "closed media files: ${openMediaFiles()}" }) { openMediaFiles().isEmpty() }
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        await { MPVLib.getPropertyString("path") == File(directory, "B.mkv").path &&
            (MPVLib.getPropertyDouble("time-pos") ?: 0.0) in 14.5..15.5 }
        assertEquals(2, MPVLib.getPropertyInt("playlist-count"))
        assertEquals(true, MPVLib.getPropertyBoolean("pause"))
        close()
        val resume = PlaybackHistory(context).resumeEntry()
        assertNotNull(resume)
        assertTrue(resume!!.position >= 14.0)
        open(resume.path, resume.position)
        await { (MPVLib.getPropertyDouble("time-pos") ?: 0.0) in 13.0..16.0 }
    }

    @Test fun completedVideoIsNotOfferedForColdResume() {
        open()
        val path = File(directory, "B.mkv").path
        seek(29.0)
        MPVLib.setPropertyBoolean("pause", false)
        await { PlaybackHistory(context).read(path)?.completed == true }
        assertNull(PlaybackHistory(context).resumeEntry())
    }

    @Test fun freshLauncherActuallyReopensLastUnfinishedVideo() {
        open()
        val path = File(directory, "B.mkv").path
        seek(15.0)
        close()
        val monitor = instrumentation.addMonitor(MPVActivity::class.java.name, null, false)
        val mainMonitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        context.startActivity(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val main = instrumentation.waitForMonitorWithTimeout(mainMonitor, 10000)
        var resumed: android.app.Activity? = null
        try {
            resumed = instrumentation.waitForMonitorWithTimeout(monitor, 10000)
            assertNotNull("Launcher did not reopen the video", resumed)
            assertTrue("Launcher lost the saved playback position",
                resumed!!.intent.getDoubleExtra("resume_position", 0.0) in 14.0..16.0)
            MPVLib.setPropertyBoolean("pause", true)
            await(description = { "launcher resume: path=${MPVLib.getPropertyString("path")}, " +
                "position=${MPVLib.getPropertyDouble("time-pos")}, " +
                "requested=${resumed.intent.getDoubleExtra("resume_position", 0.0)}" }) {
                MPVLib.getPropertyString("path") == path &&
                (MPVLib.getPropertyDouble("time-pos") ?: 0.0) in 13.0..17.0 }
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.removeMonitor(mainMonitor)
            instrumentation.runOnMainSync {
                resumed?.finish()
                main?.finish()
            }
            instrumentation.waitForIdleSync()
        }
    }
}
