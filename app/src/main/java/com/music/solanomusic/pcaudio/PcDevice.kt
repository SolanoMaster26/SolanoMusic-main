// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

/**
 * A PC running SolanoMusic PC, as found on the Wi-Fi through mDNS.
 *
 * [hosts] are its IPv4 candidates (a PC with a VPN or virtual adapters announces
 * several; only some are reachable from the phone). [port] is the control port.
 */
data class PcDevice(
    val deviceId: String,
    val name: String,
    val hosts: List<String>,
    val port: Int,
)
