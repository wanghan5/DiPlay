package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayIcon
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.location.AndroidCarPlayLocationProvider
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.media.MediaAudioBuffer
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.pioneer.PioneerWiredBackend
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.UsbDeviceId
import com.shilapi.xcertplay.transport.VehicleSpeedLocationProvider

/** Both the window and the service take the same connection settings at session creation. */
internal class ProjectionFactory(private val context: Context) {
    fun runtime(
        airPlayIdentity: AirPlayIdentity,
        wirelessEnabled: Boolean,
        mfiTarget: MfiTarget,
        locationReportingEnabled: Boolean,
        startupWiredBackend: PioneerWiredBackend.Mode? = null,
    ): CarPlayRuntimeConfig = with(context) {
        CarPlayRuntimeConfig(
            mfiTarget = mfiTarget,
            ch341Devices = if (mfiTarget == MfiTarget.USB_CH341) {
                listOf(UsbDeviceId(0x1a86, 0x5512))
            } else {
                emptyList()
            },
            // The CP latches its I2C address from the RST level at its own power-up, so the host must
            // not pulse RST before discovery. Driving D0 re-latches the part onto the alternate
            // address (0x10), where the accessory certificate is not readable. Leave RST at its
            // hardware pull (VCC -> 0x11) and let the scanner find the part with its certificate.
            // Set this back to 0 to restore the D0 pulse.
            ch341MfiResetGpio = null,
            linuxI2cPath = if (mfiTarget == MfiTarget.I2C) AirPlayPersistence.loadMfiI2cPath(this).trim() else null,
            remoteMfiServer = AirPlayPersistence.loadRemoteMfiServer(this).trim().takeIf { it.isNotEmpty() },
            remoteMfiToken = AirPlayPersistence.loadRemoteMfiToken(this).takeIf { it.isNotEmpty() },
            identification = Iap2IdentificationConfig(
                name = "DiPlay",
                modelIdentifier = model(),
                manufacturer = manufacturer(),
                serialNumber = "DIPLAY-" + DiPlayBootstrap.deviceId(airPlayIdentity).replace(":", ""),
                firmwareVersion = "0.1.0",
                hardwareVersion = "1.0",
                carPlayUsbInterfaceNumber = 3,
                locationInformationEnabled = locationReportingEnabled,
                vehicleStatusEnabled = com.shilapi.xcertplay.hud.BydOutputSettings.batteryToIphoneActive(this),
                chargingConnectors = com.shilapi.xcertplay.hud.BydOutputSettings.chargingConnectors(this),
                vehicleSpeedEnabled = locationReportingEnabled && if (com.shilapi.xcertplay.pioneer.CamryAdaptation.enabled(this)) {
                    AirPlayPersistence.loadPioneerVehicleSpeedEnabled(this) &&
                        com.shilapi.xcertplay.location.PioneerVehicleSpeedSource.supported()
                } else EcarxWheelSpeed.present() || com.shilapi.xcertplay.hud.BydOutputSettings.wheelSpeedToIphoneActive(this),
            ),
            label = "DiPlay",
            hostName = "diplay-" + DiPlayBootstrap.deviceId(airPlayIdentity).replace(":", "").lowercase(),
            hostMac = DiPlayBootstrap.deviceId(airPlayIdentity).split(":").map { it.toInt(16).toByte() }.toByteArray(),
            wirelessBluetoothDeviceAddress = DiPlayPreferences.phoneAddress(this),
            transport = if (wirelessEnabled) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED,
            optimizedLwipEnabled = com.shilapi.xcertplay.pioneer.PioneerWiredBackend.usesVehicleAdaptation(this) && (startupWiredBackend ?: com.shilapi.xcertplay.pioneer.PioneerWiredBackend.mode(this)) == com.shilapi.xcertplay.pioneer.PioneerWiredBackend.Mode.LWIP_OPTIMIZED,
            wiredBackend = startupWiredBackend,
            wirelessHotspotMode = AirPlayPersistence.loadWirelessHotspotMode(this),
            wifiP2pPreferredChannel = AirPlayPersistence.loadWifiP2pPreferredChannel(this),
            offerAllWirelessAddresses = AirPlayPersistence.loadWirelessOfferAllAddresses(this),
            manualHotspotSsid = AirPlayPersistence.loadManualHotspotSsid(this),
            manualHotspotPassphrase = AirPlayPersistence.loadManualHotspotPassphrase(this),
            manualHotspotBand = AirPlayPersistence.loadManualHotspotBand(this),
            manualHotspotChannel = AirPlayPersistence.loadManualHotspotChannel(this),
            manualHotspotSecurity = AirPlayPersistence.loadManualHotspotSecurity(this),
            manualHotspotInterface = AirPlayPersistence.loadManualHotspotInterface(this),
            existingWifiSsid = AirPlayPersistence.loadExistingWifiSsid(this),
            existingWifiPassphrase = AirPlayPersistence.loadExistingWifiPassphrase(this),
            existingWifiInterface = AirPlayPersistence.loadExistingWifiInterface(this).trim().takeIf { it.isNotEmpty() },
            waitForBootCompleted = wirelessEnabled && com.shilapi.xcertplay.pioneer.CamryAdaptation.enabled(this) &&
                AirPlayPersistence.loadWaitForBootCompleted(this),
            reconcileCamryBootHotspot = wirelessEnabled && BootReceiver.consumeBootHotspotCheck(),
            locationReportingEnabled = locationReportingEnabled,
            availableCurrentMilliAmps = AirPlayPersistence.loadUsbChargingCurrent(this).milliAmps,
        )
    }

