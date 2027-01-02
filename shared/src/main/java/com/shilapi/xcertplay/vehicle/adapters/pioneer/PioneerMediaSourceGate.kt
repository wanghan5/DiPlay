package com.shilapi.xcertplay.vehicle.adapters.pioneer

/** Serialize source changes with mic acquisition: selecting 300 can restore the assistant's mic. */
internal object PioneerMediaSourceGate {
    internal enum class SourceOperation { MEDIA, CALL, MIC }
    private val lock = Any()
    fun <T> withSelectedSource(
        controller: Any,
        report: (String) -> Unit,
        beforeSelection: (() -> Unit)? = null,
        operation: SourceOperation = SourceOperation.MIC,
        action: () -> T,
    ): T = synchronized(lock) {
        beforeSelection?.invoke()
        val settings = com.shilapi.xcertplay.pioneer.PioneerAudioExperiments.current()
        val type = controller.javaClass
        fun source() = type.getMethod("getCurSource", Int::class.javaPrimitiveType).invoke(controller, 1) as Int
        if (operation != SourceOperation.MEDIA && settings.callSourcePolicy == "PRESERVE_CURRENT") {
            return@synchronized action()
        }
        val current = source()
        runCatching {
            report("Audio: Pioneer source check current=$current requiresMedia=${current != 300} operation=$operation")
        }
        // FRONT media (401) needs the media source 300 to be audible. Calls and microphones
        // keep other selected sources, but must leave the head unit's system phone source 302
        // or the car takes a CarPlay call over its own Bluetooth phone audio.
        if (operation != SourceOperation.MEDIA &&
            settings.callSourcePolicy == "PRESERVE_CURRENT_EXCEPT_PHONE" && current != 302
        ) {
            runCatching { report("Audio: preserving Pioneer source=$current during microphone/focus operation") }
            return@synchronized action()
        }
        val preservePhone = operation != SourceOperation.MEDIA && current == 302 &&
            settings.callSourcePolicy == "PRESERVE_PHONE"
        if (preservePhone) runCatching { report("Audio: preserving Pioneer phone source=302 during microphone/focus operation") }
        if (current != 300 && !preservePhone) {
            val result = type.getMethod("change2Source", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(controller, 1, 300)
            runCatching { report("Audio: Pioneer media source previous=$current requested=300 result=$result") }
            // CEAM source callbacks reset RecordToken asynchronously. Finish this transition
            // before asking for the microphone, matching the measured recording-test gate.
            Thread.sleep(settings.sourceDelayMs.toLong())
            val actual = source()
            runCatching { report("Audio: Pioneer source verified previous=$current requested=300 actual=$actual elapsedMs=${android.os.SystemClock.elapsedRealtime()}") }
            check(actual == 300) { "Pioneer media source transition did not complete" }
        }
        action()
    }
}
