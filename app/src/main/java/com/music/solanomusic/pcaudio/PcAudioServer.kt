// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.pcaudio

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A tiny web server, JDK sockets only, that hands the captured PCM to the PC:
 *
 *  - `/`           a player page (assets/pcaudio/index.html) for any browser
 *  - `/ws`         the same audio over a WebSocket, which that page listens to
 *  - `/stream.wav` an endless WAV, for VLC, mpv, ffplay and the like
 *
 * Every route needs `?k=<token>`. Each listener has its own short queue and,
 * when it falls behind, loses the *oldest* audio, so a slow PC never builds up
 * delay and never holds the capture thread.
 */
class PcAudioServer(
    private val context: Context,
    private val token: String,
    private val sampleRate: Int,
    private val channels: Int,
) {
    /** Called, on a worker thread, whenever the number of connected PCs changes. */
    @Volatile
    var onClientsChanged: ((Int) -> Unit)? = null

    var port: Int = 0
        private set

    val clientCount: Int get() = clients.size

    private class Client(val socket: Socket) {
        val queue = ArrayBlockingQueue<ByteArray>(QUEUE_CHUNKS)

        @Volatile
        var dead = false

        fun offer(chunk: ByteArray) {
            if (!queue.offer(chunk)) {
                queue.poll()
                queue.offer(chunk)
            }
        }
    }

    private class Request(val path: String, val query: Map<String, String>, val headers: Map<String, String>)

    private val clients = CopyOnWriteArraySet<Client>()
    private val pool = Executors.newCachedThreadPool()

    @Volatile
    private var closed = false
    private var server: ServerSocket? = null

    /** Binds the first free port from [preferred] upwards and starts accepting. Returns the port. */
    fun start(preferred: Int): Int {
        var bound: ServerSocket? = null
        for (candidate in preferred..preferred + 10) {
            try {
                val socket = ServerSocket()
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(candidate))
                bound = socket
                break
            } catch (_: IOException) {
                // try the next port
            }
        }
        val socket = bound ?: ServerSocket(0)
        server = socket
        port = socket.localPort
        pool.execute { acceptLoop(socket) }
        return port
    }

    /** Offers one chunk of 16-bit little-endian interleaved PCM to every listener. */
    fun publish(chunk: ByteArray) {
        for (client in clients) client.offer(chunk)
    }

    fun close() {
        closed = true
        try {
            server?.close()
        } catch (_: IOException) {
        }
        for (client in clients) {
            client.dead = true
            try {
                client.socket.close()
            } catch (_: IOException) {
            }
        }
        pool.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                break
            }
            try {
                pool.execute { handle(client) }
            } catch (_: Exception) {
                try {
                    client.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    private fun handle(socket: Socket) {
        var client: Client? = null
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val out = socket.getOutputStream()
            val request = readRequest(input) ?: return

            val given = request.query["k"] ?: ""
            if (!MessageDigest.isEqual(given.toByteArray(), token.toByteArray())) {
                respond(out, 403, "text/plain; charset=utf-8", "Forbidden".toByteArray())
                return
            }
            when (request.path) {
                "/", "/index.html" -> {
                    val page = context.assets.open("pcaudio/index.html").use { it.readBytes() }
                    respond(out, 200, "text/html; charset=utf-8", page)
                }
                "/state" -> {
                    // The PC app polls this for the volume set on the phone.
                    val volume = Math.round(PcAudioState.pcVolume.value * 100)
                    respond(out, 200, "application/json", """{"volume":$volume}""".toByteArray())
                }
                "/ws" -> {
                    val key = request.headers["sec-websocket-key"]
                    if (key == null) {
                        respond(out, 400, "text/plain; charset=utf-8", "Bad Request".toByteArray())
                        return
                    }
                    client = Client(socket)
                    serveWebSocket(client, input, out, key)
                }
                "/stream.wav" -> {
                    client = Client(socket)
                    serveWav(client, out)
                }
                else -> respond(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
            }
        } catch (_: IOException) {
            // The PC went away; nothing to report.
        } catch (e: Exception) {
            Log.w(TAG, "connection failed", e)
        } finally {
            if (client != null) {
                client.dead = true
                if (clients.remove(client)) onClientsChanged?.invoke(clients.size)
            }
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun register(client: Client) {
        clients.add(client)
        onClientsChanged?.invoke(clients.size)
    }

    private fun serveWebSocket(client: Client, input: BufferedInputStream, out: OutputStream, key: String) {
        val digest = MessageDigest.getInstance("SHA-1").digest((key + WS_GUID).toByteArray())
        val accept = Base64.getEncoder().encodeToString(digest)
        val head = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        out.write(head.toByteArray())
        out.flush()

        client.socket.soTimeout = 0
        writeFrame(out, OP_TEXT, """{"rate":$sampleRate,"channels":$channels}""".toByteArray())
        register(client)

        // The browser only ever sends a close frame; reading is how a closed tab is noticed.
        val reader = Thread({
            try {
                val buffer = ByteArray(256)
                while (!client.dead) {
                    val n = input.read(buffer)
                    if (n < 0 || (n > 0 && (buffer[0].toInt() and 0x0F) == OP_CLOSE)) break
                }
            } catch (_: IOException) {
            }
            client.dead = true
        }, "pcaudio-ws-read")
        reader.isDaemon = true
        reader.start()

        while (!client.dead && !closed) {
            val chunk = client.queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
            writeFrame(out, OP_BINARY, chunk)
        }
    }

    private fun serveWav(client: Client, out: OutputStream) {
        client.socket.soTimeout = 0
        val head = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: audio/wav\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(wavHeader())
        out.flush()
        register(client)
        while (!client.dead && !closed) {
            val chunk = client.queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
            out.write(chunk)
            out.flush()
        }
    }

    /** A WAV header with the "length unknown" size every streaming player accepts. */
    private fun wavHeader(): ByteArray {
        val bytesPerFrame = channels * 2
        val buffer = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(-1).put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
        buffer.putInt(sampleRate).putInt(sampleRate * bytesPerFrame)
        buffer.putShort(bytesPerFrame.toShort()).putShort(16)
        buffer.put("data".toByteArray()).putInt(-1)
        return buffer.array()
    }

    private fun writeFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val length = payload.size
        val header = ByteBuffer.allocate(10)
        header.put((0x80 or opcode).toByte())
        when {
            length < 126 -> header.put(length.toByte())
            length < 65_536 -> header.put(126.toByte()).putShort(length.toShort())
            else -> header.put(127.toByte()).putLong(length.toLong())
        }
        out.write(header.array(), 0, header.position())
        out.write(payload)
        out.flush()
    }

    private fun respond(out: OutputStream, status: Int, type: String, body: ByteArray) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            else -> "Not Found"
        }
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray())
        out.write(body)
        out.flush()
    }

    private fun readRequest(input: BufferedInputStream): Request? {
        val raw = ByteArrayOutputStream()
        var matched = 0
        while (raw.size() < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            raw.write(b)
            matched = if (b == TERMINATOR[matched].toInt()) matched + 1 else if (b == '\r'.code) 1 else 0
            if (matched == TERMINATOR.size) break
        }
        if (matched != TERMINATOR.size) return null

        val lines = raw.toString("ISO-8859-1").split("\r\n")
        val requestLine = lines.firstOrNull()?.split(" ") ?: return null
        if (requestLine.size < 2 || requestLine[0] != "GET") return null

        val target = requestLine[1]
        val path = target.substringBefore('?')
        val query = HashMap<String, String>()
        if (target.contains('?')) {
            for (pair in target.substringAfter('?').split('&')) {
                if (pair.isEmpty()) continue
                val name = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                query[name] = value
            }
        }
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        return Request(path, query, headers)
    }

    private companion object {
        const val TAG = "SolanoMusicPcAudio"
        const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        const val OP_TEXT = 0x1
        const val OP_BINARY = 0x2
        const val OP_CLOSE = 0x8
        const val MAX_HEAD = 8192

        /** About 2 s of audio at 40 ms a chunk: past that, the oldest is dropped. */
        const val QUEUE_CHUNKS = 50
        val TERMINATOR = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
    }
}