    private fun manufacturer() = AirPlayPersistence.loadManufacturer(context).trim()
        .ifBlank { AirPlayPersistence.DEFAULT_MANUFACTURER }
    private fun model() = AirPlayPersistence.loadModel(context).trim()
        .ifBlank { AirPlayPersistence.DEFAULT_MODEL }

    data class Presentation(
        val main: AirPlayDisplayConfig,
        val cluster: AirPlayDisplayConfig?,
        val rightHandDrive: Boolean,
        val hevc: Boolean,
        val microphone: Boolean,
        val oemLabel: String,
    )

    fun airPlay(airPlayIdentity: AirPlayIdentity, presentation: Presentation, icon: AirPlayIcon): AirPlayConfig = with(context) {
        AirPlayConfig(
            deviceName = "DiPlay",
            deviceId = DiPlayBootstrap.deviceId(airPlayIdentity),
            btMac = DiPlayBluetooth.localAddress(this) ?: DiPlayBootstrap.deviceId(airPlayIdentity),
            sourceVersion = "950.7.1",
            main = presentation.main,
            cluster = presentation.cluster,
            rightHandDrive = presentation.rightHandDrive,
            hevc = presentation.hevc,
            microphone = presentation.microphone,
            microphoneOpus = com.shilapi.xcertplay.media.OpusEncoderSupport.isAvailable(),
            manufacturer = manufacturer(),
            model = model(),
            oemLabel = presentation.oemLabel,
            icons = listOf(icon),
            videoInCar = com.shilapi.xcertplay.hud.BydOutputSettings.videoWhileParkedActive(this),
            mainBufferedAudio = AirPlayPersistence.loadMainBufferedAudio(this),
            speechWithout8And16Khz = AirPlayPersistence.loadSpeechWithout8And16Khz(this),
            callAtCallRate = AirPlayPersistence.loadCallAtCallRate(this),
            declareAutomaticAppearance = AirPlayPersistence.loadDeclareAutomaticAppearance(this),
            disableAudioOutput = AirPlayPersistence.loadCarBluetoothAudio(this),
            mediaSeekKeys = AirPlayPersistence.loadWheelLongPressSeek(this),
            limitControlConnections = AirPlayPersistence.loadLimitControlConnections(this),
        )
    }

    fun location(config: CarPlayRuntimeConfig, log: (String) -> Unit): Iap2LocationProvider? = with(context) {
        when {
            !config.locationReportingEnabled -> null
            config.identification.vehicleSpeedEnabled && com.shilapi.xcertplay.pioneer.CamryAdaptation.enabled(this) ->
                VehicleSpeedLocationProvider(AndroidCarPlayLocationProvider(this),
                    com.shilapi.xcertplay.location.PioneerVehicleSpeedSource(log),
                    log = log)
            config.identification.vehicleSpeedEnabled &&
                !com.shilapi.xcertplay.hud.BydOutputSettings.wheelSpeedToIphoneActive(this) ->
                // ECARX: the head unit has no GPS of its own, so only the wheel speed goes to the iPhone.
                VehicleSpeedLocationProvider(
                    EcarxWheelSpeed.NoPosition,
                    EcarxWheelSpeed.attach(applicationContext),
                    log = log,
                )
            config.identification.vehicleSpeedEnabled -> VehicleSpeedLocationProvider(
                AndroidCarPlayLocationProvider(this),
                com.shilapi.xcertplay.hud.BydNavigationOutputs.wheelSpeed(applicationContext),
                log = log,
            )
            else -> AndroidCarPlayLocationProvider(this)
        }
    }

