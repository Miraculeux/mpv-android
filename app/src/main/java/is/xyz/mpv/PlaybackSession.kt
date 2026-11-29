package `is`.xyz.mpv

import android.content.Context
import android.os.Handler
import android.os.CancellationSignal
import android.os.Looper
import android.os.OperationCanceledException
import android.preference.PreferenceManager
import android.util.Log
import java.util.concurrent.Executors

internal class PlaybackSession(
    context: Context,
    private val changed: () -> Unit,
    private val notify: (Int) -> Unit
) {
    val directories = MediaDirectory(context)
    private val history = PlaybackHistory(context)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val handler = Handler(Looper.getMainLooper())
    private val directoryWorker = Executors.newSingleThreadExecutor()
    private var directoryCancellation = CancellationSignal()
    private val stateLock = Any()
    @Volatile private var closed = false
    @Volatile private var loaded = false
    @Volatile private var entry: PlaybackHistory.Entry? = null
    @Volatile var listing: MediaDirectory.Listing? = null
        private set
    @Volatile private var chapters = emptyList<Double>()
    @Volatile private var seekable = false
    @Volatile private var video = false
    private var lastSavePosition = -1.0
    private var lastChapter = -2
    private var defaultAudioAuto = true
    private var defaultSubtitleAuto = true
    private var defaultSubtitleDelay: Double? = null
    private var defaultSecondarySubtitleDelay: Double? = null
    private var smartAudio = true
    private var smartSubtitle = true
    @Volatile private var restartNextPath: String? = null
    @Volatile private var explicitTracks = false

    fun initialized() {
        defaultAudioAuto = MPVLib.getPropertyString("options/aid") == "auto"
        defaultSubtitleAuto = MPVLib.getPropertyString("options/sid") == "auto"
        defaultSubtitleDelay = MPVLib.getPropertyDouble("sub-delay")
        defaultSecondarySubtitleDelay = MPVLib.getPropertyDouble("secondary-sub-delay")
        smartAudio = MPVLib.getPropertyString("options/alang") == PlaybackRules.AUDIO_LANGUAGES
        smartSubtitle = MPVLib.getPropertyString("options/slang") == PlaybackRules.SUBTITLE_LANGUAGES
    }

    fun hasExplicitSubtitles(value: Boolean) {
        explicitTracks = value
    }

    fun onStartFile() {
        val path = MPVLib.getPropertyString("path")
        if (restartNextPath != null &&
            (restartNextPath == path || path != null && restartNextPath == directories.original(path))) {
            MPVLib.setPropertyString("file-local-options/resume-playback", "no")
            MPVLib.setPropertyString("file-local-options/start", "0")
        }
        loaded = false
        listing = null
        chapters = emptyList()
        synchronized(stateLock) { entry = null }
        video = false
        lastSavePosition = -1.0
        lastChapter = -2
        postChanged()
    }

    private fun readTracks(): List<PlaybackRules.Track> {
        val count = MPVLib.getPropertyInt("track-list/count") ?: 0
        return (0 until count).mapNotNull { index ->
            val prefix = "track-list/$index"
            val id = MPVLib.getPropertyInt("$prefix/id") ?: return@mapNotNull null
            PlaybackRules.Track(id, MPVLib.getPropertyString("$prefix/type") ?: "",
                MPVLib.getPropertyString("$prefix/lang") ?: "",
                MPVLib.getPropertyString("$prefix/title") ?: "",
                MPVLib.getPropertyBoolean("$prefix/forced") == true,
                MPVLib.getPropertyBoolean("$prefix/external") == true,
                MPVLib.getPropertyString("$prefix/external-filename") ?: "")
        }
    }

    private fun selectedId(property: String): Int? =
        MPVLib.getPropertyString(property)?.let { if (it == "no") -1 else it.toIntOrNull() }

    fun onFileLoaded() {
        val path = MPVLib.getPropertyString("path") ?: return
        val original = directories.original(path)
        val saved = history.read(original)
        val restart = restartNextPath == original || restartNextPath == path
        restartNextPath = null
        val suppliedSubtitles = explicitTracks
        explicitTracks = false
        video = MPVLib.getPropertyInt("vid")?.let { it > 0 } == true &&
            MPVLib.getPropertyString("current-tracks/video/image") != "yes"

        if (!suppliedSubtitles) {
            saved?.externalTracks?.forEach { (type, file) ->
                if (readTracks().none { it.type == type && it.externalFile == file })
                    MPVLib.command(arrayOf(if (type == "audio") "audio-add" else "sub-add", file, "auto"))
            }
        }
        val tracks = readTracks()
        fun restore(property: String, id: Int?, type: String, externalFile: String? = null): Boolean {
            if (externalFile != null) {
                val track = tracks.firstOrNull { it.type == type && it.externalFile == externalFile }
                if (track != null) {
                    MPVLib.setPropertyInt(property, track.id)
                    return true
                }
                Log.w("mpv", "Saved external $property file is unavailable: $externalFile")
                return false
            }
            if (id == null) return false
            if (id == -1) MPVLib.setPropertyString(property, "no")
            else if (tracks.any { it.id == id && it.type == type }) MPVLib.setPropertyInt(property, id)
            else {
                Log.w("mpv", "Saved $property track $id no longer exists in $original")
                return false
            }
            return true
        }
        if (defaultAudioAuto && !restore("aid", saved?.audio, "audio") && smartAudio &&
            tracks.none { it.type == "audio" && it.external }) {
            PlaybackRules.preferredAudio(tracks)?.let { MPVLib.setPropertyInt("aid", it.id) }
        }
        if (!suppliedSubtitles && defaultSubtitleAuto) {
            if (!restore("sid", saved?.subtitle, "sub", saved?.subtitleFile) && smartSubtitle &&
                tracks.none { it.type == "sub" && it.external }) {
                PlaybackRules.preferredSubtitle(tracks)?.let { MPVLib.setPropertyInt("sid", it.id) }
            }
            restore("secondary-sid", saved?.secondarySubtitle, "sub", saved?.secondarySubtitleFile)
            (saved?.subtitleDelay ?: defaultSubtitleDelay)?.let {
                MPVLib.setPropertyDouble("sub-delay", it)
            }
            (saved?.secondarySubtitleDelay ?: defaultSecondarySubtitleDelay)?.let {
                MPVLib.setPropertyDouble("secondary-sub-delay", it)
            }
        }
        if (restart) MPVLib.command(arrayOf("seek", "0", "absolute+exact"))

        val initialPosition = MPVLib.getPropertyDouble("time-pos") ?: 0.0
        val initialDuration = MPVLib.getPropertyDouble("duration") ?: 0.0
        synchronized(stateLock) {
            entry = PlaybackHistory.Entry(original, initialPosition, initialDuration)
        }
        loaded = true
        refreshTracks()
        refreshChapters()
        loadDirectory(path)
        save()
    }

    fun refreshTracks() {
        if (!loaded) return
        val path = entry?.path ?: return
        val tracks = readTracks()
        if (tracks.isEmpty()) return
        val audio = selectedId("aid")
        val subtitle = selectedId("sid")
        val secondary = selectedId("secondary-sid")
        val delay = MPVLib.getPropertyDouble("sub-delay")
        val secondaryDelay = MPVLib.getPropertyDouble("secondary-sub-delay")
        synchronized(stateLock) {
            if (!loaded || entry?.path != path) return
            val current = entry ?: return
            entry = current.copy(audio = audio ?: current.audio,
                subtitle = subtitle ?: current.subtitle,
                secondarySubtitle = secondary ?: current.secondarySubtitle,
                externalTracks = tracks.filter { it.external && it.externalFile.isNotEmpty() }
                    .map { it.type to it.externalFile },
                subtitleFile = tracks.firstOrNull {
                    it.type == "sub" && it.id == subtitle && it.external }?.externalFile,
                secondarySubtitleFile = tracks.firstOrNull {
                    it.type == "sub" && it.id == secondary && it.external }?.externalFile,
                subtitleDelay = delay ?: current.subtitleDelay,
                secondarySubtitleDelay = secondaryDelay ?: current.secondarySubtitleDelay)
        }
    }

    fun refreshChapters() {
        if (!loaded) return
        seekable = MPVLib.getPropertyBoolean("seekable") == true
        val duration = MPVLib.getPropertyDouble("duration") ?: 0.0
        chapters = (0 until (MPVLib.getPropertyInt("chapter-list/count") ?: 0)).mapNotNull {
            MPVLib.getPropertyDouble("chapter-list/$it/time")
        }.filter { it.isFinite() && it >= 0 && (duration <= 0 || it < duration) }.distinct().sorted()
        postChanged()
    }

    fun onPosition(position: Double) {
        if (!loaded || !position.isFinite() || position < 0) return
        val duration = MPVLib.getPropertyDouble("duration")
        synchronized(stateLock) {
            val current = entry ?: return
            val length = (duration ?: current.duration).takeIf { it.isFinite() } ?: 0.0
            entry = current.copy(position = position, duration = length,
                completed = current.completed && position >= length - 0.5)
        }
        val chapter = chapters.indexOfLast { it <= position }
        if (chapter != lastChapter) {
            lastChapter = chapter
            postChanged()
        }
        if (kotlin.math.abs(position - lastSavePosition) >= 5.0) save()
    }

    fun onEof() {
        synchronized(stateLock) {
            entry = entry?.copy(completed = true)
        }
        save()
    }

    fun onEndFile() {
        synchronized(stateLock) {
            entry = entry?.let { current ->
                current.copy(completed = current.completed ||
                    current.duration > 0 && current.position >= current.duration - 0.5)
            }
        }
        save()
        loaded = false
    }

    fun saveCurrent() {
        if (loaded) {
            MPVLib.getPropertyDouble("time-pos")?.let(::onPosition)
            refreshTracks()
        }
        save()
    }

    fun stop() {
        saveCurrent()
        loaded = false
    }

    fun save() {
        synchronized(stateLock) {
            val current = entry ?: return
            if (!current.position.isFinite() || !current.duration.isFinite()) {
                Log.w("mpv", "Ignoring non-finite playback position for ${current.path}")
                return
            }
            history.write(current, video && preferences.getBoolean("auto_resume_video", true))
            lastSavePosition = current.position
        }
    }

    private fun loadDirectory(path: String) {
        synchronized(stateLock) {
            val cancellation = directoryCancellation
            if (closed || cancellation.isCanceled) return
            directoryWorker.execute {
                try {
                    val result = directories.list(path, cancellation)
                    handler.post {
                        if (!cancellation.isCanceled && loaded && entry?.path == directories.original(path)) {
                            listing = result
                            changed()
                        }
                    }
                } catch (e: OperationCanceledException) {
                    if (!cancellation.isCanceled) throw e
                    Log.d("mpv", "Directory scan cancelled on playback exit")
                }
            }
        }
    }

    private fun chapterTarget(next: Boolean): Double? =
        if (seekable) PlaybackRules.chapterTarget(chapters,
            MPVLib.getPropertyDouble("time-pos") ?: 0.0, next) else null

    private fun fileTarget(next: Boolean): String? {
        val count = MPVLib.getPropertyInt("playlist-count") ?: 0
        if (count > 1) {
            val index = MPVLib.getPropertyInt("playlist-pos") ?: return null
            return PlaybackRules.adjacentIndex(count, index, next)?.let {
                MPVLib.getPropertyString("playlist/$it/filename")
            }
        }
        val directory = listing ?: return null
        val index = directory.videos.indexOf(directory.current)
        return PlaybackRules.adjacentIndex(directory.videos.size, index, next)
            ?.let { directory.videos[it] }
    }

    fun canNavigate(next: Boolean): Boolean = loaded &&
        (chapterTarget(next) != null || fileTarget(next) != null)

    fun targetsChapter(next: Boolean): Boolean = loaded && chapterTarget(next) != null

    fun navigate(next: Boolean) {
        if (!loaded) return
        chapterTarget(next)?.let {
            MPVLib.command(arrayOf("seek", it.toString(), "absolute+exact"))
            return
        }
        val target = fileTarget(next)
        if (target == null) {
            notify(if (listing == null || listing?.location == null && listing?.videos.isNullOrEmpty())
                R.string.directory_unavailable else R.string.navigation_boundary)
            return
        }
        saveCurrent()
        restartNextPath = target
        if ((MPVLib.getPropertyInt("playlist-count") ?: 0) > 1) {
            MPVLib.command(arrayOf(if (next) "playlist-next" else "playlist-prev", "weak"))
        } else {
            MPVLib.command(arrayOf("loadfile", target))
        }
    }

    private fun postChanged() {
        handler.post { if (!closed) changed() }
    }

    fun suspendMedia() {
        stop()
        directoryCancellation.cancel()
    }

    fun resumeMedia() {
        synchronized(stateLock) { directoryCancellation = CancellationSignal() }
    }

    fun close() {
        synchronized(stateLock) { closed = true }
        directoryCancellation.cancel()
        directoryWorker.shutdownNow()
        handler.removeCallbacksAndMessages(null)
    }
}
