// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import com.music.solanomusic.playback.audio.AudioBlock
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/** Converts the post-DSP player PCM to the fixed 48 kHz, stereo, signed-16 WAV stream. */
internal class PcmStreamEncoder(private val outputRate: Int = OUTPUT_RATE) {
    private var inputRate = 0
    private var phase = 0.0
    private var previousLeft = 0f
    private var previousRight = 0f
    private var hasPrevious = false

    fun reset() {
        inputRate = 0
        phase = 0.0
        previousLeft = 0f
        previousRight = 0f
        hasPrevious = false
    }

    /** Called only from the active audio sink thread. Returns null until a full resampled block exists. */
    fun encode(block: AudioBlock, sampleRate: Int): ByteArray? {
        val frames = block.frameCount
        val channels = block.channelCount
        if (sampleRate <= 0 || frames <= 1 || channels <= 0) return null
        if (inputRate != sampleRate) {
            reset()
            inputRate = sampleRate
        }
        val capacity = (ceil(frames.toDouble() * outputRate / sampleRate).toInt() + 2) * 4
        val output = ByteArray(capacity)
        var at = 0
        val samples = block.samples
        for (frame in 0 until frames) {
            val base = frame * channels
            val left = samples[base]
            val right = if (channels == 1) left else samples[base + 1]
            if (!hasPrevious) {
                previousLeft = left
                previousRight = right
                hasPrevious = true
                continue
            }
            phase += outputRate.toDouble()
            while (phase >= sampleRate) {
                val fraction = (1.0 - (phase - sampleRate) / outputRate).toFloat().coerceIn(0f, 1f)
                val l = previousLeft + (left - previousLeft) * fraction
                val r = previousRight + (right - previousRight) * fraction
                val ls = (l.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
                val rs = (r.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
                output[at++] = ls.toByte()
                output[at++] = (ls shr 8).toByte()
                output[at++] = rs.toByte()
                output[at++] = (rs shr 8).toByte()
                phase -= sampleRate.toDouble()
            }
            previousLeft = left
            previousRight = right
        }
        return if (at == 0) null else output.copyOf(at)
    }

    companion object { const val OUTPUT_RATE = 48_000 }
}

/** Audio-thread entry point. Conversion is local; socket fan-out happens on a worker. */
internal object PcAudioPcmTap {
    private const val QUEUE_CAPACITY = 8
    private val active = AtomicBoolean(false)
    private val queue = ArrayBlockingQueue<ByteArray>(QUEUE_CAPACITY)
    @Volatile private var encoder = PcmStreamEncoder()
    @Volatile private var server: PcAudioServer? = null
    @Volatile private var worker: Thread? = null

    val isRunning: Boolean get() = active.get()

    fun start(target: PcAudioServer) {
        stop()
        encoder = PcmStreamEncoder()
        queue.clear()
        server = target
        active.set(true)
        worker = Thread({
            while (active.get() || queue.isNotEmpty()) {
                try {
                    val chunk = queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                    server?.publish(chunk)
                } catch (_: InterruptedException) {
                    if (!active.get()) break
                } catch (_: Throwable) {
                    // A failed client must never interrupt playback.
                }
            }
        }, "pcaudio-pcm-stream").apply { isDaemon = true; start() }
    }

    /** Non-blocking. If the network worker falls behind, discard its oldest queued audio. */
    fun offer(block: AudioBlock, sampleRate: Int) {
        if (!active.get()) return
        val bytes = try { encoder.encode(block, sampleRate) } catch (_: Throwable) { null } ?: return
        if (!queue.offer(bytes)) {
            queue.poll()
            queue.offer(bytes)
        }
    }

    fun stop() {
        active.set(false)
        worker?.interrupt()
        worker?.join(250)
        worker = null
        server = null
        queue.clear()
    }
}
