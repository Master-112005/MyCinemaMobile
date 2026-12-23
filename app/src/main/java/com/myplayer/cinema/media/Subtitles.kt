package com.myplayer.cinema.media

/** A timed subtitle or generated-caption line. */
data class Cue(val start: Double, val end: Double, val text: String)

/**
 * Sidecar subtitle support: SRT and WebVTT are parsed here and drawn in a
 * positioned Compose overlay. The same [SubtitleTrack] also holds live caption
 * cues streamed from the on-device speech recogniser.
 */
object SubtitleParser {
    private const val TIME = """(?:\d{1,3}:)?\d{1,2}:\d{2}[.,]\d{1,3}"""
    private val TIMING_LINE = Regex("""^\s*($TIME)\s*-->\s*($TIME)""")
    private val ANY_TIMING = Regex("""^\s*$TIME\s*-->\s*$TIME""", RegexOption.MULTILINE)
    private val BLOCK_SPLIT = Regex("""\n{2,}""")
    private val TAGS = Regex("""</?[^>]+>""")
    private val ASS_TAGS = Regex("""\{\\[^}]*}""")

    private fun toSeconds(stamp: String): Double {
        val clean = stamp.trim().replace(',', '.')
        val parts = clean.split(':').mapNotNull { it.toDoubleOrNull() }
        return when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            1 -> parts[0]
            else -> 0.0
        }
    }

    private fun stripMarkup(text: String): String =
        text.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(TAGS, "")
            .replace(ASS_TAGS, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()

    /** Parse SRT or WebVTT text. Unparseable input yields an empty list. */
    fun parse(input: String?): List<Cue> {
        if (input.isNullOrEmpty()) return emptyList()
        val text = input.removePrefix("\uFEFF").replace(Regex("""\r\n?"""), "\n")
        if (!ANY_TIMING.containsMatchIn(text)) return emptyList()

        val cues = ArrayList<Cue>()
        for (block in text.split(BLOCK_SPLIT)) {
            val lines = block.split('\n')
            val timingIndex = lines.indexOfFirst { TIMING_LINE.containsMatchIn(it) }
            if (timingIndex < 0) continue
            val match = TIMING_LINE.find(lines[timingIndex]) ?: continue
            val start = toSeconds(match.groupValues[1])
            val end = toSeconds(match.groupValues[2])
            if (!start.isFinite() || !end.isFinite() || end <= start) continue
            val body = lines.drop(timingIndex + 1).joinToString("\n").trim()
            val cleaned = stripMarkup(body)
            if (cleaned.isEmpty()) continue
            cues.add(Cue(start, end, cleaned))
        }
        cues.sortBy { it.start }
        return cues
    }
}

/**
 * The currently displayed subtitle layer. It holds one track at a time: either
 * a sidecar file or generated live captions. [update] is cheap while nothing
 * changes so it can be called on every playback tick.
 */
class SubtitleTrack {
    private val cues = ArrayList<Cue>()
    private val seen = HashSet<String>()
    private var cursor = 0
    private var activeKey = ""
    private var active: List<String> = emptyList()

    var name: String = ""
        private set
    var source: String = "" // "file", "live" or ""
        private set

    val loaded: Boolean get() = cues.isNotEmpty()
    val count: Int get() = cues.size
    val allCues: List<Cue> get() = cues.toList()

    fun load(name: String, parsed: List<Cue>) {
        this.name = name.ifBlank { "Subtitles" }
        source = "file"
        cues.clear()
        cues.addAll(parsed)
        seen.clear()
        cursor = 0
        activeKey = ""
        active = emptyList()
    }

    /** Start an empty, growing track for generated captions. */
    fun beginLive(label: String) {
        cues.clear()
        name = label.ifBlank { "Live captions" }
        source = "live"
        seen.clear()
        cursor = 0
        activeKey = ""
        active = emptyList()
    }

    /** Merge cues from the caption engine, keeping sorted order and ignoring duplicates. */
    fun merge(incoming: List<Cue>) {
        if (incoming.isEmpty()) return
        var added = false
        for (cue in incoming) {
            if (cue.text.isEmpty() || cue.end <= cue.start) continue
            val key = "${Math.round(cue.start * 100)}:${cue.text}"
            if (!seen.add(key)) continue
            cues.add(cue)
            added = true
        }
        if (!added) return
        cues.sortBy { it.start }
        cursor = 0
        activeKey = ""
    }

    fun unload() {
        cues.clear()
        name = ""
        source = ""
        seen.clear()
        cursor = 0
        activeKey = ""
        active = emptyList()
    }

    fun update(time: Double): List<String> {
        if (cues.isEmpty()) {
            if (active.isNotEmpty()) {
                active = emptyList()
                activeKey = ""
            }
            return active
        }
        cursor = cursor.coerceIn(0, cues.size)
        if (time < (cues.getOrNull(cursor)?.start ?: 0.0) - 4.0) cursor = 0
        while (cursor < cues.size && cues[cursor].end < time) cursor++
        while (cursor > 0 && cues[cursor - 1].end >= time) cursor--

        val shown = ArrayList<String>()
        var index = cursor
        while (index < cues.size) {
            val cue = cues[index]
            if (cue.start > time) break
            if (time >= cue.start && time <= cue.end) shown.add(cue.text)
            index++
        }
        val key = shown.joinToString("|")
        if (key != activeKey) {
            activeKey = key
            active = shown
        }
        return active
    }
}
