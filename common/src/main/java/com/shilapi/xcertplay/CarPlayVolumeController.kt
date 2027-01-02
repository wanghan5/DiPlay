package com.shilapi.xcertplay

import android.content.Context
import android.view.KeyEvent
import com.shilapi.xcertplay.media.CarPlayVolume
import com.shilapi.xcertplay.pioneer.CamryAdaptation
import java.util.concurrent.CopyOnWriteArraySet

/**
 * One owner for DiPlay's CarPlay master gain: persistence, live sink updates, head-unit volume
 * keys and UI observers. DiPlay only takes the volume keys while a CarPlay audio session is active
 * on the Camry adaptation and CarPlay audio is not being carried by the car's own Bluetooth.
 */
internal object CarPlayVolumeController {
    private data class Press(val device: Int, val key: Int, val downTime: Long)

    private val listeners = CopyOnWriteArraySet<(Int) -> Unit>()
    private val consumed = mutableSetOf<Press>()
    @Volatile private var lastNonZero = CarPlayVolume.DEFAULT

    fun addListener(listener: (Int) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Int) -> Unit) {
        listeners.remove(listener)
    }

    fun current(context: Context): Int = AirPlayPersistence.loadCarPlayVolumePercent(context)

    /** Saves [level], applies it to audio already playing and returns the clamped value. */
    fun setLevel(context: Context, level: Int): Int {
        val next = CarPlayVolume.clamp(level)
        if (next != current(context)) {
            AirPlayPersistence.saveCarPlayVolumePercent(context, next)
        }
        if (next > 0) lastNonZero = next
        applyToSink(context, next)
        publish(next)
        return next
    }

    /** One volume-key step, or one slider step; clamps at the ends and keeps showing the barrier. */
    fun step(context: Context, delta: Int): Int =
        setLevel(context, current(context) + delta * CarPlayVolume.STEP)

    fun toggleMute(context: Context): Int {
        val level = current(context)
        if (level > 0) lastNonZero = level
        return setLevel(
            context,
            if (level == 0) lastNonZero.coerceAtLeast(CarPlayVolume.STEP) else 0,
        )
    }

    /**
     * Head-unit volume keys while CarPlay is playing through DiPlay. Returns true when the event
     * is ours. A press stays paired through its release even if the session or setting changes
     * midway; a mid-press repeat is never captured from the car.
     */
    fun handleKey(context: Context, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        val mute = event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        val step = NavigationWheelKeyPolicy.volumeStep(event.keyCode)
        if (!mute && step == null) return false
        val press = Press(event.deviceId, event.keyCode, event.downTime)
        if (event.action == KeyEvent.ACTION_UP) return consumed.remove(press)
        val known = press in consumed
        if (!known) {
            if (event.repeatCount != 0 || !enabled(context)) return false
            consumed.add(press)
        }
        // A held key stays paired even if CarPlay ends midway, but only changes the gain while
        // DiPlay still owns the volume keys.
        if (!enabled(context)) return true
        if (step != null) step(context, step)
        else if (event.repeatCount == 0) toggleMute(context)
        return true
    }

    /** True while volume keys should change DiPlay's CarPlay gain rather than the head unit. */
    fun enabled(context: Context): Boolean {
        if (!CamryAdaptation.enabled(context)) return false
        if (AirPlayPersistence.loadCarBluetoothAudio(context)) return false
        val snapshot = CarPlayBackgroundSession.snapshot() ?: return false
        return snapshot.controller.activeSessionIdentity() != null
    }

    private fun applyToSink(context: Context, level: Int) {
        CarPlayBackgroundSession.snapshot()?.sink?.setCarPlayVolumePercent(level)
    }

    private fun publish(level: Int) {
        for (listener in listeners) {
            runCatching { listener(level) }
        }
    }
}
