package com.shilapi.xcertplay.vehicle

import android.view.KeyEvent
import android.view.ViewConfiguration
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.vehicle.api.VehicleMediaInput.Source
import java.lang.ref.WeakReference

/** One short press per direction across the Binder, window and media session. */
internal class CamryTrackKeys(
    private val session: () -> Any?,
    private val calling: () -> Boolean,
    private val send: (Command) -> Unit,
) {
    data class Command(val index: Int, val session: Any, val source: Source)

    private class Press(event: KeyEvent, owner: Any?, val registration: Any?) {
        val device = event.deviceId
        val down = event.downTime
        val owner = WeakReference(owner)
        fun matches(event: KeyEvent) = down == event.downTime && device == event.deviceId
    }

    // At most one entry per direction. Retain completed presses to reject duplicate Android copies.
    private val presses = mutableMapOf<Int, Press>()

    fun onKey(event: KeyEvent, index: Int, registration: Any? = null, directReady: Boolean = false): Boolean {
        if (index != CarPlayMediaButton.NEXT && index != CarPlayMediaButton.PREVIOUS) return false
        val owner = session() ?: return false
        if (registration == null && directReady) {
            synchronized(this) { presses[index]?.takeIf { it.registration == null }?.owner?.clear() }
            return true
        }
        val blocked = event.isCanceled || event.isLongPress || event.downTime < 0 ||
            event.eventTime < event.downTime || calling()
        val dispatch = synchronized(this) {
            val previous = presses[index]
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                (previous == null || event.downTime > previous.down)) {
                presses[index] = Press(event, owner.takeUnless { blocked }, registration)
            }
            val press = presses[index]?.takeIf { it.registration === registration && it.matches(event) }
                ?: return true
            if (blocked || press.owner.get() !== owner) press.owner.clear()
            if (event.action != KeyEvent.ACTION_UP) return true
            val eligible = press.owner.get() === owner
            press.owner.clear()
            eligible && event.eventTime - press.down in 0L until ViewConfiguration.getLongPressTimeout().toLong()
        }
        if (dispatch) send(Command(index, owner, if (registration == null) Source.ANDROID else Source.KEY_MANAGER))
        return true
    }
}
