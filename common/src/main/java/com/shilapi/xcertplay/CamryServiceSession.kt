package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlaySafeArea
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.CarPlayMediaEngine
import com.shilapi.xcertplay.airplay.forTransport
import com.shilapi.xcertplay.connection.newConnectionAttempt
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayStatus

/** Owns a normal wireless controller until the projection window adopts it. Main thread only. */
internal class CamryServiceSession(
    private val app: Context,
    private val stopped: (CamryServiceSession) -> Unit,
) : AirPlaySessionListener {
    private val main = Handler(Looper.getMainLooper())
    private var controller: CarPlayController? = null
    private var sink: AndroidMediaSink? = null
    private var retiring = false
    private val timeout = Runnable {
        if (ownsSession() && !CarPlayBackgroundSession.active) finish("timeout")
    }

    fun start(launch: (CarPlayController) -> Unit) {
        check(!CarPlayBackgroundSession.hasProjection())
        val mfi = AirPlayPersistence.loadMfiTarget(app)
        val identity = AirPlayPersistence.loadIdentity(app)
        val factory = ProjectionFactory(app)
        val config = factory.runtime(identity, true, mfi, AirPlayPersistence.loadLocationReportingEnabled(app))
        val software = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && AirPlayPersistence.loadHevcSoftwareDecoderEnabled(app)
        val view = CamryStartupDisplay.read(app)
        val airPlay = factory.airPlay(identity, ProjectionFactory.Presentation(
            main = view.main, cluster = null, rightHandDrive = AirPlayPersistence.loadRightHandDrive(app),
            hevc = HevcSupport.usable(AirPlayPersistence.loadHevcEnabled(app), software, HevcSupport.decoders()),
            microphone = true, oemLabel = AirPlayPersistence.loadOemLabel(app),
        ), ProjectionIcon.load(app, ::log)).forTransport(wireless = true)
        val renderer = factory.sink(ProjectionFactory.Renderer(
            view.main.widthPixels, view.main.heightPixels, software,
            app.resources.getBoolean(R.bool.config_advanced_audio_channel_mapping) &&
                AirPlayPersistence.loadAdvancedAudioChannelMapping(app),
            AirPlayPersistence.loadNavigationStreamType(app), true, AirPlayPersistence.loadSmoothVideo(app), view.main.fps,
        ), ::log)
        sink = renderer
        val next = CarPlayController(
            context = app, config = config, airPlayConfig = airPlay, identity = identity,
            pairings = AirPlayPersistence.loadPairings(app) { id, key -> AirPlayPersistence.savePairing(app, id, key) },
            listener = this, media = CarPlayMediaEngine(renderer, microphoneEnabled = airPlay.microphone),
            reportStatus = ::status, connectionProgress = config.newConnectionAttempt(app, null),
            locationProvider = factory.location(config, ::log),
        )
        controller = next
        AirPlayPersistence.saveWirelessEnabled(app, true)
        CarPlayBackgroundSession.store(next, renderer, view.display.windowWidth, view.display.windowHeight,
            this, view.display) { done ->
            if (Looper.myLooper() == Looper.getMainLooper()) close(done) else main.post { close(done) }
        }
        CarPlayMediaKeys.attach(app, next, ::log)
        StartupDiagnosticSnapshot.background(app, "controller_start")
        main.postDelayed(timeout, START_TIMEOUT_MS)
        launch(next)
    }

    private fun ownsSession() = !retiring && CarPlayBackgroundSession.isOwner(this)
    private fun status(status: CarPlayStatus) {
        if (!ownsSession()) return
        StartupDiagnosticSnapshot.background(app, status.javaClass.simpleName)
        when (status) {
            is CarPlayStatus.HotspotReady -> CarPlayBackgroundSession.hotspotReady = status
            CarPlayStatus.StartingHotspot -> CarPlayBackgroundSession.hotspotReady = null
            is CarPlayStatus.Failed, CarPlayStatus.ControlEnded -> finish("connection_failed")
            else -> Unit
        }
    }

    override fun onSessionActive(session: AirPlaySession) {
        main.post {
            if (ownsSession() && controller?.activeSessionIdentity() === session) {
                CarPlayBackgroundSession.active = true
                CarPlayBackgroundSession.callPopupReady = true
                LastConnectionProblem.clear(app)
                releaseWindowWait()
                StartupDiagnosticSnapshot.background(app, "active")
            }
        }
    }

    override fun onSessionEnded(session: AirPlaySession) {
        main.post {
            if (ownsSession() && controller?.activeSessionIdentity() == null) finish("ended")
        }
    }

    fun releaseWindowWait() = main.removeCallbacks(timeout)

    fun finish(reason: String) {
        if (retiring) return
        StartupDiagnosticSnapshot.background(app, reason)
        if (ownsSession()) CarPlayBackgroundSession.stop()
        else close {}
    }

    private fun close(done: () -> Unit) {
        if (retiring) return
        retiring = true
        releaseWindowWait()
        val old = controller
        val renderer = sink
        CarPlayMediaKeys.detach(old)
        if (CarPlayBackgroundSession.isOwner(this)) CarPlayBackgroundSession.clear(old, expectedOwner = this)
        Thread({
            try {
                runCatching { old?.close() }
                runCatching { old?.awaitClosed(CLOSE_TIMEOUT_MS) }
                runCatching { renderer?.close() }
            } finally {
                main.post { stopped(this); done() }
            }
        }, "camry-session-close").start()
    }

    private companion object {
        const val START_TIMEOUT_MS = 120_000L
        const val CLOSE_TIMEOUT_MS = 4_000L
        fun log(message: String) {
            if (Log.isLoggable("DiPlay-Session", Log.DEBUG)) Log.d("DiPlay-Session", message)
        }
    }
}

