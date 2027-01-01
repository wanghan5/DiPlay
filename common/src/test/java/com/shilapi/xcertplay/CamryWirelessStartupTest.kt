package com.shilapi.xcertplay

import android.Manifest
import android.content.ComponentName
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25])
class CamryWirelessStartupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val services = mutableListOf<Intent>()
    private val events = mutableListOf<String>()
    private val blocked = object : ContextWrapper(app) {
        override fun startService(service: Intent): ComponentName? {
            services.add(service)
            events.add("service")
            return service.component
        }
        override fun startActivity(intent: Intent) {
            events.add("activity")
            throw SecurityException("background window denied")
        }
    }
    private val boot = CamryWirelessStartup.Trigger.BOOT
    private val phone = CamryWirelessStartup.Trigger.PHONE
    private fun send(event: String) = BootReceiver().onReceive(blocked, Intent(event))

    @Before fun prepare() {
        CarPlayBackgroundSession.clear()
        CamryAdaptation.save(app, CamryAdaptation.Mode.ON)
        Disclaimer.accept(app)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        DiPlayPreferences.saveAutoConnect(app, true)
        DiPlayPreferences.saveDefaultConnectionMode(app, DefaultConnectionMode.WIRELESS)
        DiPlayPreferences.savePhone(app, "02:10:20:30:40:50", "Phone")
        send(BootReceiver.SUSPEND)
    }

    @After fun cleanup() {
        CamryWirelessStartup.cancel("test")
        CarPlayBackgroundSession.clear()
        CamryAdaptation.save(app, CamryAdaptation.Mode.AUTO)
    }

    @Test fun deniedWindowStillRequestsOneIndependentService() {
        send(BootReceiver.RESUME)
        send(BootReceiver.QUICK_BOOT)
        assertEquals("service", events.first())
        assertTrue("activity" in events)
        assertEquals(DiPlaySessionService::class.java.name, services.single().component?.className)
        assertEquals(CamryWirelessStartup.ACTION, services.single().action)
        assertTrue(StartupDiagnosticSnapshot.report(app).contains("requested_BOOT"))
    }

    @Test fun phoneAndBootHaveSeparateConsentAndCannotBypassInteraction() {
        assertTrue(CamryWirelessStartup.eligible(app, boot))
        assertFalse(CamryWirelessStartup.eligible(app, phone))
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        DiPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        assertFalse(CamryWirelessStartup.eligible(app, boot))
        assertTrue(CamryWirelessStartup.eligible(app, phone))
        DiPlayPreferences.saveAskWhichIphone(app, true)
        assertFalse(CamryWirelessStartup.eligible(app, phone))
        DiPlayPreferences.saveAskWhichIphone(app, false)
        AirPlayPersistence.saveMfiTarget(app, MfiTarget.USB_CH341)
        assertFalse(CamryWirelessStartup.eligible(app, phone))
        AirPlayPersistence.saveMfiTarget(app, MfiTarget.LOCAL)
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertFalse(CamryWirelessStartup.eligible(app, phone))
    }

    @Test fun suspendAndPreferenceChangesInvalidatePendingStart() {
        val service = Robolectric.buildService(DiPlaySessionService::class.java).create()
        try {
            send(BootReceiver.RESUME)
            service.get().onStartCommand(services.single(), 0, 1)
            send(BootReceiver.SUSPEND)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            assertFalse(CarPlayBackgroundSession.hasSession())
            send(BootReceiver.RESUME)
            service.get().onStartCommand(services.last(), 0, 2)
            DiPlayPreferences.saveAutoConnect(app, false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            assertFalse(CarPlayBackgroundSession.hasSession())
            assertFalse(StartupDiagnosticSnapshot.report(app).contains("failed_"))
        } finally { service.destroy() }
    }

    @Test fun windowlessControllerCanBeAdoptedWithoutStartingAnotherConnection() {
        // Build the real sink and controller, stopping at the boundary to the physical accessory.
        AirPlayPersistence.saveMfiTarget(app, MfiTarget.I2C)
        AirPlayPersistence.saveMfiI2cPath(app, "/dev/i2c-1")
        val service = Robolectric.buildService(DiPlaySessionService::class.java).create()
        send(BootReceiver.RESUME)
        var starts = 0
        CamryWirelessStartup.begin(service.get(), services.single(), 1) { starts++ }
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofSeconds(2))
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (starts == 0 && System.nanoTime() < deadline) {
            looper.idle()
            Thread.sleep(10)
        }
        val owner = requireNotNull(CarPlayBackgroundSession.snapshot())
        assertFalse(owner.controller.isWiredTransport)
        assertFalse(CarPlayBackgroundSession.hasHost())
        assertFalse(CamryWirelessStartup.eligible(app, boot))
        val window = Robolectric.buildActivity(CarPlayHostActivity::class.java).create()
        try {
            assertEquals(1, starts)
            assertTrue(CarPlayBackgroundSession.isOwner(window.get()))
            assertSame(owner.controller, CarPlayBackgroundSession.snapshot()?.controller)
            assertSame(owner.sink, CarPlayBackgroundSession.snapshot()?.sink)
            assertTrue(StartupDiagnosticSnapshot.report(app).contains("adopted"))
            send(BootReceiver.SUSPEND)
            assertSame(owner.controller, CarPlayBackgroundSession.snapshot()?.controller)
        } finally {
            var stopped = false
            CarPlayBackgroundSession.stop { stopped = true }
            val until = System.nanoTime() + Duration.ofSeconds(8).toNanos()
            while (!stopped && System.nanoTime() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("previous controller did not finish teardown", stopped)
            window.destroy()
            service.destroy()
        }
    }
}