    data class Renderer(
        val videoWidth: Int,
        val videoHeight: Int,
        val hevcSoftwareDecoderEnabled: Boolean,
        val advancedAudioChannelMapping: Boolean,
        val navigationStreamType: Int,
        val wirelessEnabled: Boolean,
        val smoothVideo: Boolean,
        val fps: Int,
    )

    fun sink(
        renderer: Renderer,
        onAudioDiagnostic: (String) -> Unit,
        onScreenStreamActiveChanged: (Int, Boolean) -> Unit = { _, _ -> },
        onScreenFirstFrame: (Int, Any) -> Unit = { _, _ -> },
    ): AndroidMediaSink = with(context) {
        val (videoWidth, videoHeight, hevcSoftwareDecoderEnabled, advancedAudioChannelMapping,
            navigationStreamType, wirelessEnabled, smoothVideo, fps) = renderer
        AndroidMediaSink(
            surface = null,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            preferSoftwareHevcDecoder = hevcSoftwareDecoderEnabled,
            advancedAudioChannelMapping = advancedAudioChannelMapping,
            audioFocusEnabled = AirPlayPersistence.loadAudioFocusEnabled(this),
            audioFocusAutoYield = AirPlayPersistence.loadAudioFocusAutoYield(this),
            mediaChannel = AirPlayPersistence.loadMediaAudioChannel(this),
            navigationChannel = AirPlayPersistence.loadNavigationAudioChannel(this),
            navigationAttenuationDb = AirPlayPersistence.loadNavigationAudioAttenuationDb(this),
            callAttenuationDb = AirPlayPersistence.loadCallAudioAttenuationDb(this),
            carPlayVolumePercent = AirPlayPersistence.loadCarPlayVolumePercent(this),
            context = this,
            navigationStreamType = navigationStreamType,
            onScreenStreamActiveChanged = onScreenStreamActiveChanged,
            mediaBufferMillis = AirPlayPersistence.loadMediaBufferMillis(this, wireless = wirelessEnabled),
            callBufferMillis = MediaAudioBuffer.callMillis(wireless = wirelessEnabled),
            onAudioDiagnostic = onAudioDiagnostic,
            onMediaAudioChanged = CarPlayMediaKeys::onMediaAudioChanged,
            callEchoCancellation = AirPlayPersistence.loadCallEchoCancellation(this),
            callVoiceFilter = AirPlayPersistence.loadCallVoiceFilter(this),
            callSpeakerphone = { AirPlayPersistence.loadCallSpeakerphone(this) },
            callMediaOutput = { AirPlayPersistence.loadCallMediaOutput(this) },
            // Only a SurfaceView honours release timestamps; smooth video always selects one.
            videoPacingDelayMillis = if (smoothVideo) smoothVideoDelayMillis(fps) else 0,
            mainVideoFrameRate = fps,
            vendorLowLatencyDecoder = AirPlayPersistence.loadLowLatencyDecoder(this),
            mtkDecoderTuningEnabled = AirPlayPersistence.loadMtkDecoderTuning(this),
            navigationPromptAudioFocus = AirPlayPersistence.loadNavigationPromptAudioFocus(this),
            videoLifecycleGuardEnabled = AirPlayPersistence.loadVideoLifecycleGuard(this),
            // Hide the waiting page only for the current output version, checked again once queued on the UI thread.
            onScreenFirstFrame = onScreenFirstFrame,
        )
    }

}

internal object ProjectionIcon {
    fun load(context: Context, log: (String) -> Unit): AirPlayIcon = with(context) {
        val customBytes = try {
            AirPlayPersistence.loadCustomAirPlayIconFile(this)?.readBytes()
        } catch (_: Exception) {
            null
        }
        if (customBytes != null) {
            decodeAirPlayIcon(customBytes, log)?.let { return it }
            AirPlayPersistence.clearCustomAirPlayIcon(this)
        }
        decodeAirPlayIcon(defaultBytes(this), log)
            ?: throw IllegalStateException("Packaged AirPlay icon is invalid")
    }

    private fun decodeAirPlayIcon(encoded: ByteArray, log: (String) -> Unit): AirPlayIcon? {
        val (size, bytes) = AirPlayIconSizing.fit(encoded) ?: return null
        if (bytes !== encoded) log("CarPlay car-button icon resized bytes=${encoded.size}->${bytes.size} pixels=$size")
        return AirPlayIcon(size, size, bytes)
    }

    fun defaultBytes(context: Context): ByteArray =
        // Shown in CarPlay's app list as the "back to the car" button.
        context.resources.openRawResource(
            CarBrandBadge.fromKey(AirPlayPersistence.loadCarBrand(context)).iconRawRes,
        ).use { it.readBytes() }
}
