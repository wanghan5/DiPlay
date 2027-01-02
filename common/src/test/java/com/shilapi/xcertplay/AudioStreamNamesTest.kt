package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioStreamNamesTest {
    class Firmware {
        companion object {
            const val STREAM_AMAP_NAVI_GUIDE = 14
            const val STREAM_RADIO = 15
            const val STREAM_AUX = 15
            const val MODE_OTHER = 16
            @JvmField var STREAM_MUTABLE = 17
        }
    }

    @Test fun readsOnlyUnambiguousPublicStreamConstants() {
        assertEquals(mapOf(14 to "AMAP NAVI GUIDE"), publicAudioStreamNames(Firmware::class.java))
    }
}
