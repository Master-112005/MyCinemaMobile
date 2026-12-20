import com.myplayer.cinema.media.*
import kotlin.math.PI
import kotlin.math.sin


fun assertEquals(a: Any?, b: Any?, msg: String = "") { if (a != b) throw AssertionError("expected $a got $b $msg") }
fun assertEquals(a: Double, b: Double, d: Double) { if (kotlin.math.abs(a-b) > d) throw AssertionError("expected $a got $b") }
fun assertTrue(c: Boolean, msg: String = "") { if (!c) throw AssertionError("assertTrue failed $msg") }
fun assertNull(v: Any?) { if (v != null) throw AssertionError("expected null got $v") }
fun assertNotNull(v: Any?) { if (v == null) throw AssertionError("expected non-null") }
annotation class Test
fun main() {
    val t = LogicTest()
    var failed = 0
    for ((n, f) in listOf<Pair<String, () -> Unit>>(
        "segments" to t::segmentsSpeechAroundSilence, "long" to t::longSpeechIsCut, "silence" to t::pureSilenceEmitsNothingAndCovers,
        "resampleLen" to t::resamplerLength, "tone" to t::resamplerKeepsTone, "clean" to t::cleanFilters,
        "cues" to t::cuesSplitAndTile, "coverage" to t::coverageMath)) {
        try { f(); println("PASS $n") } catch (e: Throwable) { failed++; println("FAIL $n: $e") }
    }
    if (failed > 0) System.exit(1)
}
class LogicTest {
    private fun tone(sec: Double, amp: Float = 0.3f): FloatArray =
        FloatArray((sec * 16000).toInt()) { (amp * sin(2 * PI * 220 * it / 16000.0)).toFloat() * (0.6f + 0.4f * sin(2 * PI * 4 * it / 16000.0).toFloat()) }
    private fun quiet(sec: Double) = FloatArray((sec * 16000).toInt()) { ((it * 7919) % 100 - 50) / 100000f }

    fun segmentsSpeechAroundSilence() {
        val got = ArrayList<Pair<Double, Int>>()
        val s = SpeechSegmenter { start, samples -> got.add(start to samples.size) }
        s.reset(100.0)
        s.push(quiet(2.0)); s.push(tone(3.0)); s.push(quiet(2.0)); s.push(tone(1.5)); s.push(quiet(1.0)); s.flush()
        println(got)
        assertEquals(2, got.size)
        assertTrue(got[0].first in 101.6..102.1, "first start ${got[0].first}")
        assertTrue(got[0].second / 16000.0 in 3.0..4.2)
        assertTrue(got[1].first in 106.7..107.3, "second start ${got[1].first}")
    }

    fun longSpeechIsCut() {
        val got = ArrayList<Double>()
        val s = SpeechSegmenter { _, samples -> got.add(samples.size / 16000.0) }
        s.reset(0.0); s.push(quiet(1.0)); s.push(tone(60.0)); s.push(quiet(1.0)); s.flush()
        println(got)
        assertTrue(got.size >= 3); assertTrue(got.all { it <= 25.1 })
    }

    fun pureSilenceEmitsNothingAndCovers() {
        var n = 0
        val s = SpeechSegmenter { _, _ -> n++ }
        s.reset(10.0); s.push(quiet(5.0)); s.flush()
        assertEquals(0, n); assertTrue(s.processedUntil in 14.9..15.0)
    }

    fun resamplerLength() {
        for (rate in listOf(48000, 44100, 22050, 16000, 8000)) {
            val r = Resampler(rate)
            var total = 0
            repeat(50) { total += r.process(FloatArray(rate / 10) { 0.1f }).size }
            println("$rate -> $total")
            assertTrue(abs(total - 5 * 16000) < 40, "$rate gave $total")
        }
    }
    private fun abs(x: Int) = if (x < 0) -x else x

    fun resamplerKeepsTone() {
        val r = Resampler(48000)
        val input = FloatArray(48000) { sin(2 * PI * 440 * it / 48000.0).toFloat() }
        val out = r.process(input)
        val peak = out.drop(100).maxOf { it }
        assertTrue(peak in 0.9f..1.01f, "peak $peak")
    }

    fun cleanFilters() {
        assertNull(CaptionText.clean("  ♪♪ "))
        assertNull(CaptionText.clean("[Music]"))
        assertNull(CaptionText.clean("..."))
        assertNull(CaptionText.clean("ha ha ha ha ha ha ha ha ha ha"))
        assertNull(CaptionText.clean("あああああああああああああああああああああああああ"))
        assertEquals("Hello there.", CaptionText.clean(" Hello   there. "))
        assertNotNull(CaptionText.clean("I went to the market and bought some bread."))
    }

    fun cuesSplitAndTile() {
        val text = "This is the first sentence. And here is a second, much longer sentence that keeps going for a while so it must wrap. Short one."
        val cues = CaptionText.toCues(text, 10.0, 18.0)
        println(cues)
        assertTrue(cues.size >= 2); assertTrue(cues.all { it.text.length <= 84 })
        assertEquals(10.0, cues.first().start, 1e-6); assertEquals(18.0, cues.last().end, 1e-6)
        for (i in 1 until cues.size) assertEquals(cues[i - 1].end, cues[i].start, 1e-6)
        val ja = CaptionText.toCues("あ".repeat(200), 0.0, 5.0)
        assertTrue(ja.size == 3 && ja.all { it.text.length <= 84 })
    }

    fun coverageMath() {
        val c = Coverage()
        c.add(0.0, 10.0); c.add(30.0, 40.0); c.add(9.99, 20.0)
        assertEquals(2, c.all().size)
        assertEquals(20.0, c.firstUncovered(5.0), 1e-6)
        assertEquals(25.0, c.firstUncovered(25.0), 1e-6)
        assertEquals(40.0, c.firstUncovered(32.0), 1e-6)
        assertEquals(30.0, c.nextCoveredStart(20.0, 100.0), 1e-6)
        assertEquals(100.0, c.nextCoveredStart(40.0, 100.0), 1e-6)
    }
}
