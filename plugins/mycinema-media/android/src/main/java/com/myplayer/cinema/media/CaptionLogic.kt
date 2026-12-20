package com.myplayer.cinema.media

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Pure logic behind live captions. Nothing in this file touches Android, so it
 * is covered by plain JVM unit tests (see docs/LIVE_CAPTIONS.md).
 */

class CaptionException(message: String) : Exception(message)

data class Cue(val start: Double, val end: Double, val text: String)

/** Streaming resampler to 16 kHz mono: box low-pass, then linear interpolation. */
class Resampler(private val inRate: Int, private val outRate: Int = CaptionAudio.RATE) {
    private val step = inRate.toDouble() / outRate
    private val window = max(1, step.roundToInt())
    private val ring = FloatArray(window)
    private var ringPos = 0
    private var ringSum = 0.0
    private var pos = 0.0
    private var prev = 0f

    /** Feeds one block of mono samples and returns the resampled block. */
    fun process(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        if (inRate == outRate) return input

        // Low-pass only when downsampling; averaging `window` taps removes most
        // of what would otherwise alias into the speech band.
        val filtered = if (window > 1) FloatArray(input.size) else input
        if (window > 1) {
            for (i in input.indices) {
                ringSum -= ring[ringPos]
                ring[ringPos] = input[i]
                ringSum += input[i]
                ringPos = (ringPos + 1) % window
                filtered[i] = (ringSum / window).toFloat()
            }
        }

        val n = filtered.size
        val out = ArrayList<Float>((n / step).toInt() + 2)
        var p = pos
        while (p < n - 1) {
            val i = Math.floor(p).toInt()
            val frac = (p - i).toFloat()
            val a = if (i < 0) prev else filtered[i]
            val b = filtered[i + 1]
            out.add(a + (b - a) * frac)
            p += step
        }
        pos = p - n
        prev = filtered[n - 1]
        return out.toFloatArray()
    }
}

object CaptionAudio {
    const val RATE = 16000
}

/**
 * Energy-based speech segmenter. Cuts the audio into speech runs separated by
 * silence so each run can be recognised on its own, and never lets a run grow
 * past what Whisper's 30 second window accepts.
 *
 * Timing is derived from the number of samples pushed, so [reset] must be
 * called with the absolute time of the first sample of every contiguous range.
 */
class SpeechSegmenter(private val onSegment: (startSec: Double, samples: FloatArray) -> Unit) {
    companion object {
        const val FRAME = 480 // 30 ms at 16 kHz
        private const val PRE_ROLL = 8 // 240 ms kept before speech starts
        private const val START_RUN = 3 // voiced frames in a row that open a segment
        private const val END_SILENCE = 17 // ~510 ms of quiet closes a segment
        private const val KEEP_TAIL = 6 // quiet frames kept after the last speech
        private const val MAX_FRAMES = 833 // ~25 s
        private const val CUT_WINDOW = 150 // look for the quietest frame in the last ~4.5 s
        private const val MIN_VOICED = 8 // ignore blips shorter than ~240 ms
        private const val FLOOR_DB = -48.0
        private const val MARGIN_DB = 9.0
    }

    private var originSec = 0.0
    private var frameNo = 0L
    private var carry = FloatArray(FRAME)
    private var carryLen = 0

    private var noiseDb = -55.0
    private var inSpeech = false
    private var voicedRun = 0
    private var silentRun = 0
    private val preRoll = ArrayDeque<FloatArray>()
    private val seg = ArrayList<FloatArray>()
    private val segDb = ArrayList<Double>()
    private var segStartFrame = 0L

    fun reset(originSec: Double) {
        this.originSec = originSec
        frameNo = 0
        carryLen = 0
        inSpeech = false
        voicedRun = 0
        silentRun = 0
        preRoll.clear()
        seg.clear()
        segDb.clear()
    }

    /** Everything before this time has been handed to [onSegment] or judged silent. */
    val processedUntil: Double
        get() = originSec + (if (inSpeech) segStartFrame else frameNo) * FRAME.toDouble() / CaptionAudio.RATE

