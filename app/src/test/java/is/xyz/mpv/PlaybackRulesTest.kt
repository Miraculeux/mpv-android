package `is`.xyz.mpv

import org.junit.Assert.*
import org.junit.Test

class PlaybackRulesTest {
    private fun sub(id: Int, lang: String = "", title: String = "", forced: Boolean = false,
                    external: Boolean = false) =
        PlaybackRules.Track(id, "sub", lang, title, forced, external)

    @Test fun recognizesChineseScriptsAndLabels() {
        listOf("zh-Hans", "zh_CN", "chi-SG", "chs").forEach {
            assertEquals(it, 0, PlaybackRules.subtitlePriority(it, ""))
        }
        listOf("zh-Hant", "zh_TW", "zho-HK", "cht").forEach {
            assertEquals(it, 1, PlaybackRules.subtitlePriority(it, ""))
        }
        assertEquals(0, PlaybackRules.subtitlePriority("zh", "简英双语"))
        assertEquals(1, PlaybackRules.subtitlePriority("", "繁體中文"))
        assertEquals(0, PlaybackRules.subtitlePriority("chi", "Simplified Chinese"))
        assertEquals(1, PlaybackRules.subtitlePriority("zh-CN", "Traditional Chinese"))
        assertEquals(2, PlaybackRules.subtitlePriority("cmn", ""))
        assertEquals(3, PlaybackRules.subtitlePriority("", "English SDH"))
        assertEquals(Int.MAX_VALUE, PlaybackRules.subtitlePriority("ja", "Commentary"))
    }

    @Test fun prefersScriptThenFullSubtitlesAndKeepsFallback() {
        val tracks = listOf(sub(1, "eng"), sub(2, "zh-Hant"),
            sub(3, "zh-Hans", forced = true), sub(4, "zh-Hans"))
        assertEquals(4, PlaybackRules.preferredSubtitle(tracks)?.id)
        assertEquals(3, PlaybackRules.preferredSubtitle(tracks.dropLast(1))?.id)
        assertNull(PlaybackRules.preferredSubtitle(listOf(sub(1, "ja"))))
        assertNull(PlaybackRules.preferredSubtitle(listOf(sub(1, "zh", external = true))))
    }

    @Test fun prefersEnglishAudioThenChineseWithoutForcingOtherLanguages() {
        val chinese = PlaybackRules.Track(1, "audio", "zho")
        val english = PlaybackRules.Track(2, "audio", "eng")
        val japanese = PlaybackRules.Track(3, "audio", "jpn")
        assertEquals(2, PlaybackRules.preferredAudio(listOf(chinese, english))?.id)
        assertEquals(1, PlaybackRules.preferredAudio(listOf(japanese, chinese))?.id)
        assertNull(PlaybackRules.preferredAudio(listOf(japanese)))
    }

    @Test fun previousAlwaysMeansPrecedingChapterNotRestartingCurrent() {
        val chapters = listOf(0.0, 60.0, 120.0)
        assertEquals(0.0, PlaybackRules.chapterTarget(chapters, 95.0, false))
        assertEquals(120.0, PlaybackRules.chapterTarget(chapters, 95.0, true))
        assertNull(PlaybackRules.chapterTarget(chapters, 30.0, false))
        assertNull(PlaybackRules.chapterTarget(chapters, 150.0, true))
        assertEquals(0.0, PlaybackRules.chapterTarget(listOf(10.0, 0.0, 10.0,
            Double.NaN, -1.0), 10.0, false))
        assertNull(PlaybackRules.chapterTarget(emptyList(), 10.0, true))
    }

    @Test fun fileNavigationNeverWraps() {
        assertNull(PlaybackRules.adjacentIndex(3, 0, false))
        assertNull(PlaybackRules.adjacentIndex(3, 2, true))
        assertNull(PlaybackRules.adjacentIndex(3, -1, true))
        assertEquals(1, PlaybackRules.adjacentIndex(3, 0, true))
        assertEquals(1, PlaybackRules.adjacentIndex(3, 2, false))
    }

    @Test fun sortsFilenamesIgnoringCase() {
        assertEquals(listOf("/a", "/b", "/c"), PlaybackRules.sortedVideos(
            listOf("C.mkv" to "/c", "a.mkv" to "/a", "B.mkv" to "/b")))
    }

    @Test fun resumesOnlyUnfinishedFiniteMedia() {
        assertTrue(PlaybackRules.canResume(10.0, 100.0, false))
        assertFalse(PlaybackRules.canResume(10.0, 100.0, true))
        assertFalse(PlaybackRules.canResume(0.0, 100.0, false))
        assertFalse(PlaybackRules.canResume(100.0, 100.0, false))
        assertFalse(PlaybackRules.canResume(10.0, Double.POSITIVE_INFINITY, false))
        assertFalse(PlaybackRules.canResume(Double.NaN, 100.0, false))
    }
}
