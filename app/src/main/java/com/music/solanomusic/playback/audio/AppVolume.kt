// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.playback.audio

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SolanoMusic's own volume, applied inside the audio chain and independent of
 * the system's media volume (`STREAM_MUSIC`).
 *
 * The two multiply: the media volume sets how loud the phone is, this sets how
 * loud the app is within it. [DspChain] applies [gain] as its last stage, so it
 * is also what the "Audio to PC" tap copies. At 1.0 the stage does nothing at
 * all, which keeps the chain byte-identical for bit-exact output.
 *
 * Does not apply while the bit-perfect output is carrying a track: that path
 * skips the chain on purpose and the DAC owns the volume there.
 */
object AppVolume {
    private const val PREFS = "app_volume"
    private const val KEY_LEVEL = "level"

    private val _level = MutableStateFlow(1f)

    /** The slider position, 0..1. */
    val level: StateFlow<Float> = _level.asStateFlow()

    /** Linear gain the audio thread multiplies by. Read without locking. */
    @Volatile
    var gain: Float = 1f
        private set

    /** Brings back the level from the last run. Called once from the application. */
    fun load(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_LEVEL, 1f)
        apply(saved)
    }

    fun set(context: Context, level: Float) {
        apply(level)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_LEVEL, _level.value).apply()
    }

    private fun apply(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        _level.value = clamped
        gain = gainFor(clamped)
    }

    /**
     * Slider position to linear gain. Squared, so the lower half of the bar is
     * not all "nearly full volume": loudness is heard roughly logarithmically.
     */
    internal fun gainFor(level: Float): Float {
        val clamped = level.coerceIn(0f, 1f)
        return clamped * clamped
    }
}
