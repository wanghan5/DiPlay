package com.shilapi.xcertplay

import android.content.Context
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
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25, 28, 33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayVolumeControllerTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("pioneer-adapter", Context.MODE_PRIVATE).edit()
            .putString("camry_adaptation", "ON").commit()
        CarPlayBackgroundSession.clear()
    }

    @After fun tearDown() {
        CarPlayBackgroundSession.clear()
        app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("pioneer-adapter", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun storeSession(active: Any? = Any()): AndroidMediaSink {
        val controller = mock(CarPlayController::class.java)
        `when`(controller.activeSessionIdentity()).thenReturn(active)
        val sink = mock(AndroidMediaSink::class.java)
        CarPlayBackgroundSession.store(controller, sink, 800, 480, Any(),
            mock(CarPlaySessionDisplay::class.java)) { it() }
        return sink
    }

    private fun key(code: Int, action: Int, repeat: Int = 0, downTime: Long = 100L): KeyEvent =
        KeyEvent(downTime, downTime, action, code, repeat, 0, 7, 0)

    private fun press(code: Int, downTime: Long): Boolean =
        CarPlayVolumeController.handleKey(app, key(code, KeyEvent.ACTION_DOWN, downTime = downTime)) &&
            CarPlayVolumeController.handleKey(app, key(code, KeyEvent.ACTION_UP, downTime = downTime))

    @Test fun theDefaultLevelIsUnityAndPersistenceRoundTripsAndClamps() {
        assertEquals(100, CarPlayVolumeController.current(app))
        AirPlayPersistence.saveCarPlayVolumePercent(app, 42)
        assertEquals(42, CarPlayVolumeController.current(app))
        AirPlayPersistence.saveCarPlayVolumePercent(app, 150)
        assertEquals(100, CarPlayVolumeController.current(app))
        AirPlayPersistence.saveCarPlayVolumePercent(app, -10)
        assertEquals(0, CarPlayVolumeController.current(app))
    }

    @Test fun theSliderValueIsSavedClampedAndAppliedToTheRunningSink() {
        val sink = storeSession()
        assertEquals(40, CarPlayVolumeController.setLevel(app, 40))
        verify(sink).setCarPlayVolumePercent(40)
        assertEquals(40, CarPlayVolumeController.current(app))
        assertEquals(100, CarPlayVolumeController.setLevel(app, 140))
        assertEquals(100, CarPlayVolumeController.current(app))
        verify(sink).setCarPlayVolumePercent(100)
    }

    @Test fun listenersSeeEveryLevelChange() {
        val seen = mutableListOf<Int>()
        val listener: (Int) -> Unit = { seen += it }
        CarPlayVolumeController.addListener(listener)
        try {
            CarPlayVolumeController.setLevel(app, 65)
            CarPlayVolumeController.setLevel(app, 65)
            CarPlayVolumeController.setLevel(app, 130)
        } finally {
            CarPlayVolumeController.removeListener(listener)
        }
        assertEquals(listOf(65, 65, 100), seen)
    }

    @Test fun volumeKeysAdjustTheCarPlayGainAndRepeatsStepItAgain() {
        val sink = storeSession()
        assertTrue(press(KeyEvent.KEYCODE_VOLUME_DOWN, 1))
        assertEquals(95, CarPlayVolumeController.current(app))
        verify(sink).setCarPlayVolumePercent(95)
        assertTrue(press(KeyEvent.KEYCODE_VOLUME_UP, 2))
        assertEquals(100, CarPlayVolumeController.current(app))
        val down = key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, downTime = 3)
        assertTrue(CarPlayVolumeController.handleKey(app, down))
        assertTrue(CarPlayVolumeController.handleKey(app,
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, repeat = 1, downTime = 3)))
        assertTrue(CarPlayVolumeController.handleKey(app, key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, downTime = 3)))
        assertEquals(90, CarPlayVolumeController.current(app))
    }

    @Test fun theKeysStayWithTheCarOutsideAnActiveCarPlayAudioSession() {
        storeSession(active = null)
        assertFalse(press(KeyEvent.KEYCODE_VOLUME_DOWN, 1))
        assertEquals(100, CarPlayVolumeController.current(app))
        CarPlayBackgroundSession.clear()
        assertFalse(press(KeyEvent.KEYCODE_VOLUME_DOWN, 2))
        assertEquals(100, CarPlayVolumeController.current(app))
    }

    @Test fun carBluetoothAudioAndOtherHeadUnitsKeepTheirOwnVolumeKeys() {
        storeSession()
        AirPlayPersistence.saveCarBluetoothAudio(app, true)
        assertFalse(press(KeyEvent.KEYCODE_VOLUME_DOWN, 1))
        assertEquals(100, CarPlayVolumeController.current(app))
        AirPlayPersistence.saveCarBluetoothAudio(app, false)
        app.getSharedPreferences("pioneer-adapter", Context.MODE_PRIVATE).edit()
            .putString("camry_adaptation", "OFF").commit()
        assertFalse(press(KeyEvent.KEYCODE_VOLUME_DOWN, 2))
        assertEquals(100, CarPlayVolumeController.current(app))
    }

    @Test fun aMidPressRepeatIsNeverCapturedAndAOwnedPressStaysPaired() {
        storeSession()
        assertFalse(CarPlayVolumeController.handleKey(app,
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, repeat = 1, downTime = 1)))
        assertFalse(CarPlayVolumeController.handleKey(app,
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, downTime = 1)))
        assertEquals(100, CarPlayVolumeController.current(app))
        assertTrue(CarPlayVolumeController.handleKey(app,
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, downTime = 2)))
        assertEquals(95, CarPlayVolumeController.current(app))
        CarPlayBackgroundSession.clear()
        assertTrue(CarPlayVolumeController.handleKey(app,
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, repeat = 1, downTime = 2)))
        assertTrue(CarPlayVolumeController.handleKey(app,
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_UP, downTime = 2)))
        assertEquals(95, CarPlayVolumeController.current(app))
        assertFalse(CarPlayVolumeController.handleKey(app,
            key(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, downTime = 3)))
    }

    @Test fun muteTogglesAndTheMuteKeyRestoresTheLastLevel() {
        storeSession()
        CarPlayVolumeController.setLevel(app, 40)
        assertTrue(press(KeyEvent.KEYCODE_VOLUME_MUTE, 1))
        assertEquals(0, CarPlayVolumeController.current(app))
        assertTrue(press(KeyEvent.KEYCODE_VOLUME_MUTE, 2))
        assertEquals(40, CarPlayVolumeController.current(app))
        assertTrue(press(KeyEvent.KEYCODE_VOLUME_UP, 3))
        assertEquals(45, CarPlayVolumeController.current(app))
    }
}
