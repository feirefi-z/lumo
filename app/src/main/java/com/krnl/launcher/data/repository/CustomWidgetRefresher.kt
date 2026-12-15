package com.krnl.launcher.data.repository

import android.os.Handler
import android.os.Looper
import com.krnl.launcher.domain.CustomWidgetRuntime
import com.krnl.launcher.domain.WidgetEnv
import com.krnl.launcher.domain.WidgetFetch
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
            for (f in CustomWidgetRuntime.dueFetches(w, now)) refreshOne(store, w.id, f, null)
        }
    }

    fun refreshNow(store: CustomWidgetStore, id: String, name: String? = null, onDone: ((Boolean) -> Unit)? = null) {
        val spec = store.get(id)
        val targets = spec?.fetch?.filter { name.isNullOrBlank() || it.name == name }.orEmpty()
        if (targets.isEmpty()) {
            if (onDone != null) main.post { onDone(false) }
            return
        }
        var pending = targets.size
        var anyOk = false
        for (f in targets) {
            refreshOne(store, id, f) { ok ->
                anyOk = anyOk || ok
                pending--
                if (pending == 0) onDone?.invoke(anyOk)
            }
        }
    }

    private fun refreshOne(store: CustomWidgetStore, id: String, f: WidgetFetch, onDone: ((Boolean) -> Unit)?) {
        val spec = store.get(id)
        val url = spec?.let { CustomWidgetRuntime.resolveUrl(it, f, WidgetEnv()) }
        val key = "$id/${f.name}/$url"
        if (spec == null || url == null || !inFlight.add(key)) {
            if (spec != null && url == null) {
                store.put(spec.copy(error = "fetch '${f.name}': url must resolve to https://", fetchedAt = spec.fetchedAt + (f.name to System.currentTimeMillis()), rev = spec.rev + 1))
            }
            if (onDone != null) main.post { onDone(false) }
            return
        }
        pool.execute {
            val result = runCatching { fetchHttps(url, f.headers) }
            main.post {
                inFlight.remove(key)
                val latest = store.get(id)
                val env = WidgetEnv()
                val ok = if (latest == null || CustomWidgetRuntime.resolveUrl(latest, f, env) != url) {
                    false
                } else {
                    val body = result.getOrNull()
                    if (body?.first in 200..299 && body?.second != null) {
                        store.put(CustomWidgetRuntime.applyFetch(latest, f, body!!.second!!, env).spec)
                        true
                    } else {
                        val why = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName } ?: "HTTP ${body?.first}"
                        store.put(latest.copy(error = "fetch '${f.name}' failed: $why", fetchedAt = latest.fetchedAt + (f.name to env.nowMs), rev = latest.rev + 1))
                        false
                    }
                }
                onDone?.invoke(ok)
            }
        }
    }

    private fun fetchHttps(urlStr: String, headers: Map<String, String>): Pair<Int, String?> {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile) Lumo/1.0")
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val code = conn.responseCode
            if (code !in 200..299) return code to null
            val inp = conn.inputStream ?: return code to null
            val out = ByteArrayOutputStream(8192)
            val buf = ByteArray(8192)
            var total = 0
            while (total < 524_288) {
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
            code to out.toString("UTF-8")
        } finally {
            conn.disconnect()
        }
    }
}
