package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.AudioStreamId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25, 28, 33], manifest = Config.NONE)
class CarPlayVolumeTest {
    private fun renderer(sink: AndroidMediaSink, audioType: String): Any {
        val create = AndroidMediaSink::class.java.getDeclaredMethod("audioRenderer",
            AudioStreamId::class.java, AudioFormat::class.java).apply { isAccessible = true }
        return create.invoke(sink, AudioStreamId(96, audioType),
            AudioFormat(AudioCodecKind.LPCM, 48_000, 1, 96, audioType))
    }

    private fun Any.attenuate(pcm: ByteArray) {
        javaClass.getDeclaredMethod("attenuateCarPlayVolume", ByteArray::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(this, pcm, 0, pcm.size)
    }

    private fun Any.mapTo(channel: AudioChannel) =
        javaClass.getDeclaredField("mappedChannel").apply { isAccessible = true }.set(this, channel)

    private fun pcm16(vararg samples: Int): ByteArray = ByteArray(samples.size * 2).also {
        samples.forEachIndexed { i, s -> it[i * 2] = s.toByte(); it[i * 2 + 1] = (s shr 8).toByte() }
    }

    @Test fun levelsClampAndScaleAsLinearAmplitude() {
        assertEquals(0, CarPlayVolume.clamp(-1))
        assertEquals(100, CarPlayVolume.clamp(101))
        assertEquals(0f, CarPlayVolume.linear(0), 0.0001f)
        assertEquals(0.5f, CarPlayVolume.linear(50), 0.0001f)
        assertEquals(1f, CarPlayVolume.linear(100), 0.0001f)
        assertEquals(1f, CarPlayVolume.linear(150), 0.0001f)
        val pcm = pcm16(10000, -10000)
        CarPlayVolume.scalePcm16(pcm, 0, pcm.size, 50)
        assertArrayEquals(pcm16(5000, -5000), pcm)
        val muted = pcm16(10000, -10000)
        CarPlayVolume.scalePcm16(muted, 0, muted.size, 0)
        assertArrayEquals(ByteArray(4), muted)
        val untouched = pcm16(32767, -32768, 1234)
        CarPlayVolume.scalePcm16(untouched, 0, untouched.size, 100)
        assertArrayEquals(pcm16(32767, -32768, 1234), untouched)
        // Only the given range, never half a sample, never the trailing odd byte.
        val part = pcm16(20000, 20000, 20000) + byteArrayOf(0x7f)
        CarPlayVolume.scalePcm16(part, 2, 3, 25)
        assertArrayEquals(pcm16(20000, 5000, 20000) + byteArrayOf(0x7f), part)
    }

    @Test fun theMasterLevelAppliesToEveryCarPlayAudioTypeAndOutput() {
        val sink = AndroidMediaSink(carPlayVolumePercent = 50)
        try {
            for (audioType in listOf("media", "telephony", "navigation", "alert", "speechrecognition", "default")) {
                val renderer = renderer(sink, audioType)
                for (channel in AudioChannel.entries) {
                    renderer.mapTo(channel)
                    val pcm = pcm16(10000, -10000, 0)
                    renderer.attenuate(pcm)
                    assertArrayEquals("$audioType on $channel", pcm16(5000, -5000, 0), pcm)
                }
            }
        } finally {
            sink.close()
        }
    }

    @Test fun defaultLevelLeavesEveryStreamExactlyAsBefore() {
        val sink = AndroidMediaSink()
        try {
            for (audioType in listOf("media", "telephony", "navigation", "alert", "default")) {
                val renderer = renderer(sink, audioType)
                val pcm = pcm16(32767, -32768, 1234)
                renderer.attenuate(pcm)
                assertArrayEquals(audioType, pcm16(32767, -32768, 1234), pcm)
            }
        } finally {
            sink.close()
        }
    }

    @Test fun changesReachAlreadyPlayingAndFutureRenderers() {
        val sink = AndroidMediaSink()
        try {
            val first = renderer(sink, "media")
            sink.setCarPlayVolumePercent(40)
            val playing = pcm16(10000)
            first.attenuate(playing)
            assertArrayEquals(pcm16(4000), playing)
            val future = renderer(sink, "navigation")
            val later = pcm16(10000)
            future.attenuate(later)
            assertArrayEquals(pcm16(4000), later)
            sink.setCarPlayVolumePercent(100)
            val restored = pcm16(10000)
            first.attenuate(restored)
            assertArrayEquals(pcm16(10000), restored)
        } finally {
            sink.close()
        }
    }

    @Test fun masterLevelComposesWithTheExistingChannelLevels() {
        val sink = AndroidMediaSink(
            carPlayVolumePercent = 50,
            navigationAttenuationDb = -20,
            callAttenuationDb = -20,
        )
        try {
            val navigation = renderer(sink, "navigation")
            navigation.mapTo(AudioChannel.NAVIGATION)
            val guidance = pcm16(10000)
            navigation.javaClass.getDeclaredMethod("attenuateNavigation", ByteArray::class.java,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(navigation, guidance, 0, guidance.size)
            navigation.attenuate(guidance)
            assertArrayEquals(pcm16(500), guidance)
            val call = renderer(sink, "telephony")
            val voice = pcm16(10000)
            call.javaClass.getDeclaredMethod("attenuateCall", ByteArray::class.java,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(call, voice, 0, voice.size)
            call.attenuate(voice)
            assertArrayEquals(pcm16(500), voice)
        } finally {
            sink.close()
        }
    }

    @Test fun theMasterLevelNeverBoostsAndClampsAtBothEnds() {
        val sink = AndroidMediaSink()
        try {
            val renderer = renderer(sink, "media")
            sink.setCarPlayVolumePercent(150)
            val loud = pcm16(10000)
            renderer.attenuate(loud)
            assertArrayEquals(pcm16(10000), loud)
            sink.setCarPlayVolumePercent(-20)
            val floor = pcm16(10000, -10000)
            renderer.attenuate(floor)
            assertArrayEquals(pcm16(0, 0), floor)
        } finally {
            sink.close()
        }
    }

    @Test fun eachLevelIsReportedOnceWhenItReachesTheStream() {
        val reports = mutableListOf<String>()
        val sink = AndroidMediaSink(onAudioDiagnostic = reports::add)
        try {
            val renderer = renderer(sink, "media")
            val flush = renderer.javaClass.getDeclaredMethod("applyCarPlayVolume")
                .apply { isAccessible = true }
            repeat(5) { flush.invoke(renderer) }
            assertTrue(reports.none { it.contains("CarPlay volume") })
            sink.setCarPlayVolumePercent(50)
            repeat(20) { flush.invoke(renderer) }
            assertEquals(1, reports.count { it == "Audio: CarPlay volume=50% applied=true" })
            sink.setCarPlayVolumePercent(100)
            repeat(20) { flush.invoke(renderer) }
            assertEquals(1, reports.count { it == "Audio: CarPlay volume=100% applied=true" })
        } finally {
            sink.close()
        }
    }

    @Test fun aSliderChangeNeverBlocksOnDecoderReleaseMonitor() {
        val sink = AndroidMediaSink()
        val renderer = renderer(sink, "media")
        val monitorTaken = CountDownLatch(1)
        val releaseMonitor = CountDownLatch(1)
        val codecThread = Thread({
            synchronized(renderer) {
                monitorTaken.countDown()
                releaseMonitor.await(5, TimeUnit.SECONDS)
            }
        }, "simulated-slow-codec-release")
        val ui = Executors.newSingleThreadExecutor()
        try {
            codecThread.start()
            assertTrue("Decoder release did not take the monitor", monitorTaken.await(2, TimeUnit.SECONDS))
            val updated = ui.submit {
                sink.setCarPlayVolumePercent(35)
                sink.setCarPlayVolumePercent(0)
            }
            updated.get(1, TimeUnit.SECONDS)
            val gain = renderer.javaClass.getDeclaredField("carPlayVolumePercent")
                .apply { isAccessible = true }.getInt(renderer)
            assertEquals(0, gain)
        } finally {
            releaseMonitor.countDown()
            codecThread.join(2_000)
            ui.shutdownNow()
            sink.close()
        }
    }
}
