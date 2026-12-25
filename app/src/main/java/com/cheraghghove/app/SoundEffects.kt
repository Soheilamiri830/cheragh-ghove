package com.cheraghghove.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class SoundEffects {
    private val sampleRate = 44100
    private val executor = Executors.newSingleThreadExecutor()

    private val clickOnSamples: ShortArray = synthesizeClick(startFreq = 1650.0, decay = 95.0, durationMs = 28)
    private val clickOffSamples: ShortArray = synthesizeClick(startFreq = 980.0, decay = 110.0, durationMs = 26)

    private fun synthesizeClick(startFreq: Double, decay: Double, durationMs: Int): ShortArray {
        val count = (sampleRate * durationMs) / 1000
        val out = ShortArray(count)
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val envelope = exp(-decay * t)
            // Short mechanical snap: damped tone + tiny transient burst
            val tone = sin(2.0 * PI * startFreq * t)
            val snap = sin(2.0 * PI * (startFreq * 2.3) * t) * exp(-280.0 * t)
            val value = (0.65 * tone + 0.35 * snap) * envelope
            out[i] = (value * Short.MAX_VALUE * 0.55).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    fun playSwitchClick(turningOn: Boolean) {
        val samples = if (turningOn) clickOnSamples else clickOffSamples
        executor.execute {
            playSamples(samples)
        }
    }

    private fun playSamples(samples: ShortArray) {
        var track: AudioTrack? = null
        try {
            val bufferSizeBytes = samples.size * 2
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(50)
        } catch (_: Exception) {
            // Audio unavailable or interrupted; ignore cleanly
        } finally {
            try {
                track?.stop()
            } catch (_: Exception) {
            }
            try {
                track?.release()
            } catch (_: Exception) {
            }
        }
    }

    fun release() {
        executor.shutdownNow()
    }
}
