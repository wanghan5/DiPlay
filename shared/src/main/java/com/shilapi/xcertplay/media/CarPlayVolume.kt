package com.shilapi.xcertplay.media

import kotlin.math.roundToInt

/**
 * DiPlay's own master gain for CarPlay audio. It never changes the head unit's system stream
 * volume: 100 leaves the decoded PCM untouched, 0 is silence.
 */
object CarPlayVolume {
    const val MIN = 0
    const val MAX = 100
    const val DEFAULT = MAX
    const val STEP = 5

    fun clamp(level: Int): Int = level.coerceIn(MIN, MAX)

    /** Linear amplitude for a 0..100 level; 100 = 1.0, 50 = 0.5. */
    fun linear(level: Int): Float = clamp(level) / MAX.toFloat()

    /** Scales 16-bit little-endian PCM in place; 100 leaves it untouched. */
    fun scalePcm16(data: ByteArray, offset: Int, length: Int, level: Int) {
        val gain = linear(level)
        if (gain >= 1f) return
        val end = offset + (length and 1.inv())
        var i = offset
        while (i < end) {
            val sample = (data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xff)
            val scaled = (sample * gain).roundToInt()
            data[i] = scaled.toByte()
            data[i + 1] = (scaled shr 8).toByte()
            i += 2
        }
    }
}
