// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.content.Context
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Collections

/** Addresses and the access token for the PC-audio link. */
object PcAudioNet {
    const val DEFAULT_PORT = 8765

    private const val PREFS = "pcaudio"
    private const val KEY_TOKEN = "token"
    private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

    /**
     * A short random secret kept across sessions, so the link can be
     * bookmarked on the PC, yet nobody else on the same Wi-Fi can listen in
     * without it.
     */
    fun token(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_TOKEN, null)?.let { if (it.length >= 6) return it }
        val random = SecureRandom()
        val fresh = buildString { repeat(8) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
        prefs.edit().putString(KEY_TOKEN, fresh).apply()
        return fresh
    }

    /** The phone's private IPv4 addresses: Wi-Fi first, then hotspot and USB tethering. */
    fun addresses(): List<String> {
        val ranked = ArrayList<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (ni in Collections.list(interfaces)) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                val rank = if (name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("ap")) 0 else 1
                for (address in Collections.list(ni.inetAddresses)) {
                    if (address is Inet4Address && !address.isLoopbackAddress && address.isSiteLocalAddress) {
                        ranked.add(rank to (address.hostAddress ?: continue))
                    }
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return ranked.sortedBy { it.first }.map { it.second }.distinct()
    }

    fun urls(context: Context, port: Int): List<String> {
        val token = token(context)
        return addresses().map { "http://$it:$port/?k=$token" }
    }
}
