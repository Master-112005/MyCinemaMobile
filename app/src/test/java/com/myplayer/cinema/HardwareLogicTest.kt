package com.myplayer.cinema

import com.myplayer.cinema.util.VolumeScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareLogicTest {
    @Test
    fun volumeScaleMapsDeviceStepsToPercent() {
        assertEquals(0, VolumeScale.percent(0, 0, 15))
        assertEquals(7, VolumeScale.percent(1, 0, 15))
        assertEquals(50, VolumeScale.percent(8, 1, 15))
        assertEquals(100, VolumeScale.percent(15, 0, 15))

        assertEquals(0, VolumeScale.index(0, 0, 15))
        assertEquals(8, VolumeScale.index(50, 0, 15))
        assertEquals(15, VolumeScale.index(100, 0, 15))
        // Values above 100 still target the loudest device step; the boost handles the rest.
        assertEquals(15, VolumeScale.index(150, 0, 15))
        assertEquals(1, VolumeScale.index(-20, 1, 15))
    }

    @Test
    fun volumeScaleHandlesDegenerateRanges() {
        assertEquals(0, VolumeScale.percent(3, 3, 3))
        assertEquals(3, VolumeScale.index(50, 3, 3))
    }

    @Test
    fun boostGainOnlyAppliesAboveHundredPercent() {
        assertEquals(0, VolumeScale.boostGainMb(0))
        assertEquals(0, VolumeScale.boostGainMb(100))
        assertTrue(VolumeScale.boostGainMb(120) > 0)
        assertTrue(VolumeScale.boostGainMb(150) > VolumeScale.boostGainMb(120))
        assertTrue(VolumeScale.boostGainMb(150) <= 600)
    }
}
