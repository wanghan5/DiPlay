package com.shilapi.xcertplay.media

import android.media.AudioAttributes
import android.util.Log
import com.shilapi.xcertplay.vehicle.runtime.VehicleAudioRouting

/** A ROM can reject a legacy stream by throwing or returning an uninitialized track. */
internal object LegacyAudioFallback {
    fun <T> build(
        createLegacy: () -> T,
        isInitialized: (T) -> Boolean,
        release: (T) -> Unit,
        createFallback: () -> T,
    ): T {
        val candidate = try { createLegacy() } catch (_: Exception) { null }
        if (candidate != null) {
            if (isInitialized(candidate)) return candidate
            release(candidate)
        }
        return createFallback()
    }

    /**
     * Keep vehicle stream IDs in the configured attributes on API 23–28, where AudioTrack cannot
     * report them back. The active adapter admits only the extensions understood by its firmware.
     * A rejected ID still falls back to ordinary Android usage routing.
     */
    fun attributes(streamType: Int): AudioAttributes? {
        if (!VehicleAudioRouting.selected.acceptsLegacyStream(streamType)) return null
        return try {
            AudioAttributes.Builder().setLegacyStreamType(streamType).build()
        } catch (error: Exception) {
            Log.w(TAG, "legacy audio stream $streamType rejected; keeping usage routing", error)
            null
        }
    }

    private const val TAG = "xcertplay-usb"
}
