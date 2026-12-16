package com.krnl.launcher.ai

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal class LocalBridgeServer(
    private val tokenProvider: () -> String,
    private val onCmd: (cmd: String, args: List<String>, who: String, chat: String) -> Pair<Boolean, String>,
    private val onEvent: (chat: String, kind: String, body: String) -> Unit
) {
    private val workers: ExecutorService = Executors.newCachedThreadPool()
    @Volatile private var server: ServerSocket? = null
    @Volatile var port: Int = 0
        private set

    @Synchronized
    fun ensureStarted(): Int {
        val existing = server
        if (existing != null && !existing.isClosed && port > 0) return port
        return runCatching {
            val ss = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
            server = ss
            port = ss.localPort
            Thread { acceptLoop(ss) }.apply { isDaemon = true; name = "lumo-bridge" }.start()
            port
        }.getOrDefault(0)
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = try { ss.accept() } catch (_: Throwable) { break }
            workers.execute { handle(sock) }
        }
    }

    private fun handle(sock: Socket) {
        sock.use { s ->
            s.soTimeout = 180_000
            val inp = BufferedInputStream(s.getInputStream())
            val reqLine = readLine(inp) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val path = parts[1]
            val headers = HashMap<String, String>(12)
            while (true) {
                val line = readLine(inp) ?: return
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }
            val given = headers["x-lumo-token"].orEmpty()
            val expected = tokenProvider()
            if (given.isEmpty() || !MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())) {
                writeResponse(s, 403, "forbidden")
                return
            }
            val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 2_000_000) ?: 0
            val bodyBytes = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = inp.read(bodyBytes, off, len - off)
                if (n < 0) break
                off += n
            }
            val body = String(bodyBytes, 0, off, Charsets.UTF_8)
            when (path) {
                "/ev" -> {
                    val chat = headers["x-lumo-chat"].orEmpty()
                    val kind = headers["x-lumo-kind"].orEmpty()
                    onEvent(chat, kind, body)
                    writeResponse(s, 204, "")
                }
                "/cmd" -> {
                    val cmd = headers["x-lumo-cmd"].orEmpty().trim().lowercase()
                    val who = headers["x-lumo-who"].orEmpty().ifBlank { "an agent" }.take(24)
                    val args = if (body.isEmpty()) emptyList() else body.split('\u001f').dropLastWhile { it.isEmpty() }
                    val chat = headers["x-lumo-chat"].orEmpty().take(96)
                    val (ok, text) = onCmd(cmd, args, who, chat)
                    writeResponse(s, if (ok) 200 else 422, text)
                }
                else -> writeResponse(s, 404, "not found")
            }
        }
    }

    private fun readLine(inp: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream(128)
        while (true) {
            val b = inp.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 16_384) return null
        }
        return buf.toString("UTF-8")
    }

    private fun writeResponse(sock: Socket, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val status = when (code) {
            200 -> "200 OK"
            204 -> "204 No Content"
            403 -> "403 Forbidden"
            422 -> "422 Unprocessable"
            else -> "404 Not Found"
        }
        val head = "HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        val out = sock.getOutputStream()
        out.write(head.toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }
}
