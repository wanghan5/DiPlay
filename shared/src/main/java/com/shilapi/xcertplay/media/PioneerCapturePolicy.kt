package com.shilapi.xcertplay.media

import android.media.AudioManager

/** Only the microphone worker applies this decision, so Siri cannot race call startup. */
internal object PioneerCapturePolicy {
    enum class Decision { START, REPLACE_ASSISTANT, YIELD }

    fun decide(requestIsCall: Boolean, phoneAudio: Boolean, nativeMode: Int): Decision = when {
        nativeMode == AudioManager.MODE_IN_CALL || nativeMode == AudioManager.MODE_RINGTONE -> Decision.YIELD
        requestIsCall -> Decision.REPLACE_ASSISTANT
        phoneAudio || nativeMode == AudioManager.MODE_IN_COMMUNICATION -> Decision.YIELD
        else -> Decision.START
    }
}
