package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless.PioneerAdapter.Companion.A2DP
import com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless.PioneerAdapter.Companion.AUDIO_MASK
import com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless.PioneerAdapter.Companion.HFP

/** A saved CEAM profile edit belongs to one phone, even across process death. */
internal class PioneerHandsFreeLease(
    private val target: String,
    private val journal: SharedPreferences,
    private val radio: Radio,
    private val log: (String) -> Unit,
    private val await: (() -> Boolean) -> Boolean = ::awaitChange,
) {
    data class State(val device: PairedDevice, val configured: Int, val connected: Int, val busy: Boolean)
    interface Radio {
        /** Null if there is no unique, fully identified phone or a read failed. */
        fun read(): State?
        fun phoneIdle(): Boolean
        fun retain(device: PairedDevice, mask: Int): Boolean
        fun restore(device: PairedDevice, mask: Int): Boolean
    }

    private data class Change(val address: String, val original: Int, val retained: Int) {
        fun valid() = original in 1..0xff && original and AUDIO_MASK == AUDIO_MASK &&
            PioneerAppleSerialProfilePolicy.hasAppleSerial(original) && retained == original and HFP.inv()
    }

    private fun state(): State? = radio.read()?.takeIf {
        PioneerBlueforceNative.sameAddress(it.device.address, target) &&
            it.configured in 0..0xff && it.connected in 0..0xff
    }

    private fun candidate() = state()?.takeIf {
        !it.busy && it.connected and AUDIO_MASK == AUDIO_MASK && radio.phoneIdle()
    }

    private var owned = false

    fun acquire(current: () -> Boolean) {
        if (owned || !current() || journal.all.isNotEmpty()) return
        val before = candidate() ?: return log("Pioneer HFP skipped: phone not eligible")
        val change = Change(target, before.configured, before.configured and HFP.inv())
        if (!change.valid()) return
        check(journal.edit().putString("address", target).putInt("original", change.original)
            .putInt("retained", change.retained).commit())
        var issued = false
        var confirmed = false
        try {
            // The SDK can replace a device handle while the journal is being committed.
            val fresh = candidate() ?: return
            if (fresh.device.handle != before.device.handle || fresh.configured != before.configured ||
                fresh.connected != before.connected || !current()) return
            issued = true
            owned = true
            val accepted = radio.retain(fresh.device, change.retained)
            val settled = await {
                val after = state() ?: return@await false
                !after.busy && after.configured == change.retained && after.connected and AUDIO_MASK == A2DP
            }
            confirmed = accepted && settled && current()
            log("Pioneer HFP isolation accepted=$accepted confirmed=$confirmed")
        } finally {
            if (!issued) clear()
            else if (!confirmed) release()
        }
    }

    fun release() {
        if (owned) recover()
    }

    /** Also called before the next wireless attempt, with no active connection owner. */
    fun recover() {
        if (journal.all.isEmpty()) return
        val change = Change(journal.getString("address", null) ?: return,
            journal.getInt("original", -1), journal.getInt("retained", -1))
        if (!change.valid() || !PioneerBlueforceNative.sameAddress(change.address, target)) return
        val now = state() ?: return log("Pioneer HFP recovery pending: phone unavailable")
        if (now.busy) return log("Pioneer HFP recovery pending: radio busy")
        if (now.configured == change.original) {
            clear()
            return
        }
        if (now.configured != change.retained || (now.connected and HFP != 0 && !radio.phoneIdle())) {
            log("Pioneer HFP recovery pending: profile changed or phone busy")
            return
        }
        val accepted = radio.restore(now.device, change.original)
        val restored = await {
            val after = state() ?: return@await false
            !after.busy && after.configured == change.original && after.connected and AUDIO_MASK == AUDIO_MASK
        }
        if (restored) clear()
        log("Pioneer HFP restore accepted=$accepted confirmed=$restored")
    }

    private fun clear() {
        check(journal.edit().clear().commit())
        owned = false
    }

    companion object {
        private const val SETTLE_MS = 5_000L
        private const val POLL_MS = 250L
        private fun awaitChange(check: () -> Boolean): Boolean {
            val deadline = SystemClock.elapsedRealtime() + SETTLE_MS
            do {
                if (check()) return true
                Thread.sleep(POLL_MS)
            } while (SystemClock.elapsedRealtime() < deadline)
            return false
        }

        fun create(context: Context, target: String, adapter: PioneerAdapter, log: (String) -> Unit) =
            PioneerHandsFreeLease(target,
                context.getSharedPreferences("pioneer-wireless-hands-free", Context.MODE_PRIVATE),
                CeamHandsFreeRadio(adapter, PioneerBinder(log)), log)
    }
}

/** Keep the profile mask and connection state separate. CEAM persists a disconnect request. */
private class CeamHandsFreeRadio(
    private val adapter: PioneerAdapter,
    private val binder: PioneerBinder,
) : PioneerHandsFreeLease.Radio {
    override fun read(): PioneerHandsFreeLease.State? {
        val phone = adapter.paired().singleOrNull() ?: return null
        val configured = binder.output(81, phone.handle) ?: return null
        val connected = binder.output(80, phone.handle) ?: return null
        val busy = adapter.query("isConnecting") != false || binder.query(44) != listOf(0, 0) ||
            binder.query(134, 0) != listOf(0, 0)
        return PioneerHandsFreeLease.State(phone, configured, connected, busy)
    }

    override fun phoneIdle() = adapter.phoneIdle()
    override fun retain(device: PairedDevice, mask: Int) = adapter.retainProfiles(device, mask)
    override fun restore(device: PairedDevice, mask: Int) = adapter.connectProfiles(device, mask)
}
