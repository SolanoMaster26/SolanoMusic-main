// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the PC-audio feature is doing right now, shared between the capture
 * service, the Quick Settings tile and the dialog. Everything lives in one
 * process, so a plain object is enough; listeners are always called on the
 * main thread.
 */
object PcAudioState {
    data class Snapshot(
        val running: Boolean = false,
        /** Full links to open on the PC, best candidate first. Empty when the phone has no LAN address. */
        val urls: List<String> = emptyList(),
        val clients: Int = 0,
        val port: Int = 0,
    )

    @Volatile
    var snapshot: Snapshot = Snapshot()
        private set

    private val _running = MutableStateFlow(false)

    /** For the player's native button, which lights up while the stream is on. */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _pcVolume = MutableStateFlow(1f)

    /** The PC's volume as set from the phone (0..1). The player's volume bar drives it while streaming. */
    val pcVolume: StateFlow<Float> = _pcVolume.asStateFlow()

    fun setPcVolume(level: Float) {
        _pcVolume.value = level.coerceIn(0f, 1f)
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun set(next: Snapshot) {
        snapshot = next
        _running.value = next.running
        main.post { listeners.forEach { it() } }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }
}
