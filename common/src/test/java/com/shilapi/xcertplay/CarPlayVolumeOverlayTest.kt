package com.shilapi.xcertplay

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25, 28, 33], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayVolumeOverlayTest {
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

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    @Test fun theFloatingBarShowsAndItsSliderAppliesTheLevelImmediately() {
        val controller = mock(CarPlayController::class.java)
        `when`(controller.activeSessionIdentity()).thenReturn(Any())
        val sink = mock(AndroidMediaSink::class.java)
        CarPlayBackgroundSession.store(controller, sink, 800, 480, Any(),
            mock(CarPlaySessionDisplay::class.java)) { it() }
        val overlay = CarPlayVolumeOverlay(app)
        assertEquals(View.GONE, overlay.visibility)
        overlay.show(60)
        assertEquals(View.VISIBLE, overlay.visibility)
        val slider = views(overlay).filterIsInstance<SeekBar>().single()
        assertEquals(60, slider.progress)
        assertTrue(views(overlay).filterIsInstance<TextView>().any { it.text == "60%" })
        val listener = ReflectionHelpers.getField<SeekBar.OnSeekBarChangeListener>(
            slider, "mOnSeekBarChangeListener")
        listener.onProgressChanged(slider, 35, true)
        assertEquals(35, CarPlayVolumeController.current(app))
        verify(sink).setCarPlayVolumePercent(35)
        assertTrue(views(overlay).filterIsInstance<TextView>().any { it.text == "35%" })
        overlay.hide()
        assertEquals(View.GONE, overlay.visibility)
    }
}
