package `is`.xyz.mpv

import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import android.preference.PreferenceManager
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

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
        File(context.filesDir, "mpv.conf").writeText("sid=no\nalang=zho\nslang=eng\n")
        try {
            open()
            assertEquals(1, MPVLib.getPropertyInt("aid"))
            assertEquals("no", MPVLib.getPropertyString("sid"))
        } finally {
            File(context.filesDir, "mpv.conf").delete()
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
        assertEquals(directory.path, listing.location?.path)
        assertEquals(listOf("a.mkv", "B.mkv", "c.mkv"), listing.videos.map { File(it).name })
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        scenario!!.onActivity {
            val previous = it.findViewById<View>(R.id.prevBtn)
            val play = it.findViewById<View>(R.id.playBtn)
            val next = it.findViewById<View>(R.id.nextBtn)
            assertTrue(previous.isShown && next.isShown)
            assertTrue(previous.isFocusable && next.isFocusable)
            assertTrue(previous.right <= play.left)
            assertTrue(next.left >= play.right)
        }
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
        scenario!!.onActivity { assertTrue(it.findViewById<View>(R.id.topMenuBtn).hasFocus()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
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
        for (expected in listOf(R.id.prevBtn, R.id.cycleSubsBtn, R.id.cycleAudioBtn)) {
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

    @Test fun tvOnlyManifestHomeFocusAndSettings() {
        val pm = context.packageManager
        assertEquals(28, context.applicationInfo.minSdkVersion)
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

    @Test @SdkSuppress(minSdkVersion = 29)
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
        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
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
