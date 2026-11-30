// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Finds SolanoMusic PC apps on the Wi-Fi (mDNS, "_solanomusic._tcp").
 * Run it only while the picker is visible: [start] when it opens, [stop] when it closes.
 * All callbacks arrive on the main thread.
 */
class PcDiscovery(
    context: Context,
    private val onChange: (List<PcDevice>) -> Unit,
    private val onLost: (deviceId: String) -> Unit = {},
) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    // Everything below is touched on the main thread only.
    private val devices = LinkedHashMap<String, PcDevice>()
    private val idByService = HashMap<String, String>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var started = false
    private var listener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start() {
        if (started) return
        started = true
        acquireMulticast()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}

            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { if (started) enqueue(info) }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { if (started) lost(info.serviceName) }
            }

            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "discovery failed to start: $errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        listener = l
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Exception) {
            Log.w(TAG, "discoverServices threw ${e.javaClass.simpleName}")
            listener = null
        }
    }

    fun stop() {
        if (!started) return
        started = false
        listener?.let {
            try {
                nsd.stopServiceDiscovery(it)
            } catch (_: IllegalArgumentException) {
                // Never started, or already stopped.
            }
        }
        listener = null
        queue.clear()
        resolving = false
        main.removeCallbacksAndMessages(null)
        releaseMulticast()
        devices.clear()
        idByService.clear()
    }

    private fun enqueue(info: NsdServiceInfo) {
        queue.addLast(info)
        pump()
    }

    /** resolveService fails with FAILURE_ALREADY_ACTIVE if two run at once: one at a time. */
    @Suppress("DEPRECATION")
    private fun pump() {
        if (resolving || !started) return
        val next = queue.removeFirstOrNull() ?: return
        resolving = true
        try {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    main.post {
                        resolving = false
                        if (started && errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                            main.postDelayed({ enqueue(info) }, RETRY_MS)
                        }
                        pump()
                    }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    main.post {
                        resolving = false
                        if (started) resolved(info)
                        pump()
                    }
                }
            })
        } catch (e: Exception) {
            resolving = false
            Log.w(TAG, "resolveService threw ${e.javaClass.simpleName}")
        }
    }

    private fun resolved(info: NsdServiceInfo) {
        fun txt(key: String): String? = info.attributes[key]?.toString(Charsets.UTF_8)

        // Ignore services whose protocol version we don't understand.
        if (txt("v")?.toIntOrNull() != PROTOCOL_VERSION) return
        val deviceId = txt("deviceId")?.takeIf { it.isNotEmpty() } ?: return
        val name = txt("deviceName")?.takeIf { it.isNotBlank() } ?: deviceId

        // Prefer IPv4: an IPv6 link-local address without interface is usually unreachable.
        val hosts = addressesOf(info)
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .distinct()
        if (hosts.isEmpty() || info.port <= 0) return

        idByService[info.serviceName] = deviceId
        devices[deviceId] = PcDevice(deviceId, name, hosts, info.port)
        onChange(devices.values.toList())
    }

    @Suppress("DEPRECATION")
    private fun addressesOf(info: NsdServiceInfo): List<InetAddress> =
        if (Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses
        } else {
            listOfNotNull(info.host)
        }

    private fun lost(serviceName: String) {
        queue.removeAll { it.serviceName == serviceName }
        val id = idByService.remove(serviceName) ?: return
        if (devices.remove(id) != null) {
            onChange(devices.values.toList())
            onLost(id)
        }
    }

    // Some phones filter multicast to save battery; discovery needs it while it runs.
    private fun acquireMulticast() {
        try {
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("solanomusic-nsd").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "multicast lock unavailable: ${e.javaClass.simpleName}")
        }
    }

    private fun releaseMulticast() {
        try {
            multicastLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private companion object {
        const val TAG = "SolanoMusicPcAudio"
        const val SERVICE_TYPE = "_solanomusic._tcp."
        const val PROTOCOL_VERSION = 1
        const val RETRY_MS = 500L
    }
}
