package com.myplayer.cinema.util

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 83.4 -> "1:23"; 3723 -> "1:02:03". Matches the old MyCinema formatting. */
fun timeText(seconds: Double): String {
    if (seconds.isNaN() || seconds.isInfinite() || seconds < 0) return "0:00"
    val total = floor(seconds).toLong()
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, secs)
    } else {
        "%d:%02d".format(minutes, secs)
    }
}

fun timeTextMillis(ms: Long): String = timeText(ms / 1000.0)

fun clamp(value: Float, low: Float, high: Float): Float = min(high, max(low, value))

fun clamp(value: Int, low: Int, high: Int): Int = min(high, max(low, value))

fun clamp(value: Double, low: Double, high: Double): Double = min(high, max(low, value))

/** Comparable key for version strings: `1.10.0` sorts after `1.9.3`. */
fun versionSegments(version: String): List<Int> =
    Regex("[0-9]+").findAll(version.trim().removePrefix("v").removePrefix("V"))
        .mapNotNull { it.value.toIntOrNull() }
        .toList()

fun compareVersions(a: String, b: String): Int {
    val left = versionSegments(a)
    val right = versionSegments(b)
    val length = max(left.size, right.size)
    for (index in 0 until length) {
        val x = left.getOrElse(index) { 0 }
        val y = right.getOrElse(index) { 0 }
        if (x != y) return if (x > y) 1 else -1
    }
    return 0
}

fun isNewer(version: String, than: String): Boolean = compareVersions(version, than) > 0

fun cleanVersion(value: String?): String =
    (value ?: "").trim().removePrefix("v").removePrefix("V").trim()

/**
 * Case-insensitive "natural" ordering: `Episode 2` comes before `Episode 10`.
 */
fun naturalCompare(a: String, b: String): Int {
    val x = a.lowercase()
    val y = b.lowercase()
    var i = 0
    var j = 0
    while (i < x.length && j < y.length) {
        val cx = x[i]
        val cy = y[j]
        if (cx.isDigit() && cy.isDigit()) {
            var si = i
            var sj = j
            while (si < x.length && x[si] == '0') si++
            while (sj < y.length && y[sj] == '0') sj++
            var ei = si
            var ej = sj
            while (ei < x.length && x[ei].isDigit()) ei++
            while (ej < y.length && y[ej].isDigit()) ej++
            val lenX = ei - si
            val lenY = ej - sj
            if (lenX != lenY) return lenX.compareTo(lenY)
            val numX = x.substring(si, ei)
            val numY = y.substring(sj, ej)
            if (numX != numY) return numX.compareTo(numY)
            i = ei
            j = ej
            continue
        }
        if (cx != cy) return cx.compareTo(cy)
        i++
        j++
    }
    if (i < x.length) return 1
    if (j < y.length) return -1
    return a.compareTo(b)
}

/** The folder tail shown as a shelf heading (`D:\Movies\Dune` -> `Dune`). */
fun folderLabel(folder: String): String =
    folder.split('\\', '/').filter { it.isNotBlank() }.lastOrNull() ?: folder.ifBlank { "Videos" }

fun folderPath(folder: String): String {
    val parts = folder.split('\\', '/').filter { it.isNotBlank() }
    return if (parts.size > 1) folder else ""
}

fun titleOf(filename: String): String =
    filename.substringBeforeLast('.', filename).replace('_', ' ').trim().ifEmpty { filename }

/** Clean up the Markdown-ish notes GitHub releases tend to contain. */
fun cleanReleaseNotes(notes: String): String {
    val lines = notes.replace("\r\n", "\n").split('\n').map { line ->
        var text = line.replace(Regex("^#{1,6}\\s*"), "")
        text = text.replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        text = text.replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
        text = text.replace(RegExpPrefix, "\u2022 ")
        text.trimEnd()
    }
    return lines.joinToString("\n").trim()
}

private val RegExpPrefix = Regex("^\\s*[-*]\\s+")

fun formatMegabytes(bytes: Long): String {
    val mb = Math.round(bytes / (1024.0 * 1024.0)).toLong()
    return "${max(1L, mb)} MB"
}

fun formatPercent(value: Float): String = "${Math.round(value)}%"

/** For tests and sorting code: how different two positions are. */
fun roughlyEqual(a: Double, b: Double, epsilon: Double = 1e-6): Boolean = abs(a - b) <= epsilon
