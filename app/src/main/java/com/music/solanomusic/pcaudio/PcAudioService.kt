// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.NotificationCompat
import com.music.solanomusic.R

/** Hosts the existing PC protocol while the player's post-DSP PCM tap feeds it. */
class PcAudioService : Service() {
    private var server: PcAudioServer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var duckVolume = false
    @Volatile private var lastListenerAt = 0L

    private val idleCheck = object : Runnable {
        override fun run() {
            if (!running) return
            if ((server?.clientCount ?: 0) > 0) lastListenerAt = SystemClock.elapsedRealtime()
            if (SystemClock.elapsedRealtime() - lastListenerAt >= IDLE_LIMIT_MS) {
                stopSelf()
                return
            }
            main.postDelayed(this, IDLE_CHECK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        duckVolume = intent?.getBooleanExtra(EXTRA_DUCK, false) ?: false
        try {
            begin()
        } catch (t: Throwable) {
            Log.e(TAG, "could not start PC audio server", t)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        ensureChannel()
        val initial = notification(null, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, initial)
        }
        val web = PcAudioServer(applicationContext, PcAudioNet.token(this), SAMPLE_RATE, 2)
        val port = web.start(PcAudioNet.DEFAULT_PORT)
        web.onClientsChanged = { clients ->
            if (clients > 0) lastListenerAt = SystemClock.elapsedRealtime()
            publishState(web.port, clients)
        }
        server = web
        PcAudioPcmTap.start(web)
        acquireLocks()
        running = true
        lastListenerAt = SystemClock.elapsedRealtime()
        PcAudioState.setPcVolume(1f)
        if (duckVolume) PcAudioVolume.duck(this)
        publishState(port, 0)
        main.postDelayed(idleCheck, IDLE_CHECK_MS)
    }

    private fun publishState(port: Int, clients: Int) {
        val urls = PcAudioNet.urls(this, port)
        PcAudioState.set(PcAudioState.Snapshot(true, urls, clients, port))
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, notification(urls.firstOrNull(), clients))
        requestTileRefresh()
    }

    private fun requestTileRefresh() {
        try {
            TileService.requestListeningState(this, ComponentName(this, PcAudioTile::class.java))
        } catch (_: Exception) {
            // The tile is optional; nothing depends on it.
        }
    }

    private fun acquireLocks() {
        try {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SolanoMusic:PcAudio").apply {
                setReferenceCounted(false)
                acquire()
            }
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifi.createWifiLock(mode, "SolanoMusic:PcAudio").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "could not hold wake/wifi locks", t)
        }
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.pcaudio_channel_name), NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(url: String?, clients: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, PcAudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, PcAudioService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = if (url == null) getString(R.string.pcaudio_notif_starting) else url
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pcaudio)
            .setContentTitle(getString(R.string.pcaudio_notif_title, clients))
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, getString(R.string.pcaudio_stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacks(idleCheck)
        PcConnection.disconnectAll()
        PcAudioPcmTap.stop()
        server?.close()
        server = null
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        PcAudioVolume.restore(this)
        PcAudioState.set(PcAudioState.Snapshot())
        requestTileRefresh()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.music.solanomusic.pcaudio.STOP"
        const val EXTRA_DUCK = "duck_volume"
        private const val TAG = "SolanoMusicPcAudio"
        private const val CHANNEL_ID = "pcaudio"
        private const val NOTIFICATION_ID = 7421
        private const val SAMPLE_RATE = PcmStreamEncoder.OUTPUT_RATE
        private const val IDLE_LIMIT_MS = 15 * 60 * 1000L
        private const val IDLE_CHECK_MS = 30_000L
    }
}
