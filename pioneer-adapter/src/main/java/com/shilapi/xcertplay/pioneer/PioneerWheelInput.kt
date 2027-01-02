package com.shilapi.xcertplay.pioneer

import android.view.KeyEvent
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One logical owner per controller. Only the registration worker touches the vendor service. */
class PioneerWheelInput internal constructor(
    private val onKey: (Input) -> Boolean,
    private val report: (String) -> Unit,
    private val client: PioneerKeyManager,
    private val worker: ScheduledThreadPoolExecutor,
    private val keyEnabled: (Int) -> Boolean = { true },
) : Closeable {
    constructor(
        onKey: (Input) -> Boolean,
        report: (String) -> Unit,
        keyEnabled: (Int) -> Boolean = { true },
    ) : this(
        onKey, report, PioneerKeyManager(),
        ScheduledThreadPoolExecutor(1) { task -> Thread(task, "pioneer-wheel").apply { isDaemon = true } },
        keyEnabled,
    )

    enum class Button(val code: Int) {
        NEXT(554), PREVIOUS(555), PLAY_PAUSE(567), PHONE(561), VOICE(570),
    }

    class Input internal constructor(
        val session: Any, val registration: Any, val button: Button, val event: KeyEvent,
    )

    private class Attempt(val session: Any) {
        val identity = Any()
        @Volatile var registered = false
    }

    @Volatile private var current: Attempt? = null
    private var closed = false
    private var retry: ScheduledFuture<*>? = null
    private var registration: Closeable? = null // Worker only.

    val ready: Boolean get() = current?.registered == true

    @Synchronized
    fun sessionChanged(session: Any, active: Boolean) {
        if (closed) return
        val ownsSession = current?.session === session
        if ((active && ownsSession) || (!active && !ownsSession)) return
        val next = if (active) Attempt(session) else null
        current = next
        retry?.cancel(false)
        status(if (active) "registering" else "stopped")
        worker.execute {
            release()
            if (next != null) register(next, FIRST_RETRY_MS)
        }
    }

    private fun register(attempt: Attempt, backoff: Long) {
        if (current !== attempt) return
        val connection = try {
            client.listen(
                onEvent = { event -> dispatch(attempt, event) },
                lost = { failed(attempt, FIRST_RETRY_MS, "service disconnected") },
            )
        } catch (failure: Exception) {
            failed(attempt, backoff, failure.javaClass.simpleName + ": " + failure.message)
            return
        }
        synchronized(this) {
            if (current === attempt) {
                registration = connection
                attempt.registered = true
                status("registered")
                return
            }
        }
        // The session or service changed while the blocking registration was in flight.
        closeConnection(connection)
    }

    private fun dispatch(attempt: Attempt, event: KeyEvent): Boolean {
        if (current !== attempt || !attempt.registered) return false
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        val button = Button.entries.firstOrNull { it.code == event.keyCode } ?: return false
        return try {
            if (!keyEnabled(event.keyCode)) return false
            onKey(Input(attempt.session, attempt.identity, button, event))
        } catch (failure: Exception) {
            report("Vehicle: wheel callback failed ${failure.javaClass.simpleName}")
            false
        }
    }

    @Synchronized
    private fun failed(attempt: Attempt, delay: Long, error: String) {
        if (current !== attempt) return
        val next = Attempt(attempt.session)
        current = next
        status("failed", error, delay)
        retry = worker.schedule({
            if (current === next) {
                release()
                register(next, (delay * 2).coerceAtMost(MAX_RETRY_MS))
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    private fun status(state: String, error: String? = null, delay: Long = 0) {
        PioneerDebugRuntime.steeringWheelState = JSONObject()
            .put("policy", POLICY).put("state", state).put("registered", ready)
            .put("retryMs", delay).put("error", error ?: JSONObject.NULL).toString()
        report("Vehicle: wheel state=$state retryMs=$delay${error?.let { " error=$it" }.orEmpty()}")
    }

    private fun closeConnection(connection: Closeable) {
        runCatching { connection.close() }.onFailure { report("Vehicle: wheel unregister failed ${it.javaClass.simpleName}") }
    }

    private fun release() {
        registration?.let(::closeConnection)
        registration = null
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        current = null
        retry?.cancel(false)
        status("closed")
        worker.execute { release() }
        worker.shutdown()
    }

    internal companion object {
        const val POLICY = "DIRECT_KEY_MANAGER"
        const val IDLE_STATE = """{"policy":"$POLICY","state":"idle","registered":false}"""
        const val FIRST_RETRY_MS = 250L
        const val MAX_RETRY_MS = 8_000L
    }
}
