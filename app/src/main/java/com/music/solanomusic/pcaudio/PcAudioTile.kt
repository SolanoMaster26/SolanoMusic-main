// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.music.solanomusic.R

/** Quick Settings tile: one tap to start sending the app's audio to a PC, or to see the link while it runs. */
class PcAudioTile : TileService() {

    private val listener: () -> Unit = { draw() }

    override fun onStartListening() {
        PcAudioState.addListener(listener)
        draw()
    }

    override fun onStopListening() {
        PcAudioState.removeListener(listener)
    }

    override fun onClick() {
        val intent = Intent(this, PcAudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun draw() {
        val tile = qsTile ?: return
        val running = PcAudioState.snapshot.running
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(if (running) R.string.pcaudio_tile_on else R.string.pcaudio_tile_off)
        }
        tile.updateTile()
    }
}
