package com.shilapi.xcertplay

import android.content.Context
import android.os.Handler
import android.view.KeyEvent
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.ExecutorService

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayVolumeHostTest {
    private lateinit var host: CarPlayHostActivity
    private lateinit var controller: CarPlayController
    private lateinit var sink: AndroidMediaSink

    @Before fun setUp() {
        CarPlayBackgroundSession.clear()
        host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        host.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
        host.getSharedPreferences("pioneer-adapter", Context.MODE_PRIVATE).edit()
            .putString("camry_adaptation", "ON").commit()
        controller = mock(CarPlayController::class.java)
        `when`(controller.activeSessionIdentity()).thenReturn(Any())
        sink = mock(AndroidMediaSink::class.java)
        CarPlayBackgroundSession.store(controller, sink, 800, 480, host,
            mock(CarPlaySessionDisplay::class.java)) { it() }
    }

    @After fun tearDown() {
        for (name in listOf("teardownExecutor", "airPlayCommandExecutor")) {
            (host.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(host) as ExecutorService)
                .shutdownNow()
        }
        (host.javaClass.getDeclaredField("mainHandler").apply { isAccessible = true }.get(host) as Handler)
            .removeCallbacksAndMessages(null)
        CarPlayBackgroundSession.clear()
        host.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
        host.getSharedPreferences("pioneer-adapter", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun key(code: Int, action: Int, downTime: Long): KeyEvent =
        KeyEvent(downTime, downTime, action, code, 0, 0, 7, 0)

    @Test fun volumeKeysOnTheCarPlayScreenAdjustTheMasterGainAndAreConsumed() {
        assertTrue(host.dispatchKeyEvent(key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 10)))
        verify(sink).setCarPlayVolumePercent(95)
        assertTrue(host.dispatchKeyEvent(key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, 10)))
        assertEquals(95, CarPlayVolumeController.current(host))
    }

    @Test fun volumeKeysStayWithTheHeadUnitWithoutAnActiveCarPlaySession() {
        `when`(controller.activeSessionIdentity()).thenReturn(null)
        assertFalse(host.dispatchKeyEvent(key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 11)))
        assertFalse(host.dispatchKeyEvent(key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, 11)))
        verify(sink, never()).setCarPlayVolumePercent(anyInt())
        assertEquals(100, CarPlayVolumeController.current(host))
    }
}
