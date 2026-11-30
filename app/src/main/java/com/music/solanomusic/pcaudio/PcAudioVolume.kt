// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * Turns the phone's own speaker/headphones down while the audio is going to the
 * PC, and puts it back afterwards.
 *
 * Android's playback capture copies the app's audio before it reaches the
 * speaker, so lowering the music stream does not make the PC quieter. The
 * previous level is kept on disk, so even if the process dies while ducked the
 * next start still knows what to restore. While streaming the volume is held
 * low: any change is put back (see [lock]). Stopping gives it back.
 */
object PcAudioVolume {
    private const val PREFS = "pcaudio"
    private const val KEY_SAVED = "saved_volume"
    private const val KEY_DUCKED = "ducked_volume"
    private const val KEY_PERCENT = "duck_percent"

    /** How low the phone goes, 0-100 % of its range. Default: silent. */
    fun duckPercent(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PERCENT, 0).coerceIn(0, 100)

    fun setDuckPercent(context: Context, percent: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PERCENT, percent.coerceIn(0, 100)).apply()
    }

    private var observer: ContentObserver? = null
    private var receiver: BroadcastReceiver? = null

    /**
     * Holds the music volume at [target] for as long as the stream runs: any
     * change (hardware keys, the volume panel, the in-app bar) is put straight
     * back. Android has no way to block the keys, so this watches and corrects.
     */
    private fun lock(context: Context, target: Int) {
        unlock(context)
        val app = context.applicationContext
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val hold = {
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != target) {
                try {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                } catch (_: SecurityException) {
                }
            }
        }
        val handler = Handler(Looper.getMainLooper())
        val watcher = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = hold()
        }
        app.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, watcher)
        observer = watcher
        val listener = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) = hold()
        }
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(listener, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            app.registerReceiver(listener, filter)
        }
        receiver = listener
    }

    private fun unlock(context: Context) {
        val app = context.applicationContext
        observer?.let { app.contentResolver.unregisterContentObserver(it) }
        observer = null
        receiver?.let {
            try {
                app.unregisterReceiver(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        receiver = null
    }

    fun duck(context: Context) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (max * duckPercent(context) / 100f).roundToInt()
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        // A level saved by a run that never got to restore it is the real original.
        val original = if (prefs.contains(KEY_SAVED)) prefs.getInt(KEY_SAVED, current) else current
        prefs.edit().putInt(KEY_SAVED, original).putInt(KEY_DUCKED, target).apply()
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (_: SecurityException) {
            // Do-not-disturb rules can refuse a change; streaming still works.
        }
        lock(context, target)
    }

    fun restore(context: Context) {
        unlock(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_SAVED)) return
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val saved = prefs.getInt(KEY_SAVED, -1)
        val ducked = prefs.getInt(KEY_DUCKED, -1)
        prefs.edit().remove(KEY_SAVED).remove(KEY_DUCKED).apply()
        if (audio == null || saved < 0) return
        // Only if it is still where we left it; otherwise the user changed it on purpose.
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == ducked) {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0)
            } catch (_: SecurityException) {
            }
        }
    }
}
