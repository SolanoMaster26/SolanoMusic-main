// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.music.solanomusic.R

/**
 * The see-through screen in front of the PC-audio service: starts the local
 * PCM stream server, then shows the link to open
 * on the PC (Quick Settings tile, notification, the player's "send to PC" button,
 * which also hands it to the share sheet) or, when asked with [EXTRA_PICKER] (the
 * player's separate "connect to a PC" button), the PC picker. The picker keeps
 * "Share link" as a fallback.
 */
class PcAudioActivity : ComponentActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var dialog: AlertDialog? = null
    private var autoShared = false
    private var picker: PcPicker? = null
    private var pickerRequested = false
    private val listener: () -> Unit = { onStateChanged() }

    // The PC picker may need Android's local-network permission on Android 17+.
    // Only asked on Android 17+ when the app targets SDK 37+: before that the platform doesn't
    // require it, and asking would just be refused. Discovery runs either way; if it was denied
    // the picker simply stays empty and shows its help text, and Share link still works.
    private val askLocalNetwork =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            openPicker()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PcAudioState.addListener(listener)
        if (PcAudioState.snapshot.running) {
            showInfo()
        } else if (savedInstanceState == null) {
            val start = Intent(this, PcAudioService::class.java)
                // Preserve the existing optional phone-volume ducking behaviour for player buttons.
                .putExtra(
                    PcAudioService.EXTRA_DUCK,
                    intent.getBooleanExtra(EXTRA_AUTO_SHARE, false) || wantsPicker(),
                )
            ContextCompat.startForegroundService(this, start)
        handler.postDelayed({
            if (!PcAudioState.snapshot.running && dialog == null && picker == null) fail(R.string.pcaudio_failed)
        }, START_TIMEOUT_MS)
        }
    }

    private fun onStateChanged() {
        val snapshot = PcAudioState.snapshot
        if (snapshot.running) {
            if (dialog == null && picker == null && !pickerRequested) showInfo()
        } else {
            dialog?.dismiss()
            picker?.dismiss()
        }
    }

    private fun showInfo() {
        val snapshot = PcAudioState.snapshot
        val link = snapshot.urls.firstOrNull()
        // From the separate "connect to a PC" button, with a network and the server's port
        // known: the PC picker. Everything else keeps the plain link dialog, unchanged.
        if (link != null && snapshot.port > 0 && wantsPicker()) {
            showPicker()
            return
        }
        val message = if (link == null) {
            getString(R.string.pcaudio_no_network, snapshot.port)
        } else {
            getString(R.string.pcaudio_dialog_body, snapshot.urls.joinToString("\n\n"))
        }
        val builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.pcaudio_dialog_title)
            .setMessage(message)
            .setNegativeButton(R.string.pcaudio_stop) { _, _ ->
                startService(Intent(this, PcAudioService::class.java).setAction(PcAudioService.ACTION_STOP))
            }
            .setOnDismissListener { finish() }
        if (link != null) {
            builder.setPositiveButton(R.string.pcaudio_share) { _, _ -> share(link) }
            builder.setNeutralButton(R.string.pcaudio_copy) { _, _ -> copy(link) }
        }
        dialog = builder.show()
        // Opened from the player's "send to PC" button: hand the link to the share sheet at
        // once, so the PC can pick it up (Quick Share, Telegram, mail...).
        if (link != null && !autoShared && intent.getBooleanExtra(EXTRA_AUTO_SHARE, false)) {
            autoShared = true
            copy(link)
            share(link)
        }
    }

    private fun wantsPicker(): Boolean = intent.getBooleanExtra(EXTRA_PICKER, false)

    private fun showPicker() {
        if (picker != null || pickerRequested) return
        pickerRequested = true
        if (needsLocalNetworkPermission()) {
            askLocalNetwork.launch(LOCAL_NETWORK_PERMISSION)
        } else {
            openPicker()
        }
    }

    private fun needsLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT >= 37 &&
            applicationInfo.targetSdkVersion >= 37 &&
            checkSelfPermission(LOCAL_NETWORK_PERMISSION) != PackageManager.PERMISSION_GRANTED

    private fun openPicker() {
        if (picker != null || isFinishing || isDestroyed) return
        if (!PcAudioState.snapshot.running) {
            finish()
            return
        }
        picker = PcPicker(
            activity = this,
            // Share link keeps its old behaviour: copy it and open the share sheet.
            onShareLink = {
                PcAudioState.snapshot.urls.firstOrNull()?.let { copy(it); share(it) }
            },
            onStop = {
                startService(Intent(this, PcAudioService::class.java).setAction(PcAudioService.ACTION_STOP))
            },
            onClosed = { finish() },
        ).also { it.show() }
    }

    private fun copy(link: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("SolanoMusic", link))
        Toast.makeText(this, R.string.pcaudio_copied, Toast.LENGTH_SHORT).show()
    }

    private fun share(link: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        startActivity(Intent.createChooser(send, getString(R.string.pcaudio_share)))
    }

    private fun fail(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onDestroy() {
        PcAudioState.removeListener(listener)
        handler.removeCallbacksAndMessages(null)
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        picker?.release()
        picker = null
        super.onDestroy()
    }

    companion object {
        /** Set by the player's "send to PC" button: show the link dialog and share it at once. */
        const val EXTRA_AUTO_SHARE = "auto_share"

        /** Set by the player's separate "connect to a PC" button: open the PC picker instead. */
        const val EXTRA_PICKER = "pc_picker"
        private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val START_TIMEOUT_MS = 8_000L
    }
}
