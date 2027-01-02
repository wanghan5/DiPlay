package com.shilapi.xcertplay.vehicle

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import com.shilapi.xcertplay.WheelZoomSettings
import com.shilapi.xcertplay.WheelKeyLog
import com.shilapi.xcertplay.inCall
import com.shilapi.xcertplay.pioneer.CamryAdaptation
import com.shilapi.xcertplay.pioneer.PioneerDebugRuntime
import com.shilapi.xcertplay.pioneer.PioneerWheelInput
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.vehicle.api.MediaCommand
import com.shilapi.xcertplay.vehicle.api.NowPlayingSnapshot
import com.shilapi.xcertplay.vehicle.runtime.VehicleMediaRuntime

/** The application's only vehicle-extension assembly point. */
internal object DiPlayVehicleIntegration {
    /** One owner for both protection and source recovery; replacement retires both together. */
    private class Binding(
        val controller: CarPlayController,
        val runtime: VehicleMediaRuntime?,
        val voiceKey: CamryVoiceKey,
        val trackKeys: CamryTrackKeys,
        val wheelControls: CamryWheelControlKeys,
        val keyEnabled: (Int) -> Boolean,
        val wheel: PioneerWheelInput?,
        private val recovery: com.shilapi.xcertplay.PioneerMediaSourceRecovery?,
    ) : java.io.Closeable {
        override fun close() {
            controller.vehicleSessionListener = null
            wheel?.close()
            runtime?.close()
            recovery?.close()
        }
    }
    @Volatile private var binding: Binding? = null
    fun trackKey(event: KeyEvent, index: Int): Boolean {
        val current = binding ?: return false
        if (!current.keyEnabled(event.keyCode)) return false
        val wheel = current.wheel ?: return false
        return current.trackKeys.onKey(event, index, directReady = wheel.ready)
    }

    fun voiceKey(event: KeyEvent, assigned: Boolean): Boolean? {
        val current = binding ?: return null
        if (!current.keyEnabled(event.keyCode)) return false
        return current.voiceKey.onAndroid(event, assigned)
    }

    @Synchronized
    fun attach(context: Context, next: CarPlayController) {
        if (binding?.controller === next) return
        binding?.close()
        binding = null
        val recovery = com.shilapi.xcertplay.PioneerMediaSourceRecovery.create(context, next)
        val app = context.applicationContext
        fun hasPhoneAudio() = com.shilapi.xcertplay.CarPlayBackgroundSession.snapshot()
            ?.takeIf { it.controller === next }?.sink?.hasTelephonyAudio() == true
        val voiceKey = CamryVoiceKey(
            session = next::activeSessionIdentity,
            enabled = {
                CamryAdaptation.enabled() && WheelZoomSettings.siriKey(app) &&
                    WheelZoomSettings.siriLongPressOnly(app) && !WheelZoomSettings.siriDoublePress(app)
            },
            calling = { inCall(app) || hasPhoneAudio() },
            request = next::requestSiri,
            report = { WheelKeyLog.note(it); Log.i("DiPlay-Vehicle", it) },
        )
        val extension = try {
            VehicleMediaRuntime.create(app,
                onFactoryPause = { owner, at -> recovery?.factoryPlayerPaused(owner, at) },
                sendCommand = { input ->
                    val command = input.command
                    if (command == MediaCommand.PLAY && hasPhoneAudio() && com.shilapi.xcertplay.pioneer.PioneerAudioExperiments.current().blockCompanionPlay) {
                        PioneerDebugRuntime.log(app,
                            "Audio playback: companion PLAY ignored during telephony")
                        true
                    } else next.sendMediaButton(when (command) {
                        MediaCommand.PLAY -> CarPlayMediaButton.PLAY
                        MediaCommand.PAUSE -> CarPlayMediaButton.PAUSE
                        MediaCommand.NEXT -> CarPlayMediaButton.NEXT
                        MediaCommand.PREVIOUS -> CarPlayMediaButton.PREVIOUS
                    }, input.source.id)
            }, report = { message ->
                Log.e("DiPlay-Vehicle", message)
                PioneerDebugRuntime.log(app, message)
            })
        } catch (error: Throwable) {
            recovery?.close()
            throw error
        }
        val trackKeys = CamryTrackKeys(
            session = next::activeSessionIdentity,
            calling = { inCall(app) || hasPhoneAudio() },
            send = { command -> next.sendWheelButton(command.index, command.source.id, command.session) },
        )
        val wheelControls = CamryWheelControlKeys(
            session = next::activeSessionIdentity,
            sendMedia = { index, owner ->
                next.sendWheelButton(index, com.shilapi.xcertplay.vehicle.api.VehicleMediaInput.Source.KEY_MANAGER.id, owner)
            },
            answerCall = { next.answerCall() },
            endCall = { next.endCall() },
        )
        val keyEnabled: (Int) -> Boolean = { code ->
            !CamryAdaptation.enabled() || com.shilapi.xcertplay.pioneer.PioneerSteeringWheelSettings.enabled(app, code)
        }
        val wheel = if (CamryAdaptation.enabled()) PioneerWheelInput(
            onKey = { input ->
                next.activeSessionIdentity() === input.session && when (input.button) {
                    PioneerWheelInput.Button.VOICE -> voiceKey.onDirect(input.event, input.registration)
                    PioneerWheelInput.Button.NEXT ->
                        trackKeys.onKey(input.event, CarPlayMediaButton.NEXT, input.registration)
                    PioneerWheelInput.Button.PREVIOUS ->
                        trackKeys.onKey(input.event, CarPlayMediaButton.PREVIOUS, input.registration)
                    PioneerWheelInput.Button.PLAY_PAUSE ->
                        wheelControls.onPlayPause(input.event, input.registration)
                    PioneerWheelInput.Button.PHONE ->
                        wheelControls.onPhone(input.event, input.registration)
                }
            },
            report = { message -> Log.i("DiPlay-Vehicle", message) },
            keyEnabled = keyEnabled,
        ) else null
        binding = Binding(next, extension, voiceKey, trackKeys, wheelControls, keyEnabled, wheel, recovery)
        if (extension != null || wheel != null) {
            next.vehicleSessionListener = { token, active ->
                wheel?.sessionChanged(token, active)
                extension?.sessionChanged(token, active)
                if (active) extension?.nowPlaying(snapshot(next.nowPlayingSnapshot()))
            }
        }
        next.activeSessionIdentity()?.let { next.vehicleSessionListener?.invoke(it, true) }
    }

    @Synchronized
    fun detach(expected: CarPlayController) {
        val current = binding?.takeIf { it.controller === expected } ?: return
        binding = null
        current.close()
    }

    @Synchronized
    fun nowPlaying(expected: CarPlayController, update: CarPlayNowPlaying) {
        binding?.takeIf { it.controller === expected }?.runtime?.nowPlaying(snapshot(update))
    }

    private fun snapshot(update: CarPlayNowPlaying) = NowPlayingSnapshot(
        title = update.title.orEmpty(), artist = update.artist.orEmpty(), album = update.album.orEmpty(),
        durationMillis = update.durationMillis?.coerceAtLeast(0) ?: 0,
        elapsedMillis = update.elapsedMillis?.coerceAtLeast(0) ?: 0, playing = update.playing,
        positionKnown = update.elapsedMillis != null,
    )
}
