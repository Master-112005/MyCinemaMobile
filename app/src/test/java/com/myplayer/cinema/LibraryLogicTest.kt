package com.myplayer.cinema

import com.myplayer.cinema.data.LibraryLogic
import com.myplayer.cinema.data.ResumeEntry
import com.myplayer.cinema.data.VideoItem
import com.myplayer.cinema.util.compareVersions
import com.myplayer.cinema.util.folderLabel
import com.myplayer.cinema.util.isNewer
import com.myplayer.cinema.util.naturalCompare
import com.myplayer.cinema.util.timeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLogicTest {
    private fun video(
        id: String,
        title: String,
        folder: String = "Movies",
        filename: String = "$title.mp4",
        duration: Double = 100.0,
    ) = VideoItem(
        id = id,
        title = title,
        filename = filename,
        folder = folder,
        uri = "content://media/video/$id",
        durationSec = duration,
    )

    @Test
    fun filterMatchesTitleFolderAndFilename() {
        val items = listOf(
            video("1", "Dune Part Two", "Sci-Fi"),
            video("2", "My Neighbor Totoro", "Anime", "totoro_1080.mkv"),
        )
        assertEquals(listOf("1"), LibraryLogic.filter(items, "dune").map { it.id })
        assertEquals(listOf("2"), LibraryLogic.filter(items, "ANIME").map { it.id })
        assertEquals(listOf("2"), LibraryLogic.filter(items, "1080").map { it.id })
        assertEquals(2, LibraryLogic.filter(items, "  ").size)
        assertTrue(LibraryLogic.filter(items, "nothing").isEmpty())
    }

    @Test
    fun groupsByFolderAndSortsNaturally() {
        val items = listOf(
            video("10", "Episode 10", "Shows"),
            video("2", "Episode 2", "Shows"),
            video("1", "Alpha", "Movies"),
        )
        val groups = LibraryLogic.groupByFolder(items)
        assertEquals(listOf("Movies", "Shows"), groups.map { it.title })
        assertEquals(listOf("Episode 2", "Episode 10"), groups[1].items.map { it.title })
    }

    @Test
    fun folderLabelUsesLastSegmentAndHidesRedundantPath() {
        assertEquals("Dune", folderLabel("D:\\Movies\\Dune"))
        assertEquals("", LibraryLogic.labelFor("Movies").path)
        assertEquals("D:\\Movies\\Dune", LibraryLogic.labelFor("D:\\Movies\\Dune").path)
    }

    @Test
    fun continueWatchingSkipsEdgesAndSortsNewestFirst() {
        val a = video("a", "A", duration = 100.0)
        val b = video("b", "B", duration = 100.0)
        val c = video("c", "C", duration = 100.0)
        val resume = mapOf(
            "a" to ResumeEntry(40.0, 100.0, 10L),
            "b" to ResumeEntry(50.0, 100.0, 30L),
            "c" to ResumeEntry(5.0, 100.0, 20L),
            "missing" to ResumeEntry(50.0, 100.0, 99L),
            "late" to ResumeEntry(98.0, 100.0, 40L),
        )
        assertEquals(listOf("b", "a"), LibraryLogic.continueWatching(listOf(a, b, c), resume).map { it.id })
    }

    @Test
    fun durationPrefersLearnedValue() {
        val item = video("a", "A", duration = 0.0)
        assertEquals(0.0, LibraryLogic.durationOf(item, emptyMap()), 0.0)
        assertEquals(123.0, LibraryLogic.durationOf(item, mapOf("a" to 123.0)), 0.0)
    }

    @Test
    fun versionsCompareNumerically() {
        assertTrue(isNewer("1.10.0", "1.9.3"))
        assertTrue(isNewer("v1.2.8", "1.2.7"))
        assertFalse(isNewer("1.2.7", "1.2.7"))
        assertEquals(0, compareVersions("1.2", "1.2.0"))
        assertEquals(-1, compareVersions("1.2.0", "1.2.1"))
    }

    @Test
    fun naturalCompareAndTimeText() {
        assertTrue(naturalCompare("Episode 2", "Episode 10") < 0)
        assertTrue(naturalCompare("Show 02", "Show 1") > 0)
        assertEquals("0:00", timeText(-5.0))
        assertEquals("1:23", timeText(83.4))
        assertEquals("1:02:03", timeText(3723.0))
    }
}
