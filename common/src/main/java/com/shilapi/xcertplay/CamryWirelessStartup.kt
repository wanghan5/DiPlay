package com.shilapi.xcertplay

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.pioneer.CamryAdaptation
import com.shilapi.xcertplay.pioneer.PioneerDebugUpdateGuard
import java.util.UUID

/** Main-thread arbitration. Only an in-process, still-authorized wake can start a session. */
internal object CamryWirelessStartup {
    enum class Trigger { BOOT, PHONE }
    private data class Request(
        val trigger: Trigger,
        val phone: String,
        val id: String = UUID.randomUUID().toString(),
        val expires: Long = SystemClock.elapsedRealtime() + REQUEST_TTL_MS,
    ) {
        fun valid() = SystemClock.elapsedRealtime() < expires
    }
    private const val REQUEST_TTL_MS = 30_000L
    private var pending: Request? = null
    private var running: CamryServiceSession? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    const val ACTION = "com.shilapi.xcertplay.CAMRY_WIRELESS_START"
    private const val TOKEN = "request"
    // Give an immediately available window first choice of its exact canvas and display routes.
    private const val WINDOW_GRACE_MS = 1_500L

    internal fun eligible(context: Context, trigger: Trigger): Boolean {
        if (!CamryAdaptation.enabled(context) || !Disclaimer.acceptedForCurrentVersion(context) ||
            PioneerDebugUpdateGuard.isBusy() || CarPlayBackgroundSession.hasProjection() ||
            DiPlayPreferences.phoneAddress(context).isNullOrBlank() || DiPlayPreferences.askWhichIphone(context) ||
            AirPlayPersistence.loadMfiTarget(context) == MfiTarget.USB_CH341) return false
        val enabled = when (trigger) {
            Trigger.BOOT -> AirPlayPersistence.loadAutoStartOnBoot(context) &&
                DiPlayPreferences.autoConnect(context) && DiPlayPreferences.autoConnectWireless(context)
            Trigger.PHONE -> DiPlayPreferences.connectOnPhoneBluetooth(context)
        }
        if (!enabled) return false
        // A second display or a rotating/split canvas needs actual window measurements.
        if (AirPlayPersistence.loadClusterMapEnabled(context) || CarPlayRotation.enabled(context) ||
            SplitScreenSettings.enabled(context)) return false
        fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return granted(Manifest.permission.RECORD_AUDIO) &&
            (!AirPlayPersistence.loadLocationReportingEnabled(context) || granted(Manifest.permission.ACCESS_FINE_LOCATION)) &&
            WirelessPermissions.required(AirPlayPersistence.loadWirelessHotspotMode(context), Build.VERSION.SDK_INT).all(::granted)
    }

    fun request(context: Context, trigger: Trigger) {
        if (!eligible(context, trigger)) return
        val phone = DiPlayPreferences.phoneAddress(context) ?: return
        if (pending?.let { it.phone == phone && it.valid() } == true) return
        val request = Request(trigger, phone)
        pending = request
        try {
            checkNotNull(ContextCompat.startForegroundService(context,
                Intent(context, DiPlaySessionService::class.java).setAction(ACTION).putExtra(TOKEN, request.id)))
            StartupDiagnosticSnapshot.background(context, "requested_${trigger.name}")
        } catch (failure: RuntimeException) {
            rejected(context, failure)
        }
    }

    fun rejected(context: Context, failure: RuntimeException) {
        pending = null
        StartupDiagnosticSnapshot.background(context, "service_rejected_${failure.javaClass.simpleName}")
    }

    fun begin(
        service: DiPlaySessionService,
        intent: Intent,
        startId: Int,
        launch: (CarPlayController) -> Unit = CarPlayController::start,
    ) {
        val request = pending
        if (request == null || request.id != intent.getStringExtra(TOKEN)) {
            if (!CarPlayBackgroundSession.hasSession()) service.stopSelf(startId)
            return
        }
        val app = service.applicationContext
        fun stillWanted() = pending === request && request.valid() && eligible(app, request.trigger) &&
            DiPlayPreferences.phoneAddress(app) == request.phone
        fun discard() {
            if (pending === request) pending = null
            if (!CarPlayBackgroundSession.hasSession()) service.stopSelf(startId)
        }
        main.postDelayed({
            if (!stillWanted()) {
                discard()
                return@postDelayed
            }
            val mfi = AirPlayPersistence.loadMfiTarget(app)
            // Provisioning can involve disk reads and certificate validation. Keep it off the looper.
            Thread({
                val setup = runCatching { DiPlayBootstrap.ensure(app, mfi) }
                main.post {
                    if (!stillWanted() || mfi != AirPlayPersistence.loadMfiTarget(app) || setup.isFailure) {
                        if (pending === request && setup.isFailure) {
                            StartupDiagnosticSnapshot.background(app, "authentication_setup_failed")
                        }
                        discard()
                        return@post
                    }
                    pending = null
                    val session = CamryServiceSession(app) { owner ->
                        if (running === owner) {
                            running = null
                            service.stopSelf(startId)
                        }
                    }
                    running = session
                    try {
                        session.start(launch)
                    } catch (failure: Exception) {
                        Log.w("DiPlay", "Background wireless startup failed: ${failure.javaClass.simpleName}")
                        session.finish("failed_${failure.javaClass.simpleName}")
                    }
                }
            }, "camry-wireless-setup").start()
        }, WINDOW_GRACE_MS)
    }

    fun adopted(context: Context) {
        val current = running ?: return
        if (!CarPlayBackgroundSession.isOwner(current)) return
        running = null
        current.releaseWindowWait()
        StartupDiagnosticSnapshot.background(context, "adopted")
        // The visible host may now request microphone and location foreground service types.
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DiPlaySessionService::class.java)) }
            .onFailure { Log.w("DiPlay", "Could not update session notification", it) }
    }

    fun cancel(reason: String, keepActive: Boolean = false) {
        pending = null
        if (!keepActive || !CarPlayBackgroundSession.active) running?.finish(reason)
    }
}
