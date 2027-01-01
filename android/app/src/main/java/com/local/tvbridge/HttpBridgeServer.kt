package com.local.tvbridge

import android.content.Context
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class HttpBridgeServer(
    private val context: Context,
    private val store: CommandStore,
    private val executor: ActionExecutor
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val startedAt = System.currentTimeMillis()

    fun start(port: Int) {
        if (running.getAndSet(true)) return
        pool.execute {
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                while (running.get()) {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                // Socket closed on stop()
            } finally {
                running.set(false)
            }
        }
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()

            val headerBytes = readUntilHeadersEnd(input) ?: return
            val headerText = String(headerBytes, Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return

            val reqParts = lines[0].split(" ")
            if (reqParts.size < 2) return
            val method = reqParts[0].uppercase()
            val fullTarget = reqParts[1]

            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] =
                        lines[i].substring(idx + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyBytes = if (contentLength > 0 && contentLength < 1024 * 512) {
                readExact(input, contentLength)
            } else ByteArray(0)
            val body = String(bodyBytes, Charsets.UTF_8)

            val qIdx = fullTarget.indexOf('?')
            val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val query = if (qIdx >= 0) parseQuery(fullTarget.substring(qIdx + 1)) else emptyMap()

            if (method == "OPTIONS") {
                sendResponse(output, 204, "text/plain", ByteArray(0))
                return
            }

            // Auth check (skip for Web UI root page and /api/status)
            val requiredToken = store.token
            val isPublic = path == "/" || path == "/index.html"
            if (requiredToken.isNotEmpty() && !isPublic) {
                val supplied = query["token"]
                    ?: headers["x-token"]
                    ?: headers["authorization"]?.removePrefix("Bearer ")?.trim()
                if (supplied != requiredToken) {
                    sendJson(output, 401, JSONObject().put("ok", false).put("error", "Invalid token"))
                    return
                }
            }

            route(method, path, query, body, output)
        }
    }

    private fun route(
        method: String,
        path: String,
        query: Map<String, String>,
        body: String,
        output: OutputStream
    ) {
        try {
            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    val html = context.assets.open("index.html").use { it.readBytes() }
                    sendResponse(output, 200, "text/html; charset=utf-8", html)
                }

                method == "GET" && path == "/api/status" -> {
                    val obj = JSONObject()
                        .put("ok", true)
                        .put("ip", getLocalIpAddress())
                        .put("port", store.port)
                        .put("hasToken", store.token.isNotEmpty())
                        .put("overlayGranted", Settings.canDrawOverlays(context))
                        .put("uptimeSec", (System.currentTimeMillis() - startedAt) / 1000)
                    sendJson(output, 200, obj)
                }

                method == "GET" && path == "/api/apps" -> {
                    sendJson(output, 200, JSONObject().put("ok", true).put("apps", executor.listInstalledApps()))
                }

                method == "GET" && path == "/api/commands" -> {
                    val arr = JSONArray()
                    store.getCommands().forEach { arr.put(it.toJson()) }
                    sendJson(output, 200, JSONObject().put("ok", true).put("commands", arr))
                }

                method == "POST" && path == "/api/commands" -> {
                    val json = JSONObject(body)
                    val cmd = BridgeCommand.fromJson(json)
                    val updated = store.upsertCommand(cmd)
                    val arr = JSONArray().apply { updated.forEach { put(it.toJson()) } }
                    sendJson(output, 200, JSONObject().put("ok", true).put("commands", arr))
                }

                method == "DELETE" && path.startsWith("/api/commands/") -> {
                    val slug = path.removePrefix("/api/commands/").trim()
                    val updated = store.deleteCommand(slug)
                    val arr = JSONArray().apply { updated.forEach { put(it.toJson()) } }
                    sendJson(output, 200, JSONObject().put("ok", true).put("commands", arr))
                }

                method == "POST" && path == "/api/settings" -> {
                    val json = JSONObject(body)
                    if (json.has("token")) store.token = json.optString("token", "")
                    sendJson(output, 200, JSONObject().put("ok", true).put("hasToken", store.token.isNotEmpty()))
                }

                path.startsWith("/run/") -> {
                    val slug = path.removePrefix("/run/").trim()
                    val cmd = store.findBySlug(slug)
                    if (cmd == null) {
                        sendJson(output, 404, JSONObject().put("ok", false).put("error", "Команда не найдена: $slug"))
                    } else {
                        val (ok, msg) = executor.execute(cmd)
                        sendJson(output, if (ok) 200 else 500, JSONObject().put("ok", ok).put("message", msg))
                    }
                }

                path == "/launch" -> {
                    val pkg = query["pkg"].orEmpty()
                    val (ok, msg) = executor.launchPackage(pkg)
                    sendJson(output, if (ok) 200 else 400, JSONObject().put("ok", ok).put("message", msg))
                }

                path == "/media" -> {
                    val key = query["key"] ?: "play_pause"
                    val (ok, msg) = executor.sendMediaKey(key)
                    sendJson(output, if (ok) 200 else 400, JSONObject().put("ok", ok).put("message", msg))
                }

                path == "/volume" -> {
                    val action = query["action"] ?: "mute"
                    val level = query["level"]?.toIntOrNull()
                    val (ok, msg) = executor.handleVolume(action, level)
                    sendJson(output, if (ok) 200 else 400, JSONObject().put("ok", ok).put("message", msg))
                }

                path == "/home" -> {
                    val (ok, msg) = executor.goHome()
                    sendJson(output, 200, JSONObject().put("ok", ok).put("message", msg))
                }

                else -> {
                    sendJson(output, 404, JSONObject().put("ok", false).put("error", "Not found: $path"))
                }
            }
        } catch (e: Exception) {
            sendJson(output, 500, JSONObject().put("ok", false).put("error", e.message ?: "Internal error"))
        }
    }

    private fun sendJson(out: OutputStream, code: Int, json: JSONObject) {
        sendResponse(out, code, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendResponse(out: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val statusText = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            else -> "Internal Server Error"
        }
        val header = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, X-Token, Authorization\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun readUntilHeadersEnd(input: BufferedInputStream): ByteArray? {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (buf.size() < 32768) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return buf.toByteArray()
                else -> 0
            }
        }
        return null
    }

    private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(out, read, length - read)
            if (n <= 0) break
            read += n
        }
        return out
    }

    private fun parseQuery(qs: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        qs.split("&").forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    companion object {
        fun getLocalIpAddress(): String {
            return try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            return addr.hostAddress ?: continue
                        }
                    }
                }
                "127.0.0.1"
            } catch (_: Exception) {
                "127.0.0.1"
            }
        }
    }
}
