// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import java.util.concurrent.ConcurrentHashMap

/**
 * The PCs this phone has told to pull its audio, kept in memory next to [PcAudioState].
 * Every way of stopping the service ends in PcAudioService.onDestroy(), which calls
 * [disconnectAll] so the PC stops instead of retrying every 2 seconds.
 */
object PcConnection {
    private class Target(val host: String, val port: Int, val token: String)

    private val targets = ConcurrentHashMap<String, Target>()

    fun remember(deviceId: String, host: String, port: Int, token: String) {
        targets[deviceId] = Target(host, port, token)
    }

    fun forget(deviceId: String) {
        targets.remove(deviceId)
    }

    /** Fire and forget on its own thread, short timeouts: onDestroy runs on the main thread. */
    fun disconnectAll() {
        if (targets.isEmpty()) return
        val pending = targets.values.toList()
        targets.clear()
        Thread({
            for (t in pending) PcControl.disconnect(t.host, t.port, t.token, timeoutMs = 2_000)
        }, "pcaudio-disconnect").start()
    }
}
