// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import org.json.JSONObject

/** Result of a call to the PC's control API (protocol v1). Blocking: call off the main thread. */
sealed class PcResult<out T> {
    data class Ok<T>(val value: T) : PcResult<T>()

    /** [http] is 0 when the PC could not be reached at all; [error] is the JSON "error" reason, or "network". */
    data class Fail(val http: Int, val error: String) : PcResult<Nothing>()
}

/** One function per route of the PC's control API. */
object PcControl {
    private const val TIMEOUT_MS = 4_000

    data class Paired(val token: String, val deviceId: String, val deviceName: String)

    /** First of the device's addresses that answers /info as that same device, or null. */
    fun reachableHost(device: PcDevice): String? {
        for (host in device.hosts) {
            val r = call(host, device.port, "GET", "/info", null, null, 1_500)
            if (r is PcResult.Ok && r.value.optString("deviceId") == device.deviceId) return host
        }
        return null
    }

    fun pair(host: String, port: Int, code: String, phoneName: String): PcResult<Paired> {
        val body = JSONObject().put("code", code).put("name", phoneName).toString()
        return when (val r = call(host, port, "POST", "/pair", null, body, TIMEOUT_MS)) {
            is PcResult.Ok -> {
                val token = r.value.optString("token")
                if (token.isEmpty()) {
                    PcResult.Fail(0, "bad-response")
                } else {
                    PcResult.Ok(Paired(token, r.value.optString("deviceId"), r.value.optString("deviceName")))
                }
            }
            is PcResult.Fail -> r
        }
    }

    /** Tells the PC to start pulling this phone's stream. [phoneHost] only when the PC must not guess it. */
    fun connect(
        host: String,
        port: Int,
        token: String,
        audioPort: Int,
        key: String,
        phoneName: String,
        phoneHost: String?,
    ): PcResult<Unit> {
        val body = JSONObject().put("port", audioPort).put("key", key).put("name", phoneName)
        if (phoneHost != null) body.put("host", phoneHost)
        return when (val r = call(host, port, "POST", "/connect", token, body.toString(), TIMEOUT_MS)) {
            is PcResult.Ok -> PcResult.Ok(Unit)
            is PcResult.Fail -> r
        }
    }

    /** True when the PC says it is connected to the stream. */
    fun connected(host: String, port: Int, token: String): PcResult<Boolean> =
        when (val r = call(host, port, "GET", "/status", token, null, TIMEOUT_MS)) {
            is PcResult.Ok -> PcResult.Ok(r.value.optBoolean("connected", false))
            is PcResult.Fail -> r
        }

    fun disconnect(host: String, port: Int, token: String, timeoutMs: Int = TIMEOUT_MS): PcResult<Unit> =
        when (val r = call(host, port, "POST", "/disconnect", token, "{}", timeoutMs)) {
            is PcResult.Ok -> PcResult.Ok(Unit)
            is PcResult.Fail -> r
        }

    private fun call(
        host: String,
        port: Int,
        method: String,
        path: String,
        bearer: String?,
        json: String?,
        timeoutMs: Int,
    ): PcResult<JSONObject> {
        return try {
            val response = PcHttp.request(host, port, method, path, bearer, json, timeoutMs)
            val obj = try {
                JSONObject(response.body)
            } catch (_: Exception) {
                JSONObject()
            }
            if (response.status in 200..299) {
                PcResult.Ok(obj)
            } else {
                PcResult.Fail(response.status, obj.optString("error", "http-${response.status}"))
            }
        } catch (_: Exception) {
            PcResult.Fail(0, "network")
        }
    }
}
