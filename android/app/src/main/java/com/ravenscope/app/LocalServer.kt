package com.ravenscope.app

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Minimal loopback HTTP + Server-Sent Events server on 127.0.0.1 matching
 * ravenscope/server.py so ravenscope/web/index.html works unmodified.
 */
class LocalServer(
    private val assets: AssetManager,
    private val engine: SensingEngine,
    private val store: Store,
    preferredPort: Int = 8731
) {
    private val pool = Executors.newCachedThreadPool()
    private val serverSocket: ServerSocket = try {
        ServerSocket(preferredPort, 16, InetAddress.getByName("127.0.0.1"))
    } catch (_: Exception) {
        ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    }
    val port: Int get() = serverSocket.localPort

    @Volatile
    private var running = false
    private var acceptThread: Thread? = null

    fun start() {
        if (running) return
        running = true
        acceptThread = Thread({
            while (running) {
                try {
                    val sock = serverSocket.accept()
                    pool.execute { handleClient(sock) }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }, "ravenscope-http").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket.close()
        } catch (_: Exception) {
        }
        pool.shutdownNow()
    }

    private fun handleClient(sock: Socket) {
        sock.use { s ->
            try {
                s.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val reqLine = reader.readLine() ?: return
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }

                val parts = reqLine.split(" ")
                val rawTarget = if (parts.size >= 2) parts[1] else "/"
                val path = rawTarget.substringBefore("?")
                val out = s.getOutputStream()

                when (path) {
                    "/", "/index.html" -> {
                        val html = assets.open("index.html").use { it.readBytes() }
                        sendBytes(out, 200, "text/html; charset=utf-8", html)
                    }
                    "/api/state" -> {
                        val json = engine.getSnapshot().toString().toByteArray(StandardCharsets.UTF_8)
                        sendBytes(out, 200, "application/json", json)
                    }
                    "/api/history" -> {
                        val json = buildHistoryJson().toByteArray(StandardCharsets.UTF_8)
                        sendBytes(out, 200, "application/json", json)
                    }
                    "/api/stream" -> handleSse(out)
                    else -> sendBytes(
                        out,
                        404,
                        "application/json",
                        """{"error":"not found"}""".toByteArray(StandardCharsets.UTF_8)
                    )
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun sendBytes(out: OutputStream, code: Int, ctype: String, body: ByteArray) {
        val statusText = if (code == 200) "OK" else "Not Found"
        val header = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $ctype\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        out.write(header)
        out.write(body)
        out.flush()
    }

    private fun buildHistoryJson(): String {
        val samplesArr = JSONArray()
        for (row in store.recentSamples(900.0)) {
            samplesArr.put(JSONObject().apply {
                put("ts", row.ts)
                put("energy", row.energy)
                put("state", row.state)
                put("z", row.z)
            })
        }
        val eventsArr = JSONArray()
        for (ev in store.recentEvents(40)) {
            eventsArr.put(JSONObject().apply {
                put("ts", ev.ts)
                put("kind", ev.kind)
                put("detail", ev.detail)
            })
        }
        val occArr = JSONArray().apply {
            store.occupancyByHour(7.0).forEach { put(it) }
        }
        return JSONObject().apply {
            put("samples", samplesArr)
            put("events", eventsArr)
            put("occupancy", occArr)
        }.toString()
    }

    private fun handleSse(out: OutputStream) {
        val header = (
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/event-stream\r\n" +
                "Cache-Control: no-cache\r\n" +
                "Connection: keep-alive\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        out.write(header)
        out.flush()

        val q = LinkedBlockingQueue<Pair<String, String>>(100)
        val listener: (String, JSONObject) -> Unit = { eventName, payload ->
            q.offer(eventName to payload.toString())
        }
        engine.addListener(listener)
        try {
            writeSseEvent(out, "state", engine.getSnapshot().toString())
            while (running) {
                val item = q.poll(10, TimeUnit.SECONDS)
                if (item != null) {
                    writeSseEvent(out, item.first, item.second)
                } else {
                    out.write(": ping\n\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                }
            }
        } catch (_: Exception) {
        } finally {
            engine.removeListener(listener)
        }
    }

    private fun writeSseEvent(out: OutputStream, eventName: String, dataJson: String) {
        val frame = "event: $eventName\ndata: $dataJson\n\n".toByteArray(StandardCharsets.UTF_8)
        out.write(frame)
        out.flush()
    }
}
