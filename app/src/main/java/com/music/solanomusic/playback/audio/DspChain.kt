package com.music.solanomusic.playback.audio

import android.util.Log
import com.music.solanomusic.BuildConfig
import com.music.solanomusic.playback.EqualizerProcessor
import com.music.solanomusic.playback.LoudnessProcessor
import com.music.solanomusic.playback.SpatialAudioProcessor
import com.music.solanomusic.playback.TransitionFilterProcessor

/**
 * Composite DSP chain executing SolanoMusic's custom audio processors in their canonical sequence:
 *
 * AudioBlock(Float32) -> SpatialAudioProcessor -> EqualizerProcessor
 *   -> TransitionFilterProcessor -> LoudnessProcessor -> AudioBlock(Float32)
 *
 * Operates purely on in-place Float32 audio blocks without intermediate fixed-point quantization,
 * preserving full dynamic range and headroom.
 *
 * Loudness normalization is the last stage, and per sink on purpose: each
 * player levels the track *it* is playing, so the two sides of a crossfade are
 * each levelled for their own song — see [LoudnessProcessor]. Last because its
 * limiter has to see the signal every other stage has finished shaping.
 * That limiter is also the equaliser's: [EqualizerProcessor] only takes back
 * half of a boost, and while it is shaping the signal the limiter stays on.
 *
 * ## Staying out of the way
 *
 * Every stage here self-bypasses when its own setting is off, returning before
 * it reads a single sample rather than multiplying through by unity. With all
 * three idle the block leaves this class byte-identical to how it arrived,
 * which is what lets [PcmBoundary]'s power-of-two scaling round-trip 16- and
 * 24-bit integers unchanged — see `PrecisionAudioSink.publishOutputExactness`.
 */
class DspChain(
    val spatial: SpatialAudioProcessor = SpatialAudioProcessor(),
    val equalizer: EqualizerProcessor = EqualizerProcessor(),
    val transition: TransitionFilterProcessor = TransitionFilterProcessor(),
    val loudness: LoudnessProcessor = LoudnessProcessor(),
) : FloatAudioProcessor {

    private var currentSampleRate: Int = 0
    private var processCounter: Long = 0L

    /** The app volume gain the last block ended on; see [applyAppVolume]. */
    private var appGain: Float = AppVolume.gain

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.currentSampleRate = sampleRate
        spatial.configure(sampleRate, channelCount)
        equalizer.configure(sampleRate, channelCount)
        transition.configure(sampleRate, channelCount)
        loudness.configure(sampleRate, channelCount)
    }

    /** A new track has begun gaplessly on this sink; see [LoudnessProcessor.onStreamBoundary]. */
    fun onStreamBoundary() {
        loudness.onStreamBoundary()
    }

    override fun process(block: AudioBlock) {
        if (block.frameCount == 0) return

        if (BuildConfig.DEBUG) {
            processCounter++
            if (processCounter == 1L || processCounter % 500L == 0L) {
                try {
                    val count = processCounter
                    val frames = block.frameCount
                    val sr = currentSampleRate
                    val spatialOn = spatial.enabled
                    val eqOn = equalizer.isEnabled
                    val transitionOn = transition.isFiltering
                    Log.d(
                        TAG,
                        "process() #$count frames=$frames sr=$sr " +
                            "spatial=$spatialOn eq=$eqOn transition=$transitionOn",
                    )
                } catch (_: Throwable) {
                }
            }
        }

        spatial.process(block)
        equalizer.process(block)
        transition.process(block)
        // The equaliser and spatial widener leave their overs in place for the stages
        // after them to see; the loudness stage's limiter is what catches whatever survives.
        loudness.holdLimiter = equalizer.isShaping || spatial.enabled
        loudness.process(block)
        applyAppVolume(block)
    }

    /**
     * The app's own volume, last so nothing after it can undo it and the
     * limiter above has already seen the full-scale signal. Ramped across the
     * block from where the previous block ended, so a drag of the slider is a
     * slide and not a step. Does nothing at unity.
     */
    private fun applyAppVolume(block: AudioBlock) {
        val target = AppVolume.gain
        val from = appGain
        if (from == 1f && target == 1f) return
        val channels = block.channelCount
        val frames = block.frameCount
        val samples = block.samples
        if (from == target) {
            for (i in 0 until frames * channels) samples[i] *= target
        } else {
            val step = (target - from) / frames
            var g = from
            var index = 0
            for (frame in 0 until frames) {
                g += step
                for (c in 0 until channels) {
                    samples[index] *= g
                    index++
                }
            }
        }
        appGain = target
    }

    @Suppress("DEPRECATION")
    override fun flush() {
        spatial.flush()
        equalizer.flush()
        transition.flush()
        loudness.flush()
    }

    override fun reset() {
        processCounter = 0L
        spatial.reset()
        equalizer.reset()
        transition.reset()
        loudness.reset()
    }

    companion object {
        private const val TAG = "DspChain"
    }
}
