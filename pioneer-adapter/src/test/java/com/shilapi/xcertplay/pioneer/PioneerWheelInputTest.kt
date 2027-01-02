package com.shilapi.xcertplay.pioneer

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.view.KeyEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerWheelInputTest {
    private val service = object : Binder() {
        var listener: IBinder? = null
        var registrations = 0
        var releases = 0
        var mode = -1

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface("jp.pioneer.ceam.KeyManager.IKeyManager")
            val callback = data.readStrongBinder()
            when (code) {
                1 -> {
                    mode = data.readInt()
                    registrations++
                    listener = callback
                }
                2 -> {
                    check(callback === listener)
                    releases++
                    listener = null
                }
                else -> return false
            }
            return true // Some firmware sends no exception header.
        }
    }
    private val remote = object : IBinder by service {
        lateinit var death: IBinder.DeathRecipient
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { death = recipient }
    }
    @Volatile private var available = true
    private val states = LinkedBlockingQueue<JSONObject>()
    private val received = mutableListOf<PioneerWheelInput.Input>()
    private val disabled = mutableSetOf<Int>()
    private val worker = ScheduledThreadPoolExecutor(1)
    private val wheel = PioneerWheelInput(
        onKey = { received.add(it); it.button != PioneerWheelInput.Button.VOICE },
        report = { states.add(JSONObject(PioneerDebugRuntime.steeringWheelState)) },
        client = PioneerKeyManager { if (available) remote else null },
        worker = worker,
        keyEnabled = { it !in disabled },
    )

    @After fun dispose() {
        wheel.close()
        assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
    }

    private fun state(name: String): JSONObject {
        val status = checkNotNull(states.poll(5, TimeUnit.SECONDS)) { "Missing $name" }
        assertEquals(name, status.getString("state"))
        return status
    }

    private fun send(code: Int, listener: IBinder = checkNotNull(service.listener)): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("jp.pioneer.ceam.KeyManager.IKeyManagerListener")
            data.writeInt(1)
            KeyEvent(15, 42, KeyEvent.ACTION_UP, code, 0).writeToParcel(data, 0)
            assertTrue(listener.transact(1, data, reply, 0))
            reply.readException()
            return reply.readInt() == 1
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Test fun transfersOnlySupportedKeysAndReturnsTheGestureDecision() {
        val owner = Any()
        wheel.sessionChanged(owner, true)
        state("registering")
        state("registered")
        assertTrue(wheel.ready)
        assertEquals(5, service.mode)
        assertTrue(send(554))
        assertTrue(send(555))
        assertFalse(send(570))
        assertFalse(send(KeyEvent.KEYCODE_HOME))
        assertTrue(send(567))
        assertTrue(send(561))
        assertEquals(listOf(
            PioneerWheelInput.Button.NEXT,
            PioneerWheelInput.Button.PREVIOUS,
            PioneerWheelInput.Button.VOICE,
            PioneerWheelInput.Button.PLAY_PAUSE,
            PioneerWheelInput.Button.PHONE,
        ), received.map { it.button })
        assertTrue(received.all { it.session === owner && it.event.downTime == 15L && it.event.eventTime == 42L })
    }

    @Test fun aDisabledKeyIsNotConsumedAndDoesNotReachTheCallback() {
        wheel.sessionChanged(Any(), true)
        state("registering")
        state("registered")
        disabled += 561
        assertFalse(send(561))
        assertTrue(send(555))
        assertEquals(listOf(PioneerWheelInput.Button.PREVIOUS), received.map { it.button })
        disabled.clear()
        assertTrue(send(561))
        assertEquals(listOf(PioneerWheelInput.Button.PREVIOUS, PioneerWheelInput.Button.PHONE),
            received.map { it.button })
    }

    @Test fun replacingSessionInvalidatesListenerAndLateStopCannotDetachReplacement() {
        val first = Any()
        val second = Any()
        wheel.sessionChanged(first, true)
        state("registering")
        state("registered")
        val old = checkNotNull(service.listener)
        wheel.sessionChanged(first, true)
        wheel.sessionChanged(second, true)
        assertFalse(send(554, old))
        wheel.sessionChanged(first, false)
        state("registering")
        state("registered")
        assertTrue(send(555))
        assertSame(second, received.single().session)
        wheel.sessionChanged(second, false)
        state("stopped")
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertFalse(wheel.ready)
        assertNull(service.listener)
        assertEquals(2, service.registrations)
        assertEquals(2, service.releases)
    }

    @Test fun retriesUntilAvailableAndReplacesDeadBinderWithinTheSameSession() {
        available = false
        wheel.sessionChanged(Any(), true)
        state("registering")
        assertEquals(250, state("failed").getInt("retryMs"))
        assertEquals(500, state("failed").getInt("retryMs"))
        available = true
        state("registered")
        assertTrue(send(554))
        val old = checkNotNull(service.listener)
        remote.death.binderDied()
        assertEquals(250, state("failed").getInt("retryMs"))
        assertFalse(send(554, old))
        state("registered")
        assertTrue(send(554))
        assertNotSame(received.first().registration, received.last().registration)
    }

    @Test fun closingWhileUnavailableCancelsRetry() {
        available = false
        wheel.sessionChanged(Any(), true)
        state("registering")
        state("failed")
        wheel.close()
        available = true
        state("closed")
        assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(0, service.registrations)
    }
}
