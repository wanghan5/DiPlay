package com.shilapi.xcertplay.vehicle

import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class CamryWheelControlKeysTest {
    private val owner = Any()
    private var session: Any? = owner
    private val media = mutableListOf<Pair<Int, Any>>()
    private val answered = mutableListOf<Any>()
    private val ended = mutableListOf<Any>()
    private val keys = CamryWheelControlKeys(
        session = { session },
        sendMedia = { index, token -> media += index to token; true },
        answerCall = { token -> answered += token; true },
        endCall = { token -> ended += token; true },
    )

    private fun key(
        code: Int,
        action: Int = KeyEvent.ACTION_DOWN,
        down: Long = 1_000,
        eventTime: Long = down + 1,
        repeat: Int = 0,
    ) = KeyEvent(down, eventTime, action, code, repeat, 0, 1, 0)

    @Test fun modeSendsOnePlayPausePerPhysicalPress() {
        assertTrue(keys.onPlayPause(key(567), null))
        assertTrue(keys.onPlayPause(key(567, eventTime = 1_100, repeat = 1), null))
        assertTrue(keys.onPlayPause(key(567, KeyEvent.ACTION_UP, eventTime = 1_200), null))
        assertEquals(listOf(CarPlayMediaButton.PLAY_PAUSE to owner), media)
        assertTrue(keys.onPlayPause(key(567, down = 2_000), null))
        assertEquals(2, media.size)
    }

    @Test fun phoneShortReleaseAnswersAndLongReleaseEnds() {
        assertTrue(keys.onPhone(key(561, down = 1_000, eventTime = 1_000), null))
        assertTrue(keys.onPhone(key(561, KeyEvent.ACTION_UP, down = 1_000, eventTime = 1_499), null))
        assertTrue(keys.onPhone(key(561, down = 2_000, eventTime = 2_000), null))
        assertTrue(keys.onPhone(key(561, KeyEvent.ACTION_UP, down = 2_000, eventTime = 2_500), null))
        assertEquals(listOf(owner), answered)
        assertEquals(listOf(owner), ended)
    }

    @Test fun phoneReleaseWithoutDownUsesItsHoldTime() {
        assertTrue(keys.onPhone(key(561, KeyEvent.ACTION_UP, down = 3_000, eventTime = 3_600), null))
        assertEquals(listOf(owner), ended)
        assertTrue(answered.isEmpty())
    }

    @Test fun noActiveSessionPassesTheKeyBackWithoutDispatch() {
        session = null
        assertFalse(keys.onPlayPause(key(567), null))
        assertFalse(keys.onPhone(key(561), null))
        assertTrue(media.isEmpty() && answered.isEmpty() && ended.isEmpty())
    }
}
