package com.shilapi.xcertplay.vehicle

import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import com.shilapi.xcertplay.WheelSiriKey
import java.lang.ref.WeakReference

/** Binder and Android callbacks share recognition and deduplication of voice holds. */
internal class CamryVoiceKey(
    private val session: () -> Any?,
    private val enabled: () -> Boolean,
    private val calling: () -> Boolean,
    private val request: (Any) -> Boolean,
    private val report: (String) -> Unit,
) {
    private class Press(event: KeyEvent, token: Any?, val registration: Any?) {
        val device = event.deviceId
        val key = event.keyCode
        val scan = event.scanCode
        val down = event.downTime
        val owner = WeakReference(token)
        var claimed = false
        fun matches(event: KeyEvent) = event.deviceId == device && event.keyCode == key &&
            event.scanCode == scan && event.downTime == down
    }

    private class Route {
        var pending: Press? = null
        var consumedRelease: Press? = null
    }
    private val android = Route()
    private val direct = Route()
    private var lastOwner = WeakReference<Any>(null)
    private var cancelledDown = -1L
    private var lastDown = -1L
    private var lastHoldAt = -1L
    private var lastRequestAt = 0L

    fun onDirect(event: KeyEvent, registration: Any): Boolean =
        handle(event, true, direct, registration) == true

    /** null continues normal DiPlay shortcuts. false passes the key to Android unchanged. */
    fun onAndroid(event: KeyEvent, assigned: Boolean): Boolean? =
        handle(event, assigned, android, null)

    @Synchronized
    private fun handle(event: KeyEvent, assigned: Boolean, route: Route, registration: Any?): Boolean? {
        val source = if (registration == null) "Android" else "key_manager"
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!down && event.action != KeyEvent.ACTION_UP) return null
        // Accessibility and the foreground window may both see the release of a claimed hold.
        if (!down && route.consumedRelease?.let { it.registration === registration && it.matches(event) } == true) return true
        val press = route.pending?.takeIf { it.registration === registration && it.matches(event) } ?: run {
            if (!assigned && event.keyCode != KeyEvent.KEYCODE_VOICE_ASSIST &&
                event.keyCode != KeyEvent.KEYCODE_ASSIST) return null
            if (!enabled()) return null
            // Never claim DOWN: it may be a short press owned by the native assistant.
            if (!down || event.repeatCount != 0 || event.isCanceled) return false
            if (event.downTime < 0 || event.eventTime < event.downTime) return false
            Press(event, session()?.takeUnless { calling() }, registration).also { route.pending = it }
        }
        if (!down) route.pending = null
        if (press.claimed) {
            if (!down) {
                route.consumedRelease = press
                report("Siri: $source release consumed=true")
            }
            return true
        }
        val token = press.owner.get()
        if (token == null || event.isCanceled || cancelledDown == press.down || session() !== token || !enabled() || calling()) {
            cancelledDown = press.down
            press.owner.clear()
            return false
        }
        val duration = event.eventTime - press.down
        if (duration < 0 || (!event.isLongPress && duration < ViewConfiguration.getLongPressTimeout())) {
            if (!down) report("Siri: $source short durationMs=$duration consumed=false")
            return false
        }
        press.claimed = dispatch(token, event, source)
        if (!down && press.claimed) route.consumedRelease = press
        report("Siri: $source hold durationMs=$duration consumed=${press.claimed}")
        return press.claimed
    }

    private fun dispatch(token: Any, event: KeyEvent, source: String): Boolean {
        val now = SystemClock.uptimeMillis()
        // The window can receive a translated key with a slightly different timestamp.
        val samePress = lastDown == event.downTime || (event.downTime < lastHoldAt && lastDown < event.eventTime)
        if (lastOwner.get() === token && (samePress || now - lastRequestAt < WheelSiriKey.REPEAT_GAP_MILLIS)) {
            report("Siri: source=$source duplicate hold")
            return true
        }
        val queued = request(token)
        if (queued) {
            lastOwner = WeakReference(token)
            lastDown = event.downTime
            lastHoldAt = event.eventTime
            lastRequestAt = now
        }
        report("Siri: source=$source hold queued=$queued")
        return queued
    }
}
