package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import com.shilapi.xcertplay.pioneer.PioneerUsbPolicy
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream

/** This backend never replaces a standard Bluetooth path unless explicitly selected. */
object PioneerVehicleWireless {
    data class Phone(val name: String, val address: String)
    fun supported(): Boolean = com.shilapi.xcertplay.pioneer.CamryAdaptation.enabled()
    /** Passive diagnostic snapshot: no adapter initialization, native callbacks or recovery. */
    fun diagnosticSnapshot(target: String?): String {
        if (!supported()) return "Camry adaptation disabled"
        return PioneerBluetoothSnapshot.diagnosticReport(target)
    }
    fun phones(): List<Phone> {
        PioneerBlueforceNative.verifyRuntime()
        check(supported()) { "Camry A-navigation adaptation is disabled" }
        return PioneerBluetoothSnapshot().phones()
    }
    internal fun preflight(
        context: Context, target: String?, cancelled: AtomicBoolean, log: (String) -> Unit,
        readiness: PioneerBluetoothReadiness, waiting: () -> Unit, initialState: (Boolean) -> Unit,
    ): String {
        check(supported()) { "Camry A-navigation adaptation is disabled" }
        com.shilapi.xcertplay.media.PioneerNativeOpusEncoder.configure(context)
        PioneerBlueforceNative.verifyRuntime()
        synchronized(lock) { leases.prepare { readiness.invalidate(); it.close() } }
        val snapshot = PioneerBluetoothSnapshot(log)
        var selectedAddress: String? = null
        var firstRead = true
        PioneerBluetoothWait.await(context, {
            selectedAddress = snapshot.connectedAddress(target)
            if (firstRead) {
                firstRead = false
                initialState(selectedAddress != null)
            }
            if (selectedAddress == null) readiness.invalidate()
            selectedAddress != null
        }, cancelled::get, waiting, log)
        val address = checkNotNull(selectedAddress)
        if (PioneerUsbPolicy.matchesModel()) synchronized(lock) {
            leases.prepare { readiness.invalidate(); it.close() }
            if (!cancelled.get()) {
                try {
                    PioneerHandsFreeLease.create(context, address, readiness.adapter, log).recover()
                } catch (error: Exception) {
                    log("Pioneer HFP recovery deferred: ${error.javaClass.simpleName}")
                }
            }
        }
        val selected = readiness.awaitStable(address)
        val baseline=PioneerCallbackRepair(context,cancelled,log).audit()
        val active=baseline.ports.filter { it.connected || it.lowerStatus!=0 }
        if(active.isNotEmpty()) {
            check(active.size==1 && active.single().index==0 && active.single().connected &&
                active.single().lowerStatus==0 && PioneerBlueforceNative.sameAddress(active.single().address,selected.address) &&
                PioneerCallbackRepair.ownsPreviousPort(context,selected.address,active.single().uuid)) {
                "Vehicle serial port is already in use by an unconfirmed owner"
            }
            // Actual disconnect is performed by prepareBaseline, after all ownership checks.
        }
        return selected.address
    }
    internal fun localBluetoothAddress(): String {
        check(supported()) { "Camry adaptation is disabled" }
        val adapter = PioneerAdapter().apply { initialize() }
        return requireLocalAddress(adapter)
    }

    private fun requireLocalAddress(adapter: PioneerAdapter): String {
        val address = (adapter.query("getAddress") as? String).orEmpty()
        check(address.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")) &&
            address != "02:00:00:00:00:00" && address != "00:00:00:00:00:00") {
            "Invalid vehicle Bluetooth address"
        }
        return address
    }

    private val lock=Any()
    private val leases=RetryableLeaseOwner<Connection>()
    internal fun connect(
        context: Context, target: String?, cancelled: AtomicBoolean, log: (String) -> Unit,
        readiness: PioneerBluetoothReadiness,
    ): Connection = synchronized(lock) {
        check(supported()) { "Camry A-navigation adaptation is disabled" }
        // A failed close retains ownership. Retrying first retries that same lease,
        // rather than stealing it or permanently blocking every future connection.
        leases.prepare { readiness.invalidate(); it.close() }
        val address = target?.takeIf { it.isNotBlank() }
            ?: checkNotNull(PioneerBluetoothSnapshot(log).connectedAddress(null)) {
                "Select an iPhone paired in the original vehicle Bluetooth settings"
            }
        val verified = readiness.awaitStable(address)
        val connection = PioneerSerialConnection(context, readiness, cancelled, log, verified)
        val handsFree = if (PioneerUsbPolicy.matchesModel()) PioneerHandsFreeSession(
            PioneerHandsFreeLease.create(context, verified.address, readiness.adapter, log), cancelled::get, log,
        ) else null
        val lease = Connection(connection, requireLocalAddress(readiness.adapter), verified.address, log, handsFree)
        leases.claim(lease)
        try { lease.attach(connection.connect());lease }
        catch(failure: Throwable) {
            try { leases.release(lease) { connection.close() } } catch(cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
    class Connection internal constructor(private val serial: PioneerSerialConnection,
        val bluetoothAddress: String, val phoneAddress: String, private val log: (String) -> Unit,
        private val handsFree: PioneerHandsFreeSession?) : Closeable {
        internal fun wifiReady() { handsFree?.wifiReady() }
        internal fun carPlayActive(active: Boolean) { handsFree?.sessionActive(active) }
        private val bootstrapClosed=AtomicBoolean(false)
        private lateinit var source: BlockingDuplexByteStream
        internal fun attach(stream: BlockingDuplexByteStream) { source=stream }
        val stream: BlockingDuplexByteStream = object : BlockingDuplexByteStream {
            override fun send(data: ByteArray) = source.send(data)
            override fun recv(maxBytes: Int,timeoutMillis: Long)=source.recv(maxBytes,timeoutMillis)
            override fun close() {
                if(bootstrapClosed.compareAndSet(false,true)) {
                    source.close()
                    // Never wait for vendor Binder callbacks under the controller's session lock.
                    Thread({ runCatching {
                        serial.closeBootstrap()
                        handsFree?.serialReleased()
                    }.onFailure {
                        log("Pioneer bootstrap release pending: ${it.javaClass.simpleName}")
                    } },"pioneer-wireless-bootstrap-release").apply { isDaemon=true;start() }
                }
            }
        }
        override fun close() = synchronized(lock) {
            leases.release(this) {
                handsFree?.close()
                serial.close()
            }
        }
    }
}
