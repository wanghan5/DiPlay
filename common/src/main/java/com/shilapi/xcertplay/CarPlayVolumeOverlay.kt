package com.shilapi.xcertplay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.media.CarPlayVolume

/**
 * The floating CarPlay volume bar: a draggable slider over the CarPlay picture, with the same
 * value as the Settings slider and the head-unit volume keys. It shows on a volume change and
 * hides itself again; it never dims or reconnects CarPlay.
 */
internal class CarPlayVolumeOverlay(
    context: Context,
    initialPalette: DiPlayPalette = DiPlayPalette.DARK,
) : LinearLayout(context) {
    private val label = TextView(context)
    private val value = TextView(context)
    private val slider: SeekBar
    private val hideTask = Runnable { hide() }
    private var tracking = false

    init {
        orientation = VERTICAL
        visibility = View.GONE
        isClickable = true
        setPadding(dp(16), dp(10), dp(16), dp(4))
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        label.apply {
            text = context.getString(R.string.settings_carplay_volume)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        value.apply {
            textSize = 15f
            gravity = Gravity.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        header.addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(value, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        slider = SeekBar(context).apply {
            max = CarPlayVolume.MAX
            splitTrack = false
            contentDescription = label.text
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    showValue(progress)
                    if (fromUser) CarPlayVolumeController.setLevel(context, progress)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    tracking = true
                    removeCallbacks(hideTask)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    tracking = false
                    scheduleHide()
                }
            })
        }
        addView(slider, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))
        applyPalette(initialPalette)
    }

    fun show(level: Int) {
        val clamped = CarPlayVolume.clamp(level)
        if (slider.progress != clamped) slider.progress = clamped
        showValue(clamped)
        visibility = View.VISIBLE
        if (!tracking) scheduleHide()
    }

    fun hide() {
        removeCallbacks(hideTask)
        tracking = false
        visibility = View.GONE
    }

    fun applyPalette(palette: DiPlayPalette) {
        background = GradientDrawable().apply {
            setColor(palette.overlayBackground)
            cornerRadius = dp(16).toFloat()
        }
        label.setTextColor(palette.overlayPrimaryText)
        value.setTextColor(palette.overlayAccent)
        slider.progressTintList = ColorStateList.valueOf(palette.overlayAccent)
        slider.thumbTintList = ColorStateList.valueOf(palette.overlayAccent)
        slider.progressBackgroundTintList = ColorStateList.valueOf(palette.overlayTrackOff)
    }

    private fun showValue(level: Int) {
        value.text = "$level%"
    }

    private fun scheduleHide() {
        removeCallbacks(hideTask)
        postDelayed(hideTask, HIDE_MILLIS)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        const val HIDE_MILLIS = 3_000L
    }
}