    fun push(samples: FloatArray) {
        var offset = 0
        while (offset < samples.size) {
            val take = min(FRAME - carryLen, samples.size - offset)
            System.arraycopy(samples, offset, carry, carryLen, take)
            carryLen += take
            offset += take
            if (carryLen == FRAME) {
                frame(carry.copyOf())
                carryLen = 0
            }
        }
    }

    /** Closes whatever is in flight; the final partial frame is dropped. */
    fun flush() {
        if (inSpeech) finish(keepTail = KEEP_TAIL)
        inSpeech = false
        voicedRun = 0
        silentRun = 0
        preRoll.clear()
    }

    private fun frame(data: FloatArray) {
        var sum = 0.0
        for (v in data) sum += v * v
        val db = 20.0 * log10(sqrt(sum / data.size) + 1e-9)

        // The floor follows dips quickly and drifts up slowly, so a loud scene
        // does not keep the threshold permanently low or high.
        noiseDb = if (db < noiseDb) db else noiseDb + 0.01 * (db - noiseDb)
        noiseDb = noiseDb.coerceIn(-70.0, -35.0)
        val voiced = db > max(noiseDb + MARGIN_DB, FLOOR_DB)

        if (!inSpeech) {
            preRoll.addLast(data)
            while (preRoll.size > PRE_ROLL) preRoll.removeFirst()
            voicedRun = if (voiced) voicedRun + 1 else 0
            if (voicedRun >= START_RUN) {
                inSpeech = true
                segStartFrame = frameNo - preRoll.size + 1
                seg.clear()
                segDb.clear()
                for (f in preRoll) {
                    seg.add(f)
                    segDb.add(-100.0)
                }
                // The recent frames that triggered the start are voiced.
                for (i in 0 until min(START_RUN, segDb.size)) segDb[segDb.size - 1 - i] = db
                preRoll.clear()
                silentRun = 0
            }
        } else {
            seg.add(data)
            segDb.add(db)
            silentRun = if (voiced) 0 else silentRun + 1
            if (silentRun >= END_SILENCE) {
                finish(keepTail = KEEP_TAIL)
                inSpeech = false
                voicedRun = 0
            } else if (seg.size >= MAX_FRAMES) {
                cutAtQuietest()
            }
        }
        frameNo += 1
    }

    private fun finish(keepTail: Int) {
        // Trim the quiet tail down to `keepTail` frames.
        var end = seg.size
        var quiet = 0
        while (end > 0 && quiet < seg.size && silentRunAt(end - 1)) {
            end -= 1
            quiet += 1
        }
        val keepUntil = min(seg.size, end + keepTail)
        emit(0, keepUntil)
        seg.clear()
        segDb.clear()
    }

    private fun silentRunAt(index: Int): Boolean {
        val floor = max(noiseDb + MARGIN_DB, FLOOR_DB)
        return segDb[index] <= floor
    }

    private fun cutAtQuietest() {
        val from = max(0, seg.size - CUT_WINDOW)
        var best = from
        for (i in from until seg.size) if (segDb[i] < segDb[best]) best = i
        emit(0, best + 1)
        val rest = ArrayList(seg.subList(best + 1, seg.size))
        val restDb = ArrayList(segDb.subList(best + 1, segDb.size))
        segStartFrame += best + 1
        seg.clear()
        segDb.clear()
        seg.addAll(rest)
        segDb.addAll(restDb)
    }

    private fun emit(from: Int, to: Int) {
        if (to <= from) return
        var voiced = 0
        val floor = max(noiseDb + MARGIN_DB, FLOOR_DB)
        for (i in from until to) if (segDb[i] > floor) voiced += 1
        if (voiced < MIN_VOICED) return

        val samples = FloatArray((to - from) * FRAME)
        for (i in from until to) System.arraycopy(seg[i], 0, samples, (i - from) * FRAME, FRAME)
        val start = originSec + (segStartFrame + from) * FRAME.toDouble() / CaptionAudio.RATE
        onSegment(start, samples)
    }
}

/** Cleans recogniser output and turns it into timed cues. */
object CaptionText {
    private val NOISE_ONLY = Regex("^[\\s\\p{P}\\p{S}♪♬♫]*$")
    private val BRACKETED = Regex("^[\\[(（【].{0,30}[\\])）】]$")
    private val SENTENCE_END = Regex("(?<=[.!?。！？…])\\s*")
    private const val MAX_CHARS = 84

