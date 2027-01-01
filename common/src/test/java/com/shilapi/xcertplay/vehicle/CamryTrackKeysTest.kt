package com.shilapi.xcertplay.vehicle

import android.view.KeyEvent
import android.view.ViewConfiguration
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class CamryTrackKeysTest {
    private var owner: Any? = Any()
    private var ready = false
    private var call = false
    private val sent = mutableListOf<Int>()
    private val keys = CamryTrackKeys({ owner }, { call }) { sent.add(it.index) }
    private fun press(start: Long, duration: Long? = null, flags: Int = 0) =
        keys.onKey(KeyEvent(start, start + (duration ?: 0),
            if (duration == null) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
            KeyEvent.KEYCODE_MEDIA_NEXT, 0, 0, 1, 1, flags), CarPlayMediaButton.NEXT, directReady = ready)

    @Test fun androidFallbackDispatchesOnlyOneShortRelease() {
        repeat(2) { assertTrue(press(10)) }
        assertTrue(sent.isEmpty())
        repeat(2) { assertTrue(press(10, 40)) }
        press(100)
        press(100, 40)
        assertEquals(listOf(CarPlayMediaButton.NEXT, CarPlayMediaButton.NEXT), sent)
    }

    @Test fun ownershipChangeNeverCompletesAnEarlierPress() {
        ready = true
        press(10)
        ready = false
        press(10, 40)
        press(100)
        ready = true
        press(100, 40)
        ready = false
        press(200)
        owner = Any()
        press(200, 40)
        owner = null
        assertFalse(press(300))
        assertTrue(sent.isEmpty())
    }

    @Test fun directPressOwnsThePairAndCannotCrossRegistrations() {
        val first = Any()
        val second = Any()
        ready = true
        fun direct(registration: Any, start: Long, duration: Long? = null) =
            keys.onKey(KeyEvent(start, start + (duration ?: 0),
                if (duration == null) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                554, 0), CarPlayMediaButton.NEXT, registration)
        press(10)
        direct(first, 10)
        press(10, 40)
        repeat(2) { direct(first, 10, 40) }
        direct(first, 100)
        direct(second, 100, 40)
        direct(second, 200)
        direct(second, 200, ViewConfiguration.getLongPressTimeout().toLong())
        assertEquals(listOf(CarPlayMediaButton.NEXT), sent)
    }

    @Test fun rejectsLongCancelledOrCallPress() {
        press(1)
        press(1, ViewConfiguration.getLongPressTimeout().toLong())
        press(1000)
        press(1000, 10, KeyEvent.FLAG_CANCELED)
        call = true
        press(2000)
        call = false
        press(2000, 50)
        assertTrue(sent.isEmpty())
    }
}
