package com.spartasoap.carhornhonking

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Small on-device detector tuned for the strong, stable tones produced by vehicle horns.
 * It intentionally uses no network connection and does not store microphone audio.
 */
class HornListener(
    private val onLevel: (Float) -> Unit,
    private val onHornDetected: () -> Unit
) {
    private val running = AtomicBoolean(false)
    private val suppressed = AtomicBoolean(false)
    private var recorder: AudioRecord? = null
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running.get()) return true

        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimum <= 0) return false

        val audioRecord = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minimum, WINDOW_SIZE * 4))
                .build()
        } catch (_: Exception) {
            // Builder setup can still fail on vendor-specific audio implementations.
            try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minimum, WINDOW_SIZE * 4)
                )
            } catch (_: Exception) {
                return false
            }
        }

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            return false
        }

        return try {
            audioRecord.startRecording()
            recorder = audioRecord
            running.set(true)
            worker = thread(name = "car-horn-listener", isDaemon = true) { listenLoop(audioRecord) }
            true
        } catch (_: Exception) {
            audioRecord.release()
            false
        }
    }

    fun suppressDetections(value: Boolean) {
        suppressed.set(value)
    }

    fun stop() {
        running.set(false)
        try {
            recorder?.stop()
        } catch (_: Exception) {
            // The recorder may already have stopped during lifecycle cleanup.
        }
        worker?.join(400)
        worker = null
        recorder?.release()
        recorder = null
    }

    private fun listenLoop(audioRecord: AudioRecord) {
        val samples = ShortArray(WINDOW_SIZE)
        val normalized = DoubleArray(WINDOW_SIZE)
        var consecutiveHornFrames = 0
        var previousFrequency = 0.0
        var lastTriggerAt = 0L
        var lastLevelUpdateAt = 0L

        while (running.get()) {
            val read = audioRecord.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
            if (read <= 0) continue

            var mean = 0.0
            for (i in 0 until read) mean += samples[i]
            mean /= read

            var energy = 0.0
            for (i in 0 until read) {
                val value = (samples[i] - mean) / 32768.0
                val window = 0.5 - 0.5 * cos(2.0 * PI * i / (read - 1))
                normalized[i] = value * window
                energy += normalized[i] * normalized[i]
            }

            val rms = sqrt(energy / read)
            val now = SystemClock.elapsedRealtime()
            if (now - lastLevelUpdateAt >= 80) {
                // Logarithmic scaling makes the meter useful for normal room sound levels.
                val meter = ((ln(rms.coerceAtLeast(0.0001)) - ln(0.001)) /
                    (ln(0.18) - ln(0.001))).toFloat().coerceIn(0f, 1f)
                onLevel(meter)
                lastLevelUpdateAt = now
            }

            if (suppressed.get() || now - lastTriggerAt < COOLDOWN_MS || rms < MIN_RMS) {
                consecutiveHornFrames = 0
                previousFrequency = 0.0
                continue
            }

            var strongestFrequency = 0.0
            var strongestPower = 0.0
            var frequency = MIN_HORN_HZ
            while (frequency <= MAX_HORN_HZ) {
                val power = goertzelPower(normalized, read, frequency)
                if (power > strongestPower) {
                    strongestPower = power
                    strongestFrequency = frequency
                }
                frequency += FREQUENCY_STEP_HZ
            }

            // Portion of time-domain energy represented by the strongest stable tone.
            val tonalShare = (2.0 * strongestPower / (read * energy.coerceAtLeast(1e-12)))
                .coerceIn(0.0, 1.0)
            // Real horns often contain two notes, so the strongest peak may alternate
            // between them from one frame to the next.
            val stablePitch = previousFrequency == 0.0 ||
                kotlin.math.abs(strongestFrequency - previousFrequency) <= 240.0
            val hornLike = tonalShare >= MIN_TONAL_SHARE && stablePitch

            if (hornLike) {
                consecutiveHornFrames += 1
                previousFrequency = strongestFrequency
            } else {
                consecutiveHornFrames = maxOf(0, consecutiveHornFrames - 1)
                if (consecutiveHornFrames == 0) previousFrequency = 0.0
            }

            if (consecutiveHornFrames >= REQUIRED_FRAMES) {
                lastTriggerAt = now
                consecutiveHornFrames = 0
                previousFrequency = 0.0
                onHornDetected()
            }
        }
    }

    private fun goertzelPower(samples: DoubleArray, count: Int, frequency: Double): Double {
        val coefficient = 2.0 * cos(2.0 * PI * frequency / SAMPLE_RATE)
        var previous = 0.0
        var previousPrevious = 0.0
        for (i in 0 until count) {
            val current = samples[i] + coefficient * previous - previousPrevious
            previousPrevious = previous
            previous = current
        }
        return previousPrevious * previousPrevious + previous * previous -
            coefficient * previous * previousPrevious
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val WINDOW_SIZE = 1_024
        private const val MIN_HORN_HZ = 160.0
        private const val MAX_HORN_HZ = 1_200.0
        private const val FREQUENCY_STEP_HZ = 20.0
        private const val MIN_RMS = 0.0032
        private const val MIN_TONAL_SHARE = 0.165
        private const val REQUIRED_FRAMES = 2
        private const val COOLDOWN_MS = 5_000L
    }
}