/** No window exists yet. Prefer the last measured head-unit canvas over a guessed resolution. */
internal data class CamryStartupDisplay(val main: AirPlayDisplayConfig, val display: CarPlaySessionDisplay) {
    companion object {
        @Suppress("DEPRECATION")
        fun read(app: Context): CamryStartupDisplay {
            val screen = app.getSystemService(WindowManager::class.java).defaultDisplay
            val metrics = app.resources.displayMetrics
            val (savedWidth, savedHeight) = AirPlayPersistence.loadMaximumDetectedDisplay(app)
            val measured = savedWidth > 0 && savedHeight > 0 &&
                (savedWidth > savedHeight) == (metrics.widthPixels > metrics.heightPixels)
            val width = (if (measured) savedWidth else metrics.widthPixels) and -2
            val height = (if (measured) savedHeight else metrics.heightPixels) and -2
            val physical = AirPlayDisplaySettings.resolvePhysicalSizeMm(width, height, width, height,
                AirPlayPersistence.loadWidthPhysicalMm(app), AirPlayPersistence.loadPhysicalSizeBasis(app))
            val base = AirPlayDisplayConfig(widthPixels = width, heightPixels = height,
                widthPhysicalMm = physical.widthMm, heightPhysicalMm = physical.heightMm,
                fps = AirPlayPersistence.loadFps(app), primaryInputDevice = if (AndroidTvInputMode.shouldUseKnobAsPrimaryInput(app)) 3 else 1)
            val scaled = CarPlayDisplayScale.applyPercent(base, AirPlayPersistence.loadDisplayScalePercent(app))
            val w = scaled.widthPixels
            val h = scaled.heightPixels
            val areas = CarPlayViewAreas.build(w, h, listOf(CarPlayViewAreas.Screen(w, h, h > w)),
                CarPlayDock.load(app), { null }, h > w, SidePanelSettings.enabled(app), AirPlayPersistence.loadRightHandDrive(app))
            val masks = AirPlayPersistence.loadBlackCornerRadiusDp(app) == CarPlayBlackCornerOverlay.IPHONE_MASK
            val disableSafeArea = masks || AirPlayPersistence.loadMainDisplayDisableSafeArea(app)
            val main = scaled.copy(
                safeArea = if (disableSafeArea) null else AirPlaySafeArea.toInsets(
                    AirPlayPersistence.loadSafeAreaRect(app, width, height), width, height, w, h),
                safeAreaDrawOutside = !masks && AirPlayPersistence.loadSafeAreaDrawOutside(app),
                mainDisplayCornerMasks = if (disableSafeArea) true else null,
                mainDisplayDisableSafeArea = disableSafeArea, useIphoneCornerMask = masks,
                viewAreas = areas?.areas ?: scaled.viewAreas, initialViewArea = areas?.current ?: scaled.initialViewArea,
            )
            return CamryStartupDisplay(main, CarPlaySessionDisplay(w, h, screen.rotation,
                AirPlayPersistence.loadHideTopBar(app), AirPlayPersistence.loadHideBottomBar(app), width, height, areas))
        }
    }
}
