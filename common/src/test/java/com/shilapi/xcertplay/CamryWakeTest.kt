package com.shilapi.xcertplay

import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.pioneer.CamryAdaptation
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25])
class CamryWakeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val launches = mutableListOf<Intent>()
    private val receiver = BootReceiver()
    private val context = object : ContextWrapper(app) {
        override fun startActivity(intent: Intent) { launches.add(intent) }
    }
    private fun send(action: String) = receiver.onReceive(context, Intent(action))

    @Before fun setUp() {
        CarPlayBackgroundSession.clear()
        CamryAdaptation.save(app, CamryAdaptation.Mode.ON)
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        DiPlayPreferences.saveAutoConnect(app, false)
        send(BootReceiver.SUSPEND)
    }

    @After fun cleanUp() {
        CarPlayBackgroundSession.clear()
        send(BootReceiver.SUSPEND)
        CamryAdaptation.save(app, CamryAdaptation.Mode.AUTO)
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        DiPlayPreferences.saveAutoConnect(app, false)
    }

    @Test fun lockedBootDefersUntilUserStorageIsReadable() {
        val users = shadowOf(app.getSystemService(android.os.UserManager::class.java))
        users.setUserUnlocked(false)
        send(Intent.ACTION_LOCKED_BOOT_COMPLETED)
        assertTrue(launches.isEmpty())
        users.setUserUnlocked(true)
        send(Intent.ACTION_LOCKED_BOOT_COMPLETED)
        send(Intent.ACTION_BOOT_COMPLETED)
        assertEquals(1, launches.size)
    }

    @Test fun coldBootRetriesWithSystemAlarmAndSuspendCancelsIt() {
        DiPlayPreferences.saveAutoConnect(app, true)
        DiPlayPreferences.saveDefaultConnectionMode(app, DefaultConnectionMode.WIRELESS)
        org.robolectric.shadows.ShadowSystemProperties.override("init.svc.bootanim", "running")
        val alarms = shadowOf(app.getSystemService(android.app.AlarmManager::class.java))
        val before = alarms.scheduledAlarms.size
        send(Intent.ACTION_BOOT_COMPLETED)
        assertEquals(before + 1, alarms.scheduledAlarms.size)
        assertTrue(launches.isEmpty())
        send(BootReceiver.SUSPEND)
        assertEquals(before, alarms.scheduledAlarms.size)
    }

    @Test fun sameStartupIsCoalescedAndNextRealWakeIsNotLost() {
        send(Intent.ACTION_BOOT_COMPLETED)
        send(BootReceiver.QUICK_BOOT)
        send(BootReceiver.RESUME)
        val first = launches.single()
        assertTrue(DiPlayActivity.isLauncherIntent(first))
        assertTrue(BootReceiver.consumeLaunch(first))
        assertFalse(BootReceiver.consumeLaunch(first))
        send(BootReceiver.SUSPEND)
        send(BootReceiver.RESUME)
        assertEquals(2, launches.size)
        send(BootReceiver.SUSPEND)
        assertFalse(BootReceiver.consumeLaunch(launches.last()))
    }

    @Test fun disabledOrNonCamryOrActiveProjectionDoesNotLaunch() {
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        send(BootReceiver.QUICK_BOOT)
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        CamryAdaptation.save(app, CamryAdaptation.Mode.OFF)
        send(BootReceiver.RESUME)
        CamryAdaptation.save(app, CamryAdaptation.Mode.ON)
        val stop: ((() -> Unit) -> Unit) = { it() }
        ReflectionHelpers.setStaticField(CarPlayBackgroundSession::class.java, "stopAction", stop)
        send(BootReceiver.RESUME)
        assertTrue(launches.isEmpty())
    }

    @Test fun suspendCancelsWakeWhileBootAnimationIsStillRunning() {
        DiPlayPreferences.saveAutoConnect(app, true)
        DiPlayPreferences.saveDefaultConnectionMode(app, DefaultConnectionMode.WIRELESS)
        fun animation(state: String) =
            org.robolectric.shadows.ShadowSystemProperties.override("init.svc.bootanim", state)
        animation("running")
        send(BootReceiver.QUICK_BOOT)
        assertTrue(launches.isEmpty())
        send(BootReceiver.SUSPEND)
        animation("stopped")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertTrue(launches.isEmpty())
        send(BootReceiver.RESUME)
        assertEquals(1, launches.size)
    }

    @Test fun resumeReusesHomeAndChecksConnectionPreferenceAgain() {
        Disclaimer.accept(app)
        AirPlayPersistence.saveMfiTarget(app, MfiTarget.USB_CH341)
        DiPlayPreferences.saveDefaultConnectionMode(app, DefaultConnectionMode.USB)
        app.getSharedPreferences("diplay", 0).edit().putBoolean("notification_asked", true).commit()
        val home = Robolectric.buildActivity(DiPlayActivity::class.java).setup()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(home.get()).nextStartedActivity)
            DiPlayPreferences.saveAutoConnect(app, true)
            send(BootReceiver.RESUME)
            home.pause().newIntent(launches.single()).resume()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(CarPlayHostActivity::class.java.name,
                shadowOf(home.get()).nextStartedActivity?.component?.className)
        } finally {
            home.pause().stop().destroy()
        }
    }
}
