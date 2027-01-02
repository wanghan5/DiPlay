package com.shilapi.xcertplay

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import com.shilapi.xcertplay.pioneer.CamryAdaptation
import com.shilapi.xcertplay.telecom.PhoneAudioRoute
import com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless.PioneerBootApFrequency

/** System broadcasts only. A warm resume can reuse the same process and the same Home activity. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            PioneerCardStartupService.start(context)
            return
        }
        if (action == Intent.ACTION_BOOT_COMPLETED) PioneerCardStartupService.start(context)
        // Do not mirror phone addresses, credentials or opt-ins into device-protected storage.
        if (Build.VERSION.SDK_INT >= 24 && !context.getSystemService(UserManager::class.java).isUserUnlocked) {
            Log.i(TAG, "Waiting for unlocked boot before reading connection settings")
            return
        }
        if (action == RETRY_BOOT) {
            val deadline = intent.getLongExtra(DEADLINE, 0L)
            if (deadline > SystemClock.uptimeMillis() && CamryAdaptation.enabled(context)) {
                tryLaunch(context, BootRequest(Intent.ACTION_BOOT_COMPLETED, deadline))
            }
            return
        }
        val event = if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            if (!CamryAdaptation.enabled(context)) return
            Intent.ACTION_BOOT_COMPLETED
        } else action
        val cold = event == Intent.ACTION_BOOT_COMPLETED
        val enabled = AirPlayPersistence.loadAutoStartOnBoot(context)
        if (cold) {
            StartupDiagnosticSnapshot.received(context, enabled)
            PhoneAudioRoute.attach(context)
        }
        val camry = CamryAdaptation.enabled(context)
        if (!camry && !cold) return
        if (camry && event == SUSPEND) {
            CamryWirelessStartup.cancel("suspended", keepActive = true)
            window.suspendVehicle()
            pendingLaunch = null
            bootHotspotAuthorizedUntil = 0
            cancelCheck(context)
            return
        }
        val usb = event == UsbManager.ACTION_USB_DEVICE_ATTACHED
        if (usb) {
            // The USB receiver owns normal hot-plug. Only consider early boot here.
            if (!intent.hasExtra(UsbManager.EXTRA_DEVICE) || earlyCheck != null ||
                StartupDiagnosticSnapshot.receivedThisBoot(context) || gateReady() != false) return
        } else {
            if (!cold && event != RESUME && event != QUICK_BOOT) return
            if (camry) {
                cancelCheck(context)
                window.resumeVehicle()
            }
        }
        tryLaunch(context, BootRequest(event))
    }

    private data class BootRequest(
        val event: String,
        val deadline: Long = SystemClock.uptimeMillis() + BOOT_TIMEOUT_MS,
        val readyAt: Long? = null,
    )

    private fun tryLaunch(context: Context, request: BootRequest) {
        val event = request.event
        val cold = event == Intent.ACTION_BOOT_COMPLETED
        val wake = event == RESUME || event == QUICK_BOOT
        val usb = event == UsbManager.ACTION_USB_DEVICE_ATTACHED
        val camry = CamryAdaptation.enabled(context)
        if (!AirPlayPersistence.loadAutoStartOnBoot(context) || (!camry && !cold)) return
        val now = SystemClock.elapsedRealtime()
        if (camry && (CarPlayBackgroundSession.hasProjection() || !window.canLaunch(now, wake))) return
        val wireless = camry && DiPlayPreferences.autoConnect(context) && DiPlayPreferences.autoConnectWireless(context)
        if (usb && !wireless) return
        if (wireless) {
            val ready = gateReady()
            val uptime = SystemClock.uptimeMillis()
            val readyAt = if (ready == true) request.readyAt ?: uptime else null
            if (ready == false || (usb && (readyAt == null || uptime - readyAt < SURFACE_SETTLE_MS))) {
                if (uptime >= request.deadline) {
                    Log.w(TAG, "CAMRY_WIRELESS phase=BOOT_GATE_TIMEOUT source=$event")
                    return
                }
                scheduleCheck(context, request.copy(readyAt = readyAt))
                return
            }
        }
        // BOOT_COMPLETED and resume are authoritative even on ROMs hiding SystemProperties.
        if (wireless) {
            PioneerBootApFrequency.prepare(context, event)
            bootHotspotAuthorizedUntil = now + BOOT_HOTSPOT_WINDOW_MS
            CamryWirelessStartup.request(context, CamryWirelessStartup.Trigger.BOOT)
        }
        val launch = Intent(context, DiPlayActivity::class.java)
            .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (camry) {
            pendingLaunch = java.util.UUID.randomUUID().toString()
            launch.putExtra(LAUNCH_TOKEN, pendingLaunch).putExtra(GATE_OPENED_AT, now)
            Log.i(TAG, "CAMRY_WIRELESS phase=BOOT_GATE_OPENED monoMs=$now source=$event")
        }
        if (!wake) WheelKeyServiceReset.bootLaunch()
        try {
            context.startActivity(launch)
            if (camry) window.launched(now)
            if (cold) StartupDiagnosticSnapshot.launchResult(context)
        } catch (error: RuntimeException) {
            pendingLaunch = null
            if (cold) StartupDiagnosticSnapshot.launchResult(context, error)
            Log.w(TAG, "Auto-start could not launch DiPlayActivity", error)
        }
    }

    internal companion object {
        const val SUSPEND = "jp.pioneer.ceam.EXTEND_ACTION_SUSPEND"
        const val RESUME = "jp.pioneer.ceam.EXTEND_ACTION_RESUME"
        const val QUICK_BOOT = "android.intent.action.QUICKBOOT_POWERON"
        const val GATE_OPENED_AT = "camry_boot_gate_mono_ms"
        private const val RETRY_BOOT = "com.shilapi.xcertplay.RETRY_BOOT"
        private const val DEADLINE = "deadline"
        private const val LAUNCH_TOKEN = "camry_start_request"
        private const val TAG = "xcertplay-boot"
        private const val SURFACE_SETTLE_MS = 5_000L
        private const val BOOT_TIMEOUT_MS = 90_000L
        private const val CHECK_INTERVAL_MS = 500L
        private const val BOOT_HOTSPOT_WINDOW_MS = 30_000L
        private val window = CamryWakeWindow()
        private var pendingLaunch: String? = null
        @Volatile private var bootHotspotAuthorizedUntil = 0L

        fun consumeLaunch(intent: Intent): Boolean {
            val token = pendingLaunch ?: return false
            if (intent.getStringExtra(LAUNCH_TOKEN) != token) return false
            pendingLaunch = null
            intent.removeExtra(LAUNCH_TOKEN)
            val age = SystemClock.elapsedRealtime() - intent.getLongExtra(GATE_OPENED_AT, -1L)
            return age in 0..BOOT_HOTSPOT_WINDOW_MS
        }

        @Synchronized fun consumeBootHotspotCheck(): Boolean {
            if (SystemClock.elapsedRealtime() >= bootHotspotAuthorizedUntil) return false
            bootHotspotAuthorizedUntil = 0L
            return true
        }

        // Unknown properties cannot establish early USB boot, or veto a system wake.
        private fun gateReady(): Boolean? = runCatching {
            val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
            val completed = get.invoke(null, "sys.boot_completed") as String
            val animation = get.invoke(null, "init.svc.bootanim") as String
            when {
                completed == "0" || animation == "running" -> false
                completed == "1" && animation == "stopped" -> true
                else -> null
            }
        }.getOrNull()

        // Pioneer can adjust elapsedRealtime during cold boot. Delay the USB fallback on uptime.
        private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
        private var earlyCheck: Runnable? = null

        private fun cancelCheck(context: Context) {
            earlyCheck?.let(main::removeCallbacks)
            earlyCheck = null
            val intent = Intent(context, BootReceiver::class.java).setAction(RETRY_BOOT)
            PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
                ?.let { context.getSystemService(AlarmManager::class.java).cancel(it) }
        }

        private fun scheduleCheck(context: Context, request: BootRequest) {
            if (request.event == Intent.ACTION_BOOT_COMPLETED) {
                // A cold-start process may disappear after onReceive. The system owns this retry.
                val intent = Intent(context, BootReceiver::class.java).setAction(RETRY_BOOT)
                    .putExtra(DEADLINE, request.deadline)
                val operation = PendingIntent.getBroadcast(context, 0, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val alarms = context.getSystemService(AlarmManager::class.java)
                val at = SystemClock.elapsedRealtime() + CHECK_INTERVAL_MS
                try {
                    if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                        alarms.setExact(AlarmManager.ELAPSED_REALTIME, at, operation)
                    } else alarms.set(AlarmManager.ELAPSED_REALTIME, at, operation)
                    return
                } catch (_: SecurityException) {
                    Log.w(TAG, "Boot alarm denied, using process-local retry")
                }
            }
            val app = context.applicationContext
            val pending = Runnable {
                earlyCheck = null
                BootReceiver().tryLaunch(app, request)
            }
            earlyCheck = pending
            main.postDelayed(pending, CHECK_INTERVAL_MS)
        }
    }
}

/** Suppress the same startup burst. A real suspend opens a new cycle even after a brief stop. */
internal class CamryWakeWindow {
    private var lastLaunch: Long? = null
    var suspended = false
        private set

    fun suspendVehicle() {
        suspended = true
        lastLaunch = null
    }

    fun resumeVehicle() { suspended = false }

    fun canLaunch(now: Long, wake: Boolean): Boolean {
        val last = lastLaunch ?: return !suspended
        return wake && (now < last || now - last >= DUPLICATE_WINDOW_MS)
    }

    fun launched(now: Long) { lastLaunch = now }

    private companion object {
        const val DUPLICATE_WINDOW_MS = 15_000L
    }
}
