// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Minimal HTTP/1.1 client over a plain socket, for the PC's control port.
 *
 * Why not HttpURLConnection or OkHttp: the manifest sets usesCleartextTraffic="false",
 * and the PC speaks plain HTTP on the LAN. Android's HTTP stacks would refuse it
 * ("Cleartext HTTP traffic not permitted"); a raw socket is not subject to that policy,
 * and it avoids loosening the policy for the whole app. The audio server already does
 * the same on the server side.
 */
internal object PcHttp {
    class Response(val status: Int, val body: String)

    private const val MAX_RESPONSE = 16 * 1024

    /** Never put the token in an exception message or a log line. */
    fun request(
        host: String,
        port: Int,
        method: String,
        path: String,
        bearer: String? = null,
        json: String? = null,
        timeoutMs: Int = 4_000,
    ): Response {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            val body = (json ?: "").toByteArray(Charsets.UTF_8)
            val head = buildString {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append(':').append(port).append("\r\n")
                append("Connection: close\r\n")
                append("Accept: application/json\r\n")
                if (bearer != null) append("Authorization: Bearer ").append(bearer).append("\r\n")
                if (json != null || method == "POST") {
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ").append(body.size).append("\r\n")
                }
                append("\r\n")
            }
            val out = socket.getOutputStream()
            out.write(head.toByteArray(Charsets.US_ASCII))
            if (body.isNotEmpty()) out.write(body)
            out.flush()
            return parse(socket.getInputStream())
        }
    }

    private fun parse(input: InputStream): Response {
        val raw = ByteArrayOutputStream()
        val buffer = ByteArray(2048)
        var headerEnd = -1
        while (headerEnd < 0) {
            val n = input.read(buffer)
            if (n < 0) break
            raw.write(buffer, 0, n)
            if (raw.size() > MAX_RESPONSE) throw java.io.IOException("response too large")
            headerEnd = indexOfHeaderEnd(raw.toByteArray())
        }
        val bytes = raw.toByteArray()
        if (headerEnd < 0) throw java.io.IOException("bad response")
        val header = String(bytes, 0, headerEnd, Charsets.ISO_8859_1)
        val status = header.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw java.io.IOException("bad status line")
        val length = header.lineSequence()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull()
        val bodyStart = headerEnd + 4
        val body = ByteArrayOutputStream()
        body.write(bytes, bodyStart, bytes.size - bodyStart)
        while (length == null || body.size() < length) {
            val n = input.read(buffer)
            if (n < 0) break
            body.write(buffer, 0, n)
            if (body.size() > MAX_RESPONSE) throw java.io.IOException("response too large")
        }
        return Response(status, body.toString(Charsets.UTF_8.name()))
    }

    private fun indexOfHeaderEnd(data: ByteArray): Int {
        for (i in 0..data.size - 4) {
            if (data[i] == '\r'.code.toByte() && data[i + 1] == '\n'.code.toByte() &&
                data[i + 2] == '\r'.code.toByte() && data[i + 3] == '\n'.code.toByte()
            ) return i
        }
        return -1
    }
}
