package com.myplayer.cinema.util

import java.util.Locale

/**
 * Human-readable names for the audio and subtitle tracks embedded in a video.
 * Containers store languages as ISO 639-2 ("eng", "hin"), track titles in
 * `Format.label`, and codecs as MIME types; this turns those into compact,
 * distinct labels like "English · AAC · Stereo" or "Hindi · SRT".
 */
object TrackLabels {
    private val LANGUAGE_ALIASES = mapOf(
        "eng" to "en", "hin" to "hi", "jpn" to "ja", "chi" to "zh", "zho" to "zh",
        "spa" to "es", "fre" to "fr", "fra" to "fr", "ger" to "de", "deu" to "de",
        "kor" to "ko", "rus" to "ru", "ara" to "ar", "por" to "pt", "ita" to "it",
        "tam" to "ta", "tel" to "te", "mal" to "ml", "kan" to "kn", "ben" to "bn",
        "mar" to "mr", "guj" to "gu", "pan" to "pa", "pun" to "pa", "urd" to "ur",
        "tur" to "tr", "vie" to "vi", "tha" to "th", "ind" to "id", "may" to "ms",
        "msa" to "ms", "pol" to "pl", "dut" to "nl", "nld" to "nl", "swe" to "sv",
        "nor" to "no", "dan" to "da", "fin" to "fi", "gre" to "el", "ell" to "el",
        "heb" to "he", "per" to "fa", "fas" to "fa", "ukr" to "uk", "cze" to "cs",
        "ces" to "cs", "hun" to "hu", "rum" to "ro", "ron" to "ro", "fil" to "fil",
        "mya" to "my", "bur" to "my", "sin" to "si", "nep" to "ne", "asm" to "as",
        "ori" to "or", "san" to "sa", "khm" to "km", "lao" to "lo", "geo" to "ka",
        "kat" to "ka", "arm" to "hy", "hye" to "hy", "aze" to "az", "kaz" to "kk",
        "uzb" to "uz", "swa" to "sw", "amh" to "am", "hau" to "ha", "yor" to "yo",
        "ibo" to "ig", "zul" to "zu", "afr" to "af", "hrv" to "hr", "srp" to "sr",
        "slv" to "sl", "slk" to "sk", "slo" to "sk", "bul" to "bg", "lit" to "lt",
        "lav" to "lv", "est" to "et", "cat" to "ca", "baq" to "eu", "eus" to "eu",
        "glg" to "gl", "ice" to "is", "isl" to "is", "alb" to "sq", "sqi" to "sq",
        "mac" to "mk", "mkd" to "mk", "bos" to "bs", "gle" to "ga", "cym" to "cy",
        "wel" to "cy", "lat" to "la", "tgl" to "tl",
    )

    fun languageName(language: String?): String? {
        val raw = language?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (raw.isEmpty() || raw == "und" || raw == "unknown" || raw == "mul" || raw == "zxx") return null
        val base = raw.substringBefore('-')
        val tag = LANGUAGE_ALIASES[raw] ?: LANGUAGE_ALIASES[base] ?: raw
        val name = Locale.forLanguageTag(tag).displayName
        if (name.isBlank() || name.equals(tag, ignoreCase = true) || name.equals(raw, ignoreCase = true)) {
            return raw.uppercase(Locale.ROOT)
        }
        return name
    }

    fun audioCodecName(mime: String?): String? {
        val type = mime?.trim()?.lowercase(Locale.ROOT)?.substringBefore(';') ?: return null
        if (type.isEmpty()) return null
        return when (type) {
            "audio/mp4a-latm" -> "AAC"
            "audio/ac3" -> "AC-3"
            "audio/eac3" -> "E-AC-3"
            "audio/eac3-joc" -> "E-AC-3 JOC"
            "audio/ac4" -> "AC-4"
            "audio/dts", "audio/dtshd" -> "DTS"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/flac" -> "FLAC"
            "audio/alac" -> "ALAC"
            "audio/mpeg" -> "MP3"
            "audio/raw" -> "PCM"
            "audio/true-hd" -> "TrueHD"
            "audio/3gpp", "audio/amr" -> "AMR"
            else -> type.removePrefix("audio/").uppercase(Locale.ROOT).ifBlank { null }
        }
    }

    fun subtitleCodecName(mime: String?): String? {
        val type = mime?.trim()?.lowercase(Locale.ROOT)?.substringBefore(';') ?: return null
        if (type.isEmpty()) return null
        return when (type) {
            "application/x-subrip" -> "SRT"
            "text/vtt", "application/vtt" -> "WebVTT"
            "application/ttml+xml" -> "TTML"
            "text/x-ssa", "application/x-ass", "application/x-ssa", "text/x-ass" -> "ASS"
            "application/pgs", "application/x-pgs" -> "PGS"
            "application/vobsub", "application/x-vobsub" -> "VobSub"
            "application/dvbsubs" -> "DVB"
            "application/mp4", "application/cea-608", "application/cea-708" -> "CC"
            else -> type.substringAfter('/').uppercase(Locale.ROOT).ifBlank { null }
        }
    }

    fun channelName(channels: Int): String? = when {
        channels <= 0 -> null
        channels == 1 -> "Mono"
        channels == 2 -> "Stereo"
        channels == 6 -> "5.1"
        channels == 8 -> "7.1"
        else -> "$channels ch"
    }

    fun audio(
        label: String?,
        language: String?,
        mime: String?,
        channels: Int,
        trackNumber: Int,
    ): String {
        val parts = ArrayList<String>(4)
        val title = label?.trim()?.takeIf { it.isNotEmpty() }
        val lang = languageName(language)
        if (title != null) {
            parts.add(title)
            if (lang != null && !title.contains(lang, ignoreCase = true)) parts.add(lang)
        } else if (lang != null) {
            parts.add(lang)
        }
        audioCodecName(mime)?.let { parts.add(it) }
        channelName(channels)?.let { parts.add(it) }
        if (parts.isEmpty()) parts.add("Audio track $trackNumber")
        return parts.joinToString(" · ")
    }

    fun subtitle(
        label: String?,
        language: String?,
        mime: String?,
        trackNumber: Int,
    ): String {
        val parts = ArrayList<String>(3)
        val title = label?.trim()?.takeIf { it.isNotEmpty() }
        val lang = languageName(language)
        if (title != null) {
            parts.add(title)
            if (lang != null && !title.contains(lang, ignoreCase = true)) parts.add(lang)
        } else if (lang != null) {
            parts.add(lang)
        }
        subtitleCodecName(mime)?.let { parts.add(it) }
        if (parts.isEmpty()) parts.add("Subtitles $trackNumber")
        return parts.joinToString(" · ")
    }

    /**
     * Audio tracks often share language, codec and channel layout (for example
     * several "English · AAC · Stereo" tracks). Append the track number only to
     * repeated names so every row in the picker is distinguishable.
     */
    fun unique(labels: List<String>): List<String> {
        val counts = labels.groupingBy { it }.eachCount()
        return labels.mapIndexed { index, label ->
            if ((counts[label] ?: 0) > 1) "$label · Track ${index + 1}" else label
        }
    }
}