    /** Returns null when the text is empty, music, or a typical Whisper hallucination. */
    fun clean(raw: String): String? {
        val text = raw.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty() || NOISE_ONLY.matches(text) || BRACKETED.matches(text)) return null
        if (isRepeating(text)) return null
        return text
    }

    /** "ha ha ha ha ha ha ..." and similar loops that Whisper falls into on noise. */
    private fun isRepeating(text: String): Boolean {
        val words = text.split(' ').filter { it.isNotBlank() }
        if (words.size >= 8) {
            val distinct = words.map { it.lowercase().trim { c -> !c.isLetterOrDigit() } }.toSet().size
            if (distinct * 4 <= words.size) return true
        }
        // Unspaced scripts: a short unit repeated many times.
        if (text.length >= 24) {
            for (unit in 1..6) {
                val chunk = text.take(unit)
                if (chunk.isNotBlank() && text.windowed(unit, unit).count { it == chunk } * unit >= text.length * 0.8) {
                    return true
                }
            }
        }
        return false
    }

    fun toCues(text: String, start: Double, end: Double): List<Cue> {
        val span = max(end - start, 0.5)
        val sentences = text.split(SENTENCE_END).map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return emptyList()

        // Greedily pack sentences into cues of at most MAX_CHARS characters;
        // one oversize sentence is split on spaces.
        val chunks = ArrayList<String>()
        var current = ""
        fun flushChunk() {
            if (current.isNotEmpty()) chunks.add(current)
            current = ""
        }
        for (sentence in sentences) {
            for (piece in wrap(sentence)) {
                if (current.isEmpty()) current = piece
                else if (current.length + 1 + piece.length <= MAX_CHARS) current = "$current $piece"
                else {
                    flushChunk()
                    current = piece
                }
            }
        }
        flushChunk()

        val total = chunks.sumOf { it.length }.coerceAtLeast(1)
        var cursor = start
        return chunks.mapIndexed { index, chunk ->
            val share = span * chunk.length / total
            val cue = Cue(cursor, if (index == chunks.lastIndex) start + span else cursor + share, chunk)
            cursor += share
            cue
        }
    }

    private fun wrap(sentence: String): List<String> {
        if (sentence.length <= MAX_CHARS) return listOf(sentence)
        val out = ArrayList<String>()
        var line = StringBuilder()
        for (word in sentence.split(' ')) {
            if (word.length > MAX_CHARS) {
                // No spaces (Japanese, Korean run-ons): hard split.
                if (line.isNotEmpty()) { out.add(line.toString()); line = StringBuilder() }
                out.addAll(word.chunked(MAX_CHARS))
                continue
            }
            if (line.isNotEmpty() && line.length + 1 + word.length > MAX_CHARS) {
                out.add(line.toString())
                line = StringBuilder()
            }
            if (line.isNotEmpty()) line.append(' ')
            line.append(word)
        }
        if (line.isNotEmpty()) out.add(line.toString())
        return out
    }
}

/** Which stretches of a video have already been captioned. */
class Coverage(initial: List<DoubleArray> = emptyList()) {
    private val spans = ArrayList<DoubleArray>()

    init {
        for (s in initial) add(s[0], s[1])
    }

    fun all(): List<DoubleArray> = spans.map { it.copyOf() }

    fun add(from: Double, to: Double) {
        if (to <= from) return
        var a = from
        var b = to
        val it = spans.iterator()
        while (it.hasNext()) {
            val s = it.next()
            if (s[1] >= a - 0.05 && s[0] <= b + 0.05) {
                a = min(a, s[0])
                b = max(b, s[1])
                it.remove()
            }
        }
        spans.add(doubleArrayOf(a, b))
        spans.sortBy { it[0] }
    }

    /** First time at or after [from] that has not been captioned. */
    fun firstUncovered(from: Double): Double {
        var t = from
        for (s in spans) {
            if (s[0] <= t + 0.05 && s[1] > t) t = s[1]
        }
        return t
    }

    /** Start of the next captioned stretch after [t], or [fallback] if none. */
    fun nextCoveredStart(t: Double, fallback: Double): Double {
        for (s in spans) if (s[0] > t + 0.05) return min(s[0], fallback)
        return fallback
    }
}
