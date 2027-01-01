package com.shilapi.xcertplay.vehicle

import android.view.KeyEvent
import android.view.ViewConfiguration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class CamryVoiceKeyTest {
    private val owner = Any()
    private var session: Any? = owner
    private var enabled = true
    private var calling = false
    private val requests = mutableListOf<Any>()
    private var accepted = true
    private val keys = CamryVoiceKey({ session }, { enabled }, { calling },
        { requests.add(it); accepted }, {})
    private val hold get() = ViewConfiguration.getLongPressTimeout().toLong()

    private fun key(up: Boolean = false, duration: Long = 0, start: Long = 100,
                    flags: Int = 0, code: Int = KeyEvent.KEYCODE_VOICE_ASSIST, assigned: Boolean = false) =
        keys.onAndroid(KeyEvent(start, start + duration,
            if (up) KeyEvent.ACTION_UP else KeyEvent.ACTION_DOWN, code,
            if (!up && duration > 0) 1 else 0, 0, 1, 1, flags), assigned)

    private val listener = Any()
    private fun direct(start: Long, duration: Long? = null, registration: Any = listener) =
        keys.onDirect(KeyEvent(start, start + (duration ?: 0),
            if (duration == null) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, 570, 0), registration)

    @Test fun passShortAndUnrelatedKeysThroughBothAndroidRoutes() {
        assertNull(key(code = KeyEvent.KEYCODE_MEDIA_NEXT))
        repeat(2) { assertEquals(false, key()) }
        repeat(2) { assertEquals(false, key(up = true, duration = hold - 1)) }
        assertTrue(requests.isEmpty())
    }

    @Test fun androidLongRepeatClaimsReleaseAndMergesDirectInput() {
        assertEquals(false, key())
        assertEquals(true, key(duration = 50, flags = KeyEvent.FLAG_LONG_PRESS))
        assertEquals(true, key(duration = hold))
        direct(100)
        direct(100, hold)
        assertEquals(true, key(up = true, duration = hold * 3))
        assertEquals(listOf(owner), requests)
    }

    @Test fun directFirstAlsoConsumesTheAndroidRelease() {
        key()
        direct(100)
        direct(100, hold)
        assertEquals(true, key(up = true, duration = hold + 1))
        direct(100, hold + 1)
        assertEquals(listOf(owner), requests)
    }

    @Test fun learnedKeyWithoutRepeatsUsesReleaseDuration() {
        val code = KeyEvent.KEYCODE_ENVELOPE
        assertNull(key(code = code))
        assertEquals(false, key(code = code, assigned = true))
        assertEquals(true, key(up = true, duration = hold, code = code, assigned = true))
        assertEquals(listOf(owner), requests)
    }

    @Test fun cancelledPressOrUnavailableSessionNeverTriggers() {
        key()
        direct(100)
        assertEquals(false, key(up = true, duration = hold, flags = KeyEvent.FLAG_CANCELED))
        assertFalse(direct(100, hold))
        session = null
        key(start = 2000)
        session = owner
        assertEquals(false, key(up = true, start = 2000, duration = hold))
        direct(4000)
        key(start = 4000)
        session = Any()
        assertEquals(false, key(up = true, start = 4000, duration = hold))
        direct(4000, hold)
        assertTrue(requests.isEmpty())
    }

    @Test fun missingAndroidReleaseDoesNotSuppressTheNextDirectPress() {
        key()
        assertEquals(true, key(duration = hold))
        direct(100)
        direct(100, hold)
        android.os.SystemClock.sleep(hold)
        direct(200 + hold)
        direct(200 + hold, hold)
        assertEquals(listOf(owner, owner), requests)
    }

    @Test fun callsAndDisabledModeLeaveNativeActionsAlone() {
        key()
        calling = true
        direct(100)
        direct(100, hold)
        assertEquals(false, key(up = true, duration = hold))
        calling = false
        enabled = false
        assertNull(key())
        direct(2000)
        direct(2000, hold)
        assertTrue(requests.isEmpty())
    }

    @Test fun bothAndroidCopiesOfLongReleaseAreConsumedWithoutReopeningNativeVoice() {
        key()
        repeat(2) { assertEquals(true, key(up = true, duration = hold)) }
        assertEquals(listOf(owner), requests)
        key(start = 3000)
        assertEquals(false, key(up = true, duration = 20, start = 3000))
    }

    @Test fun shortAndCrossRegistrationReleasesPassThrough() {
        assertFalse(direct(100))
        assertFalse(direct(100, hold - 1))
        assertFalse(direct(2000))
        assertFalse(direct(2000, hold, Any()))
        assertTrue(requests.isEmpty())
    }

    @Test fun rejectedRequestDoesNotConsumeRelease() {
        accepted = false
        key()
        assertEquals(false, key(up = true, duration = hold))
        assertEquals(listOf(owner), requests)
    }
}
