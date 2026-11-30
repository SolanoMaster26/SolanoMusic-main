// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.content.Context

/**
 * Pairing tokens, one per PC (keyed by the deviceId the PC announces).
 * Plain private SharedPreferences: the app has no encrypted store yet, and the token
 * only grants "play this phone's audio on that PC" on the local network.
 * Never log a token.
 */
object PcTokenStore {
    private const val PREFS = "pcaudio_pcs"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun token(context: Context, deviceId: String): String? =
        prefs(context).getString("token:$deviceId", null)

    fun isPaired(context: Context, deviceId: String): Boolean = token(context, deviceId) != null

    fun save(context: Context, deviceId: String, token: String, name: String) {
        prefs(context).edit()
            .putString("token:$deviceId", token)
            .putString("name:$deviceId", name)
            .apply()
    }

    /** After a 401: the PC forgot this phone. */
    fun forget(context: Context, deviceId: String) {
        prefs(context).edit().remove("token:$deviceId").remove("name:$deviceId").apply()
    }
}
