package com.shilapi.xcertplay.vehicle

import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton

/**
 * The Camry Mode and phone keys. Mode sends one play/pause press per physical press; phone
 * answers on a short release and ends the call on a long release.
 */
internal class CamryWheelControlKeys(
    private val session: () -> Any?,
    private val sendMedia: (Int, Any) -> Boolean,
    private val answerCall: (Any) -> Boolean,
    private val endCall: (Any) -> Boolean,
) {
    private data class Press(val downTime: Long, val deviceId: Int)

    private val playPresses = mutableMapOf<Int, Press>()
    private var phonePress: Press? = null

    fun onPlayPause(event: KeyEvent, registration: Any?): Boolean {
        val owner = session() ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val previous = playPresses[event.keyCode]
                val same = previous != null && previous.downTime == event.downTime &&
                    previous.deviceId == event.deviceId
                if (!same) playPresses[event.keyCode] = Press(event.downTime, event.deviceId)
                if (!same && event.repeatCount == 0 && !event.isCanceled &&
                    event.downTime >= 0 && event.eventTime >= event.downTime) {
                    sendMedia(CarPlayMediaButton.PLAY_PAUSE, owner)
                }
                true
            }
            KeyEvent.ACTION_UP -> {
                playPresses.remove(event.keyCode)
                true
            }
            else -> true
        }
    }

    fun onPhone(event: KeyEvent, registration: Any?): Boolean {
        val owner = session() ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val previous = phonePress
                val same = previous != null && previous.downTime == event.downTime &&
                    previous.deviceId == event.deviceId
                if (!same) phonePress = Press(event.downTime, event.deviceId)
                true
            }
            KeyEvent.ACTION_UP -> {
                val previous = phonePress
                val same = previous != null && previous.downTime == event.downTime &&
                    previous.deviceId == event.deviceId
                if (same) phonePress = null
                val held = (event.eventTime - event.downTime).coerceAtLeast(0L)
                if (held >= PHONE_HOLD_MILLIS) endCall(owner) else answerCall(owner)
                true
            }
            else -> true
        }
    }

    private companion object {
        const val PHONE_HOLD_MILLIS = 500L
    }
}
