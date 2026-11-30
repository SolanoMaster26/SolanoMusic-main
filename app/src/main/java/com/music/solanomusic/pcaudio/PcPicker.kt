// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.music.solanomusic.R
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The PC picker: lists the PCs found on the Wi-Fi, pairs with a 6-digit code the first
 * time, then tells the chosen PC to start pulling the audio. Lives inside PcAudioActivity.
 *
 * Share link / Stop keep their old meaning. Closing the dialog stops discovery.
 */
class PcPicker(
    private val activity: Activity,
    private val onShareLink: () -> Unit,
    private val onStop: () -> Unit,
    private val onClosed: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val devices = ArrayList<PcDevice>()

    private lateinit var dialog: AlertDialog
    private lateinit var status: TextView
    private lateinit var adapter: ArrayAdapter<PcDevice>
    private var codeDialog: AlertDialog? = null

    private var closed = false
    private var busy: PcDevice? = null
    private var attempt = 0 // bumped on every new connection try; stale results are dropped

    private val discovery = PcDiscovery(
        activity,
        onChange = { list -> onDevices(list) },
        onLost = { id -> onDeviceLost(id) },
    )

    fun show() {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        status = TextView(activity).apply {
            setText(R.string.pcaudio_picker_searching)
            setPadding(0, dp(4), 0, dp(8))
        }
        adapter = object : ArrayAdapter<PcDevice>(activity, 0, devices) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val device = getItem(position)!!
                val row = (convertView as? TextView) ?: TextView(activity).apply {
                    textSize = 16f
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    compoundDrawablePadding = dp(12)
                    setPadding(0, dp(12), 0, dp(12))
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_pcaudio, 0, 0, 0)
                }
                val paired = PcTokenStore.isPaired(activity, device.deviceId)
                row.text = if (paired) {
                    activity.getString(R.string.pcaudio_picker_row_paired, device.name)
                } else {
                    device.name
                }
                return row
            }
        }
        val list = ListView(activity).apply {
            adapter = this@PcPicker.adapter
            setOnItemClickListener { _, _, position, _ -> choose(devices[position]) }
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(status)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)))
        }

        dialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.pcaudio_picker_title)
            .setView(root)
            .setNeutralButton(R.string.pcaudio_share) { _, _ -> onShareLink() }
            .setNegativeButton(R.string.pcaudio_stop) { _, _ -> onStop() }
            .setOnDismissListener { release(); onClosed() }
            .create()
        dialog.show()

        discovery.start()
        // After a few seconds with nothing found, say what to check.
        main.postDelayed({
            if (!closed && devices.isEmpty() && busy == null) status.setText(R.string.pcaudio_picker_help)
        }, HELP_AFTER_MS)
    }

    fun dismiss() {
        if (::dialog.isInitialized && dialog.isShowing) dialog.dismiss()
    }

    /** Idempotent: stops discovery and background work, and cancels a half-made connection. */
    fun release() {
        if (closed) return
        closed = true
        discovery.stop()
        main.removeCallbacksAndMessages(null)
        codeDialog?.setOnDismissListener(null)
        codeDialog?.dismiss()
        codeDialog = null
        val pending = busy
        busy = null
        attempt++
        io.shutdownNow()
        if (pending != null) cancelOnPc(pending)
    }

    // ---- discovery results

    private fun onDevices(list: List<PcDevice>) {
        if (closed) return
        devices.clear()
        devices.addAll(list)
        adapter.notifyDataSetChanged()
        if (busy == null) {
            status.setText(if (devices.isEmpty()) R.string.pcaudio_picker_searching else R.string.pcaudio_picker_choose)
        }
    }

    private fun onDeviceLost(id: String) {
        if (closed) return
        val lost = busy
        if (lost != null && lost.deviceId == id) {
            attempt++
            busy = null
            status.text = activity.getString(R.string.pcaudio_picker_lost, lost.name)
        }
    }

    // ---- choosing, pairing, connecting

    private fun choose(device: PcDevice) {
        if (busy != null) return
        val token = PcTokenStore.token(activity, device.deviceId)
        if (token == null) askCode(device, null) else connect(device, token)
    }

    private fun askCode(device: PcDevice, error: Int?) {
        val density = activity.resources.displayMetrics.density
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(CODE_LENGTH))
            hint = "123456"
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * density).toInt()
            setPadding(pad, 0, pad, 0)
            addView(TextView(activity).apply {
                setText(error ?: R.string.pcaudio_code_hint)
            })
            addView(input)
        }
        codeDialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(activity.getString(R.string.pcaudio_code_title, device.name))
            .setView(body)
            .setPositiveButton(R.string.pcaudio_code_ok) { _, _ -> pair(device, input.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        input.requestFocus()
    }

    private fun pair(device: PcDevice, code: String) {
        if (code.length < CODE_LENGTH) {
            askCode(device, R.string.pcaudio_code_bad)
            return
        }
        val mine = ++attempt
        busy = device
        status.text = activity.getString(R.string.pcaudio_picker_connecting, device.name)
        io.execute {
            val host = PcControl.reachableHost(device)
            val result = if (host == null) {
                PcResult.Fail(0, "network")
            } else {
                PcControl.pair(host, device.port, code, phoneName())
            }
            main.post {
                if (closed || mine != attempt) return@post
                busy = null
                when {
                    result is PcResult.Ok -> {
                        PcTokenStore.save(activity, device.deviceId, result.value.token, device.name)
                        adapter.notifyDataSetChanged()
                        connect(device, result.value.token)
                    }
                    result is PcResult.Fail && result.http == 403 -> {
                        status.setText(R.string.pcaudio_picker_choose)
                        askCode(device, R.string.pcaudio_code_bad)
                    }
                    result is PcResult.Fail && result.http == 429 -> {
                        status.setText(R.string.pcaudio_picker_choose)
                        askCode(device, R.string.pcaudio_code_locked)
                    }
                    else -> status.text = activity.getString(R.string.pcaudio_picker_unreachable, device.name)
                }
            }
        }
    }

    private fun connect(device: PcDevice, token: String) {
        val mine = ++attempt
        busy = device
        status.text = activity.getString(R.string.pcaudio_picker_connecting, device.name)
        val snapshot = PcAudioState.snapshot
        val key = PcAudioNet.token(activity)
        val baseline = snapshot.clients
        io.execute {
            val host = PcControl.reachableHost(device)
            if (host == null) {
                main.post { failed(mine, device, R.string.pcaudio_picker_unreachable) }
                return@execute
            }
            // Only send our own address when it is on the PC's /24; otherwise the PC uses the
            // address the request came from, which is right for a single network.
            val phoneHost = PcAudioNet.addresses().firstOrNull { sameSubnet24(it, host) }
            val result = PcControl.connect(host, device.port, token, snapshot.port, key, phoneName(), phoneHost)
            if (result is PcResult.Fail) {
                main.post {
                    if (closed || mine != attempt) return@post
                    if (result.http == 401) {
                        // The PC forgot this phone: ask for the code again.
                        PcTokenStore.forget(activity, device.deviceId)
                        busy = null
                        adapter.notifyDataSetChanged()
                        status.setText(R.string.pcaudio_picker_choose)
                        askCode(device, null)
                    } else {
                        failed(mine, device, R.string.pcaudio_picker_unreachable)
                    }
                }
                return@execute
            }
            PcConnection.remember(device.deviceId, host, device.port, token)

            // Confirm: our server sees a new listener, or the PC says it is connected.
            val deadline = System.currentTimeMillis() + CONFIRM_MS
            var ok = false
            while (System.currentTimeMillis() < deadline && !Thread.currentThread().isInterrupted) {
                if (PcAudioState.snapshot.clients > baseline) { ok = true; break }
                val s = PcControl.connected(host, device.port, token)
                if (s is PcResult.Ok && s.value) { ok = true; break }
                try {
                    Thread.sleep(POLL_MS)
                } catch (_: InterruptedException) {
                    return@execute
                }
            }
            main.post {
                if (closed || mine != attempt) return@post
                if (ok) {
                    busy = null
                    dismiss() // the service keeps running; its notification shows the listeners
                } else {
                    // Stop the PC from retrying every 2 seconds against a stream it can't reach.
                    cancelOnPc(device)
                    failed(mine, device, R.string.pcaudio_picker_timeout)
                }
            }
        }
    }

    private fun failed(mine: Int, device: PcDevice, message: Int) {
        if (closed || mine != attempt) return
        busy = null
        status.text = activity.getString(message, device.name)
    }

    /** Best effort, off the main thread; used when a connection attempt is abandoned. */
    private fun cancelOnPc(device: PcDevice) {
        val token = PcTokenStore.token(activity, device.deviceId) ?: return
        PcConnection.forget(device.deviceId)
        Thread({
            val host = PcControl.reachableHost(device) ?: return@Thread
            PcControl.disconnect(host, device.port, token, timeoutMs = 2_000)
        }, "pcaudio-cancel").start()
    }

    private fun phoneName(): String =
        (Settings.Global.getString(activity.contentResolver, "device_name") ?: android.os.Build.MODEL)
            .take(48)

    private fun sameSubnet24(a: String, b: String): Boolean {
        val pa = a.split('.')
        val pb = b.split('.')
        return pa.size == 4 && pb.size == 4 && pa.take(3) == pb.take(3)
    }

    private companion object {
        const val CODE_LENGTH = 6
        const val HELP_AFTER_MS = 6_000L
        const val CONFIRM_MS = 8_000L
        const val POLL_MS = 600L
    }
}
