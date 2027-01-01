package com.shilapi.xcertplay.vehicle.api

import java.io.Closeable

enum class MediaCommand { PLAY, PAUSE, NEXT, PREVIOUS }

data class VehicleMediaInput(val command: MediaCommand, val source: Source) {
    enum class Source(val id: String) {
        KEY_MANAGER("vehicle_key_manager"),
        ANDROID("camry_android"),
        COMPANION("vehicle_companion"),
    }
}

data class NowPlayingSnapshot(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMillis: Long = 0,
    val elapsedMillis: Long = 0,
    val playing: Boolean = false,
    val positionKnown: Boolean = false,
)

interface LocalPlaybackGuardClient : Closeable {
    /** True when the chosen guard is armed. Actual playback suppression requires device verification. */
    fun acquire(): Boolean
}

interface InstrumentMediaSink : Closeable {
    /** Accepted by the system interface, not proof of physical display. */
    fun publish(snapshot: NowPlayingSnapshot): Boolean
}
