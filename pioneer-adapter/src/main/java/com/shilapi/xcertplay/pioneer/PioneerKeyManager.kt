package com.shilapi.xcertplay.pioneer

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.view.KeyEvent
import java.io.Closeable

/** CEAM key_manager wire format. The service accepts an empty reply on success. */
internal class PioneerKeyManager(
    private val lookup: () -> IBinder? = {
        Class.forName("android.os.ServiceManager").getMethod("checkService", String::class.java)
            .invoke(null, "key_manager") as? IBinder
    },
) {
    fun listen(onEvent: (KeyEvent) -> Boolean, lost: () -> Unit): Closeable {
        val service = checkNotNull(lookup()) { "key_manager unavailable" }
        val listener = Listener(onEvent)
        val death = IBinder.DeathRecipient { listener.dispatch = null; lost() }
        service.linkToDeath(death, 0)
        val connection = Closeable {
            listener.dispatch = null
            runCatching { service.unlinkToDeath(death, 0) }
            if (service.isBinderAlive) service.update(listener, UNREGISTER)
        }
        try {
            service.update(listener, REGISTER)
            check(service.isBinderAlive) { "key_manager disconnected" }
            return connection
        } catch (failure: Exception) {
            runCatching { connection.close() }.onFailure(failure::addSuppressed)
            throw failure
        }
    }

    private fun IBinder.update(listener: Listener, operation: Int) {
        val request = Parcel.obtain()
        val response = Parcel.obtain()
        try {
            request.writeInterfaceToken(MANAGER)
            request.writeStrongBinder(listener)
            if (operation == REGISTER) request.writeInt(WHEEL_MODE)
            check(transact(operation, request, response, 0)) { "key_manager rejected transaction $operation" }
            if (response.dataAvail() > 0) response.readException()
        } finally {
            request.recycle()
            response.recycle()
        }
    }

    private class Listener(@Volatile var dispatch: ((KeyEvent) -> Boolean)?) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(LISTENER)
                return true
            }
            if (code !in KEY_EVENT..CLIENT_PID) return super.onTransact(code, data, reply, flags)
            if (reply == null) return false
            data.enforceInterface(LISTENER)
            val result = when (code) {
                KEY_EVENT -> {
                    val consumed = data.readInt() != 0 && dispatch?.invoke(KeyEvent.CREATOR.createFromParcel(data)) == true
                    if (consumed) 1 else 0
                }
                CLIENT_ALIVE -> 1
                else -> Process.myPid()
            }
            reply.writeNoException()
            reply.writeInt(result)
            return true
        }
    }

    private companion object {
        const val MANAGER = "jp.pioneer.ceam.KeyManager.IKeyManager"
        const val LISTENER = "jp.pioneer.ceam.KeyManager.IKeyManagerListener"
        const val REGISTER = IBinder.FIRST_CALL_TRANSACTION
        const val UNREGISTER = REGISTER + 1
        const val WHEEL_MODE = 5
        const val KEY_EVENT = IBinder.FIRST_CALL_TRANSACTION
        const val CLIENT_ALIVE = KEY_EVENT + 1
        const val CLIENT_PID = KEY_EVENT + 2
    }
}
