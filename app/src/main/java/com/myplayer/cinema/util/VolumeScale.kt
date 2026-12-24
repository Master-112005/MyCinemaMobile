package com.myplayer.cinema.util

import kotlin.math.roundToInt

/**
 * Maps the device's media-volume step index to and from the 0..100 percentage the
 * player shows. Phones expose a discrete number of steps (often 15 or 25), so the
 * percentage snaps to the nearest real step.
 */
object VolumeScale {
    fun percent(index: Int, min: Int, max: Int): Int {
        if (max <= min) return 0
        val clamped = index.coerceIn(min, max)
        return ((clamped - min) * 100f / (max - min)).roundToInt().coerceIn(0, 100)
    }

    fun index(percent: Int, min: Int, max: Int): Int {
        if (max <= min) return min
        val fraction = percent.coerceIn(0, 100) / 100f
        return (min + fraction * (max - min)).roundToInt().coerceIn(min, max)
    }

    /** LoudnessEnhancer gain in millibels for a boosted percentage above 100 (150% ~ +3.5 dB). */
    fun boostGainMb(percent: Int): Int {
        if (percent <= 100) return 0
        val gain = 2000.0 * kotlin.math.log10(percent / 100.0)
        return gain.roundToInt().coerceIn(0, 600)
    }
}
