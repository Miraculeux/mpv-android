package `is`.xyz.mpv

import java.util.Locale

internal object PlaybackRules {
    const val AUDIO_LANGUAGES = "eng,zho,chi,zh"
    const val SUBTITLE_LANGUAGES = "zh-Hans,zh-Hant,zh,en"

    data class Track(
        val id: Int,
        val type: String,
        val language: String = "",
        val title: String = "",
        val forced: Boolean = false,
        val external: Boolean = false,
        val externalFile: String = ""
    )

    private val simplified = Regex(
        "\\b(chs|zh-hans|gb2312|gb18030)\\b|简体|簡體|简中|簡中|简英|簡英")
    private val traditional = Regex(
        "\\b(cht|zh-hant|big5)\\b|繁体|繁體|繁中|繁英|正体|正體")
    private val chinese = Regex("\\b(chinese|mandarin|cantonese|zh|zho|chi|cmn|yue)\\b|中文|汉语|漢語|中英")
    private val english = Regex("\\b(english|eng|en)\\b|英文|英语|英語")

    fun subtitlePriority(language: String, title: String): Int {
        val tags = language.trim().replace('_', '-').lowercase(Locale.ROOT).split('-')
        val label = title.replace('_', '-').lowercase(Locale.ROOT)
        val base = tags.first()
        val isChinese = base in setOf("zh", "zho", "chi", "cmn", "yue", "chinese")
        if (isChinese && tags.any { it == "hans" || it == "chs" }) return 0
        if (isChinese && tags.any { it == "hant" || it == "cht" }) return 1
        if (base == "chs" || simplified.containsMatchIn(label)) return 0
        if (base == "cht" || traditional.containsMatchIn(label)) return 1
        if (isChinese || chinese.containsMatchIn(label)) {
            if (Regex("\\b(simplified|sc)\\b").containsMatchIn(label)) return 0
            if (Regex("\\b(traditional|tc)\\b").containsMatchIn(label)) return 1
            if (isChinese && tags.any { it == "cn" || it == "sg" }) return 0
            if (isChinese && tags.any { it == "tw" || it == "hk" || it == "mo" }) return 1
            return 2
        }
        if (base == "en" || base == "eng" || english.containsMatchIn(label)) return 3
        return Int.MAX_VALUE
    }

    fun preferredSubtitle(tracks: List<Track>): Track? =
        tracks.filter { it.type == "sub" && !it.external &&
                subtitlePriority(it.language, it.title) != Int.MAX_VALUE }
            .minWithOrNull(compareBy<Track> { subtitlePriority(it.language, it.title) }
                .thenBy { it.forced })

    fun preferredAudio(tracks: List<Track>): Track? =
        tracks.filter { it.type == "audio" && !it.external }
            .map { it to when {
                it.language.lowercase(Locale.ROOT).substringBefore('-').substringBefore('_') in
                    setOf("en", "eng") || english.containsMatchIn(it.title.lowercase(Locale.ROOT)) -> 0
                subtitlePriority(it.language, it.title) in 0..2 -> 1
                else -> 2
            } }
            .filter { it.second < 2 }.minByOrNull { it.second }?.first

    fun chapterTarget(chapters: List<Double>, position: Double, next: Boolean): Double? {
        val starts = chapters.filter { it.isFinite() && it >= 0 }.distinct().sorted()
        val current = starts.indexOfLast { it <= position }
        return starts.getOrNull(if (next) current + 1 else current - 1)
    }

    fun adjacentIndex(size: Int, index: Int, next: Boolean): Int? =
        (index + if (next) 1 else -1).takeIf { index in 0 until size && it in 0 until size }

    fun canResume(position: Double, duration: Double, completed: Boolean): Boolean =
        !completed && position.isFinite() && duration.isFinite() &&
            position > 0 && duration > 0 && position < duration - 0.5

    fun sortedVideos(files: List<Pair<String, String>>): List<String> =
        files.sortedWith(compareBy<Pair<String, String>> { it.first.lowercase(Locale.ROOT) }
            .thenBy { it.first }).map { it.second }
}
