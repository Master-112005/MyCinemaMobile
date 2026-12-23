package com.myplayer.cinema

import com.myplayer.cinema.media.CaptionText
import com.myplayer.cinema.media.Coverage
import com.myplayer.cinema.media.Resampler
import com.myplayer.cinema.media.SpeechSegmenter
import com.myplayer.cinema.media.SubtitleParser
import com.myplayer.cinema.media.SubtitleTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MediaLogicTest {
    @Test
    fun parsesSrtAndVttWithMarkup() {
        val srt = """
            1
            00:00:01,500 --> 00:00:03,000
            <i>Hello</i> there

            2
            00:01:02,000 --> 00:01:04,500
            {\\an8}Two
            lines
        """.trimIndent()
        val cues = SubtitleParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals(1.5, cues[0].start, 0.001)
        assertEquals(3.0, cues[0].end, 0.001)
        assertEquals("Hello there", cues[0].text)
        assertEquals("Two\nlines", cues[1].text)

        val vtt = "WEBVTT\n\n00:00.500 --> 00:02.000\nHi &amp; bye"
        val web = SubtitleParser.parse(vtt)
        assertEquals(1, web.size)
        assertEquals(0.5, web[0].start, 0.001)
        assertEquals("Hi & bye", web[0].text)
        assertTrue(SubtitleParser.parse("not a subtitle").isEmpty())
    }

    @Test
    fun subtitleTrackShowsOnlyActiveCues() {
        val track = SubtitleTrack()
        track.load("Movie", listOf(
            com.myplayer.cinema.media.Cue(1.0, 3.0, "one"),
            com.myplayer.cinema.media.Cue(2.0, 4.0, "two"),
            com.myplayer.cinema.media.Cue(10.0, 12.0, "later"),
        ))
        assertEquals(emptyList<String>(), track.update(0.5))
        assertEquals(listOf("one"), track.update(1.5))
        assertEquals(listOf("one", "two"), track.update(2.5))
        assertEquals(listOf("later"), track.update(11.0))
        assertEquals(emptyList<String>(), track.update(20.0))
        assertEquals(3, track.count)

        track.beginLive("Live captions")
        assertEquals("live", track.source)
        track.merge(listOf(com.myplayer.cinema.media.Cue(5.0, 7.0, "hello")))
        track.merge(listOf(com.myplayer.cinema.media.Cue(5.0, 7.0, "hello")))
        assertEquals(1, track.count)
        assertEquals(listOf("hello"), track.update(6.0))
    }

    @Test
    fun resamplerDownsamplesTo16k() {
        val resampler = Resampler(48000)
        val input = FloatArray(48000) { sin(2.0 * PI * 440.0 * it / 48000.0).toFloat() }
        val output = resampler.process(input)
        assertTrue("resampled length ${output.size}", kotlin.math.abs(output.size - 16000) <= 4)
        assertTrue(output.any { kotlin.math.abs(it) > 0.1f })
    }

    @Test
    fun captionTextCleansNoiseAndWraps() {
        assertNull(CaptionText.clean("   "))
        assertNull(CaptionText.clean("♪ ♪"))
        assertNull(CaptionText.clean("[Music]"))
        assertNull(CaptionText.clean("ha ha ha ha ha ha ha ha ha"))
        assertNotNull(CaptionText.clean("Hello, world."))

        val cues = CaptionText.toCues("First sentence. Second sentence.", 10.0, 14.0)
        assertEquals(1, cues.size)
        assertEquals(10.0, cues.first().start, 0.001)
        assertEquals(14.0, cues.last().end, 0.001)
        assertEquals("First sentence. Second sentence.", cues[0].text)

        val long = "This is a deliberately long sentence that should be wrapped into more than one caption chunk. " +
            "And here comes another long sentence so the splitter has to create several cues for the speaker."
        val split = CaptionText.toCues(long, 0.0, 20.0)
        assertTrue(split.size > 1)
        for (i in 0 until split.lastIndex) {
            assertTrue(split[i + 1].start >= split[i].start - 0.0001)
        }
        assertEquals(20.0, split.last().end, 0.001)
    }

    @Test
    fun coverageMergesAndFindsGaps() {
        val coverage = Coverage()
        coverage.add(10.0, 20.0)
        coverage.add(20.0, 30.0)
        assertEquals(1, coverage.all().size)
        assertEquals(30.0, coverage.firstUncovered(10.0), 0.001)
        assertEquals(30.0, coverage.firstUncovered(15.0), 0.001)
        coverage.add(0.0, 5.0)
        assertEquals(2, coverage.all().size)
        assertEquals(5.0, coverage.firstUncovered(0.0), 0.001)
        assertEquals(10.0, coverage.nextCoveredStart(5.0, 99.0), 0.001)
        assertEquals(99.0, coverage.nextCoveredStart(40.0, 99.0), 0.001)
        coverage.clear()
        assertEquals(0, coverage.all().size)
        assertEquals(7.0, coverage.firstUncovered(7.0), 0.001)
    }

    @Test
    fun speechSegmenterFindsSpeechRun() {
        val segments = ArrayList<Pair<Double, FloatArray>>()
        val segmenter = SpeechSegmenter { start, samples -> segments.add(start to samples) }
        segmenter.reset(0.0)
        val silence = FloatArray(480)
        val tone = FloatArray(480) { (0.3 * sin(2.0 * PI * 220.0 * it / 16000.0)).toFloat() }
        repeat(10) { segmenter.push(silence) }
        repeat(60) { segmenter.push(tone) }
        repeat(40) { segmenter.push(silence) }
        segmenter.flush()
        assertTrue(segments.isNotEmpty())
        assertTrue(segments[0].second.isNotEmpty())
        assertFalse(segments[0].first < 0.0)
    }
}
