package com.krnl.launcher

import com.krnl.launcher.ai.LocalBridgeServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

class LocalBridgeServerTest {

    @Test
    fun bridgeHandlesAuthCmdAndEventsFast() {
        val events = CopyOnWriteArrayList<Triple<String, String, String>>()
        val srv = LocalBridgeServer(
            tokenProvider = { "secret-tok" },
            onCmd = { cmd, args, who, chat ->
                if (cmd == "fail") false to "bad arg"
                else true to "$who:$chat:$cmd:${args.joinToString("|")}"
            },
            onEvent = { c, k, b -> events += Triple(c, k, b) }
        )
        val port = srv.ensureStarted()
        assertTrue(port > 0)

        fun post(path: String, token: String, headers: Map<String, String>, body: String): Pair<Int, String> {
            val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 2_000
            conn.readTimeout = 2_000
            conn.setRequestProperty("X-Lumo-Token", token)
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()
            return code to text
        }

        val (badCode, _) = post("/cmd", "wrong", mapOf("X-Lumo-Cmd" to "screen"), "")
        assertEquals(403, badCode)

        val (okCode, okBody) = post(
            "/cmd",
            "secret-tok",
            mapOf("X-Lumo-Cmd" to "do", "X-Lumo-Who" to "claude", "X-Lumo-Chat" to "t_9"),
            "open youtube\u001ftap-text Search\u001f"
        )
        assertEquals(200, okCode)
        assertEquals("claude:t_9:do:open youtube|tap-text Search", okBody)

        val (errCode, errBody) = post("/cmd", "secret-tok", mapOf("X-Lumo-Cmd" to "fail"), "")
        assertEquals(422, errCode)
        assertEquals("bad arg", errBody)

        val (evCode, _) = post(
            "/ev",
            "secret-tok",
            mapOf("X-Lumo-Chat" to "t_1", "X-Lumo-Kind" to "delta"),
            "hello world"
        )
        assertEquals(204, evCode)
        assertEquals(listOf(Triple("t_1", "delta", "hello world")), events)
    }
}
