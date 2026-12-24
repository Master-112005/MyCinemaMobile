package com.myplayer.cinema

import com.myplayer.cinema.util.TrackLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackLabelsTest {
    @Test
    fun mapsIso639LanguagesToReadableNames() {
        assertNull(TrackLabels.languageName("und"))
        assertNull(TrackLabels.languageName(""))
        assertNull(TrackLabels.languageName(null))
        assertTrue(TrackLabels.languageName("eng")?.isNotEmpty() == true)
        assertTrue(TrackLabels.languageName("hin") != TrackLabels.languageName("eng"))
        assertEquals(TrackLabels.languageName("en"), TrackLabels.languageName("eng"))
        assertEquals("XYZ", TrackLabels.languageName("xyz"))
    }

    @Test
    fun audioLabelsIncludeNameLanguageCodecAndChannels() {
        val label = TrackLabels.audio("Director's Commentary", "eng", "audio/mp4a-latm", 2, 1)
        assertTrue(label.startsWith("Director's Commentary"))
        assertTrue(label.contains(TrackLabels.languageName("eng")!!))
        assertTrue(label.contains("AAC"))
        assertTrue(label.contains("Stereo"))

        val titled = TrackLabels.audio("English 5.1", "eng", "audio/ac3", 6, 2)
        assertTrue(titled.startsWith("English 5.1"))
        assertTrue(titled.contains("AC-3"))
        assertTrue(titled.contains("5.1"))

        assertEquals("Audio track 3", TrackLabels.audio(null, "und", null, 0, 3))
    }

    @Test
    fun subtitleLabelsIncludeLanguageAndFormat() {
        assertEquals("${TrackLabels.languageName("hin")} · SRT", TrackLabels.subtitle(null, "hin", "application/x-subrip", 1))
        var label = TrackLabels.subtitle("English SDH", "eng", "text/vtt", 2)
        assertTrue(label.startsWith("English SDH"))
        assertTrue(label.contains("WebVTT"))
        assertEquals("Subtitles 4", TrackLabels.subtitle(null, "und", null, 4))
    }

    @Test
    fun duplicateNamesGetTrackNumbers() {
        val labels = TrackLabels.unique(
            listOf("English · AAC · Stereo", "English · AAC · Stereo", "Japanese · Opus · Stereo"),
        )
        assertEquals("English · AAC · Stereo · Track 1", labels[0])
        assertEquals("English · AAC · Stereo · Track 2", labels[1])
        assertEquals("Japanese · Opus · Stereo", labels[2])
    }
}
