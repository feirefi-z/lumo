package com.krnl.launcher.data.repository

import android.os.Handler
import android.os.Looper
import com.krnl.launcher.domain.CustomWidgetCodec
import com.krnl.launcher.domain.CustomWidgetSpec
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

object CustomWidgetRefresher {

    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "lumo-widget-net").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    fun refreshDue(store: CustomWidgetStore, pinnedKeys: Set<String>) {
        val now = System.currentTimeMillis()
        for (w in store.list()) {
            if (w.tileKey !in pinnedKeys) continue
            if (w.dataUrl.isEmpty() || w.dataMap.isEmpty()) continue
            val intervalMs = if (w.refreshMins > 0) w.refreshMins * 60_000L else continue
            if (w.lastFetchMs == 0L || now - w.lastFetchMs >= intervalMs) {
                refreshNow(store, w.id)
            }
        }
    }

    fun refreshNow(store: CustomWidgetStore, id: String, onDone: ((Boolean) -> Unit)? = null) {
        val spec = store.get(id)
        if (spec == null || !spec.dataUrl.startsWith("https://", ignoreCase = true) || spec.dataMap.isEmpty()) {
            if (onDone != null) main.post { onDone(false) }
            return
        }
        if (!inFlight.add(id)) {
            if (onDone != null) main.post { onDone(false) }
            return
        }
        pool.execute {
            val ok = try {
                val body = fetchHttps(spec.dataUrl)
                val latest = store.get(id)
                val updated = if (body != null && latest != null) {
                    CustomWidgetCodec.applyFetchedJson(latest, body)
                } else {
                    null
                }
                if (updated != null) {
                    main.post { store.updateFetched(updated) }
                    true
                } else {
                    false
                }
            } catch (_: Throwable) {
                false
            } finally {
                inFlight.remove(id)
            }
            if (onDone != null) main.post { onDone(ok) }
        }
    }

    private fun fetchHttps(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as? HttpURLConnection) ?: return null
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android 15; Mobile) Lumo/1.0")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) return null
            val inp = conn.inputStream ?: return null
            val out = ByteArrayOutputStream(4096)
            val buf = ByteArray(4096)
            var total = 0
            while (total < 262_144) {
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toString("UTF-8")
        } finally {
            conn.disconnect()
        }
    }
}
