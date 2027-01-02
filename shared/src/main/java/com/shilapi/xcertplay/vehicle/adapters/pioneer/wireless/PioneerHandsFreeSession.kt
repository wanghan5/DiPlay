package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import java.io.Closeable

/** The Wi-Fi handoff, initial AirPlay session and asynchronous serial teardown can finish in any order. */
internal class PioneerHandsFreeSession(
    private val lease: PioneerHandsFreeLease,
    private val cancelled: () -> Boolean,
    private val log: (String) -> Unit,
    private val dispatch: (() -> Unit) -> Unit = { work ->
        Thread(work, "pioneer-hands-free").apply { isDaemon = true; start() }
    },
) : Closeable {
    private var wifi = false
    private var released = false
    private var active = false
    @Volatile private var closed = false
    @Volatile private var wanted = false

    @Synchronized fun wifiReady() { wifi = true; update() }
    @Synchronized fun serialReleased() { released = true; update() }
    @Synchronized fun sessionActive(value: Boolean) { active = value; update() }

    private fun update() {
        val next = active && wifi && released
        if (closed || wanted == next) return
        wanted = next
        // Workers re-read the latest intent, including when callbacks arrive out of order.
        dispatch {
            synchronized(lease) {
                if (!closed) reconcile()
            }
        }
    }

    private fun current() = wanted && !closed && !cancelled()

    private fun reconcile() {
        try {
            if (current()) lease.acquire(::current) else lease.release()
        } catch (error: Exception) {
            log("Pioneer HFP change unconfirmed: ${error.javaClass.simpleName}")
        }
    }

    /** Called on connection teardown, outside the controller locks. Drain any in-flight profile write. */
    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        synchronized(lease) { reconcile() }
    }
}
