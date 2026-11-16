package `is`.xyz.mpv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.preference.PreferenceManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal class PlaybackHistory(context: Context) {
    private val preferences = context.getSharedPreferences("playback_history", Context.MODE_PRIVATE)

    data class Entry(
        val path: String,
        val position: Double = 0.0,
        val duration: Double = 0.0,
        val completed: Boolean = false,
        val audio: Int? = null,
        val subtitle: Int? = null,
        val secondarySubtitle: Int? = null,
        val externalTracks: List<Pair<String, String>> = emptyList(),
        val subtitleFile: String? = null,
        val secondarySubtitleFile: String? = null,
        val subtitleDelay: Double? = null,
        val secondarySubtitleDelay: Double? = null
    )

    fun read(path: String): Entry? {
        val value = preferences.getString(path, null) ?: return null
        return try {
            val json = JSONObject(value)
            val external = json.optJSONArray("external") ?: JSONArray()
            Entry(path, json.getDouble("position"), json.getDouble("duration"),
                json.getBoolean("completed"),
                if (json.has("audio")) json.getInt("audio") else null,
                if (json.has("subtitle")) json.getInt("subtitle") else null,
                if (json.has("secondary")) json.getInt("secondary") else null,
                (0 until external.length()).map {
                    val track = external.getJSONObject(it)
                    track.getString("type") to track.getString("path")
                },
                if (json.has("subtitle_file")) json.getString("subtitle_file") else null,
                if (json.has("secondary_subtitle_file")) json.getString("secondary_subtitle_file") else null,
                if (json.has("subtitle_delay")) json.getDouble("subtitle_delay") else null,
                if (json.has("secondary_subtitle_delay")) json.getDouble("secondary_subtitle_delay") else null)
        } catch (e: JSONException) {
            Log.e("mpv", "Invalid playback history for $path", e)
            preferences.edit().remove(path).apply()
            null
        }
    }

    fun write(entry: Entry, rememberLast: Boolean) {
        val external = JSONArray()
        entry.externalTracks.forEach { (type, path) ->
            external.put(JSONObject().put("type", type).put("path", path))
        }
        val json = JSONObject().put("position", entry.position).put("duration", entry.duration)
            .put("completed", entry.completed).put("audio", entry.audio)
            .put("subtitle", entry.subtitle).put("secondary", entry.secondarySubtitle)
            .put("external", external)
            .put("subtitle_file", entry.subtitleFile)
            .put("secondary_subtitle_file", entry.secondarySubtitleFile)
            .put("subtitle_delay", entry.subtitleDelay)
            .put("secondary_subtitle_delay", entry.secondarySubtitleDelay)
        preferences.edit().apply {
            putString(entry.path, json.toString())
            if (rememberLast) putString("last_video", entry.path)
        }.apply()
    }

    fun resumeEntry(): Entry? = preferences.getString("last_video", null)?.let(::read)
        ?.takeIf { PlaybackRules.canResume(it.position, it.duration, it.completed) }

    fun resumeIntent(context: Context): Intent? {
        if (!PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("auto_resume_video", true)) return null
        val entry = resumeEntry() ?: return null
        try {
            if (entry.path.startsWith('/')) {
                if (!File(entry.path).canRead()) throw IOException("File is no longer readable")
            } else if (entry.path.startsWith("content://")) {
                context.contentResolver.openFileDescriptor(Uri.parse(entry.path), "r")?.close()
                    ?: throw IOException("Provider did not open the video")
            }
        } catch (e: IOException) {
            resumeUnavailable(context, e)
            return null
        } catch (e: SecurityException) {
            resumeUnavailable(context, e)
            return null
        }
        return Intent(context, MPVActivity::class.java).putExtra("filepath", entry.path)
            .putExtra("resume_position", entry.position)
    }

    private fun resumeUnavailable(context: Context, error: Exception) {
        Log.w("mpv", "Cannot resume the last video", error)
        preferences.edit().remove("last_video").apply()
        android.widget.Toast.makeText(context, R.string.resume_unavailable,
            android.widget.Toast.LENGTH_LONG).show()
    }
}
