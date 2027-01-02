package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerHandsFreeLeaseTest {
    private val journal get() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("hands-free-test", Context.MODE_PRIVATE)
    private val phone = PairedDevice(Any(), "iPhone", "AA:BB:CC:DD:EE:FF", 5)
    private val original = PioneerHandsFreeLease.State(phone, configured = 0x83, connected = 3, busy = false)
    private var snapshot: PioneerHandsFreeLease.State? = original
    private var idle = true
    private var cancelled = false
    private val writes = mutableListOf<Int>()
    private val pending = mutableListOf<() -> Unit>()
    private var onRetain: () -> Unit = {}
    private var onRead: () -> Unit = {}
    private val radio = object : PioneerHandsFreeLease.Radio {
        override fun read(): PioneerHandsFreeLease.State? {
            onRead()
            return snapshot
        }
        override fun phoneIdle() = idle
        override fun retain(device: PairedDevice, mask: Int): Boolean {
            assertEquals(phone.address, journal.getString("address", null))
            assertEquals(snapshot!!.configured, journal.getInt("original", -1))
            assertEquals(mask, journal.getInt("retained", -1))
            writes += mask
            snapshot = snapshot!!.copy(configured = mask, connected = 2)
            onRetain()
            return true
        }
        override fun restore(device: PairedDevice, mask: Int): Boolean {
            assertSame(snapshot!!.device, device)
            writes += mask
            snapshot = snapshot!!.copy(configured = mask, connected = 3)
            return true
        }
    }
    private fun lease() = PioneerHandsFreeLease(phone.address, journal, radio, {}, await = { it() })
    private fun session() = PioneerHandsFreeSession(lease(), { cancelled }, {}, pending::add)
    private fun drain() { while (pending.isNotEmpty()) pending.removeAt(0).invoke() }

    @Before fun reset() { journal.edit().clear().commit() }

    @Test fun everyHandoffOrderRequiresAllThreeSignalsAndRestoresOnEnd() {
        for (order in listOf("aws", "asw", "was", "wsa", "saw", "swa")) {
            writes.clear()
            val session = session()
            for (event in order) {
                drain()
                assertTrue(writes.isEmpty())
                when (event) {
                    'a' -> session.sessionActive(true)
                    'w' -> session.wifiReady()
                    's' -> session.serialReleased()
                }
            }
            session.sessionActive(true)
            drain()
            assertEquals(listOf(0x82), writes)
            session.sessionActive(false)
            drain()
            session.close()
            assertEquals(listOf(0x82, 0x83), writes)
            assertEquals(original, snapshot)
            assertTrue(journal.all.isEmpty())
        }
    }

    @Test fun fallbackAndCloseBeforeQueuedWorkNeverTouchBluetooth() {
        val session = session()
        session.sessionActive(true)
        drain()
        assertTrue(writes.isEmpty())
        session.wifiReady()
        session.serialReleased()
        session.close()
        drain()
        assertTrue(writes.isEmpty())
    }

    @Test fun closingAnActiveConnectionRestoresEvenWithoutSessionEnded() {
        val session = session()
        session.wifiReady()
        session.serialReleased()
        session.sessionActive(true)
        drain()
        cancelled = true
        session.close()
        session.sessionActive(true)
        drain()
        assertEquals(listOf(0x82, 0x83), writes)
    }

    @Test fun onlyHfpChangesAndOriginalMaskSurvivesProcessDeathAndHandleChange() {
        snapshot = original.copy(configured = 0x8f)
        lease().acquire { true }
        assertEquals(listOf(0x8e), writes)
        snapshot = snapshot!!.copy(device = phone.copy(handle = 9))
        lease().recover()
        lease().recover()
        assertEquals(listOf(0x8e, 0x8f), writes)
        assertTrue(journal.all.isEmpty())
    }

    @Test fun missingOrAmbiguousPhoneBusyRadioCallAndSingleProfileAreUntouched() {
        for (sample in listOf(null, original.copy(device = phone.copy(address = "00:11:22:33:44:55")),
            original.copy(busy = true), original.copy(connected = 1), original.copy(connected = 2),
            original.copy(configured = 3), original.copy(configured = 0x82),
            original.copy(configured = 0x183), original.copy(connected = -1))) {
            snapshot = sample
            lease().acquire { true }
        }
        snapshot = original
        idle = false
        lease().acquire { true }
        assertTrue(writes.isEmpty())
        assertTrue(journal.all.isEmpty())
    }

    @Test fun handleChangesDuringJournalCommitCancelTheWrite() {
        var reads = 0
        onRead = { if (++reads == 2) snapshot = original.copy(device = phone.copy(handle = 9)) }
        lease().acquire { true }
        assertTrue(writes.isEmpty())
        assertTrue(journal.all.isEmpty())
    }

    @Test fun cancellationDuringTheWriteRollsBackImmediately() {
        onRetain = { cancelled = true }
        lease().acquire { !cancelled }
        assertEquals(listOf(0x82, 0x83), writes)
        assertTrue(journal.all.isEmpty())
    }

    @Test fun aLostMusicConnectionRollsBackEvenWhenTheSdkAcceptedTheWrite() {
        onRetain = { snapshot = snapshot!!.copy(connected = 0) }
        lease().acquire { true }
        assertEquals(listOf(0x82, 0x83), writes)
        assertTrue(journal.all.isEmpty())
    }

    @Test fun recoveryNeverOverwritesOtherPhonesOrDriverChanges() {
        lease().acquire { true }
        val retained = snapshot!!
        for (changed in listOf(null, retained.copy(busy = true), retained.copy(configured = 2),
            retained.copy(device = phone.copy(address = "11:22:33:44:55:66")))) {
            snapshot = changed
            lease().recover()
            assertFalse(journal.all.isEmpty())
        }
        snapshot = original
        lease().recover()
        assertTrue(journal.all.isEmpty())
        assertEquals(listOf(0x82), writes)
    }

    @Test fun failedReadbackLeavesRecoveryForTheNextAttempt() {
        onRetain = { snapshot = null }
        lease().acquire { true }
        assertFalse(journal.all.isEmpty())
        snapshot = original.copy(configured = 0x82, connected = 2)
        lease().recover()
        assertEquals(listOf(0x82, 0x83), writes)
        assertTrue(journal.all.isEmpty())
    }
}
