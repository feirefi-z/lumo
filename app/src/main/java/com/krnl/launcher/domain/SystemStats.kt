package com.krnl.launcher.domain

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import java.io.File

object SystemStats {

    private const val TTL_MS = 2_000L

    @Volatile private var appContext: Context? = null
    @Volatile private var cached: Map<String, Any?> = emptyMap()
    @Volatile private var cachedAt = 0L
    private var zones: Zones? = null

    private class Zones(val cpu: List<File>, val gpu: List<File>, val skin: List<File>)

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    @Synchronized
    fun snapshot(): Map<String, Any?> {
        val now = SystemClock.elapsedRealtime()
        if (cachedAt > 0L && now - cachedAt < TTL_MS) return cached
        val next = runCatching { read(now) }.getOrElse { cached }
        cached = next
        cachedAt = now
        return next
    }

    private fun read(uptimeMs: Long): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val mem = meminfo()
        val total = mem["MemTotal"]
        val avail = mem["MemAvailable"]
        if (total != null && avail != null && total > 0) {
            out["ramTotal"] = total.toDouble()
            out["ramUsed"] = (total - avail).toDouble()
            out["ramFree"] = avail.toDouble()
            out["ramPct"] = (total - avail) * 100.0 / total
        }
        val swapTotal = mem["SwapTotal"]
        val swapFree = mem["SwapFree"]
        if (swapTotal != null && swapFree != null) {
            out["swapTotal"] = swapTotal.toDouble()
            out["swapUsed"] = (swapTotal - swapFree).toDouble()
            out["swapPct"] = if (swapTotal > 0) (swapTotal - swapFree) * 100.0 / swapTotal else 0.0
        }
        runCatching {
            val fs = StatFs(Environment.getDataDirectory().path)
            val t = fs.totalBytes
            val a = fs.availableBytes
            if (t > 0) {
                out["storageTotal"] = t.toDouble()
                out["storageUsed"] = (t - a).toDouble()
                out["storageFree"] = a.toDouble()
                out["storagePct"] = (t - a) * 100.0 / t
            }
        }
        out["uptime"] = uptimeMs.toDouble()

        val cores = ArrayList<Map<String, Any?>>()
        val cpuCount = Runtime.getRuntime().availableProcessors()
        for (i in 0 until cpuCount) {
            val dir = "/sys/devices/system/cpu/cpu$i/cpufreq"
            val cur = readLong("$dir/scaling_cur_freq") ?: continue
            val max = readLong("$dir/cpuinfo_max_freq") ?: continue
            if (max <= 0) continue
            cores.add(mapOf("mhz" to cur / 1000.0, "maxMhz" to max / 1000.0, "pct" to (cur * 100.0 / max).coerceIn(0.0, 100.0)))
        }
        out["cpuCount"] = cpuCount.toDouble()
        if (cores.isNotEmpty()) {
            out["cores"] = cores
            out["cpuFreqPct"] = cores.sumOf { it["pct"] as Double } / cores.size
        }
        readText("/proc/loadavg")?.trim()?.split(Regex("\\s+"))?.let { p ->
            p.getOrNull(0)?.toDoubleOrNull()?.let { out["load1"] = it }
            p.getOrNull(1)?.toDoubleOrNull()?.let { out["load5"] = it }
            p.getOrNull(2)?.toDoubleOrNull()?.let { out["load15"] = it }
        }

        val z = zones ?: scanZones().also { zones = it }
        maxTemp(z.cpu)?.let { out["cpuTemp"] = it }
        maxTemp(z.gpu)?.let { out["gpuTemp"] = it }
        maxTemp(z.skin)?.let { out["skinTemp"] = it }
        battery()?.let { (temp, volt) ->
            if (temp != null) out["batteryTemp"] = temp
            if (volt != null) out["batteryVolt"] = volt
        }
        return out
    }

    private fun meminfo(): Map<String, Long> {
        val text = readText("/proc/meminfo") ?: return emptyMap()
        val out = HashMap<String, Long>()
        for (line in text.lineSequence()) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon)
            if (key != "MemTotal" && key != "MemAvailable" && key != "SwapTotal" && key != "SwapFree") continue
            val kb = line.substring(colon + 1).trim().split(' ').firstOrNull()?.toLongOrNull() ?: continue
            out[key] = kb * 1024L
        }
        return out
    }

    private fun scanZones(): Zones {
        val cpu = ArrayList<File>()
        val gpu = ArrayList<File>()
        val skin = ArrayList<File>()
        val dirs = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty()
        for (d in dirs) {
            val type = readText(File(d, "type").path)?.trim()?.lowercase() ?: continue
            val temp = File(d, "temp")
            if (tempOf(temp) == null) continue
            when {
                type.startsWith("cpu") || type.startsWith("cpuss") || type.contains("tsens_tz_sensor") -> cpu.add(temp)
                type.startsWith("gpu") -> gpu.add(temp)
                type.contains("skin") || type == "quiet-therm-usr" -> skin.add(temp)
            }
        }
        return Zones(cpu, gpu, skin)
    }

    private fun maxTemp(files: List<File>): Double? {
        var best: Double? = null
        for (f in files) {
            val t = tempOf(f) ?: continue
            if (best == null || t > best) best = t
        }
        return best
    }

    private fun tempOf(f: File): Double? {
        val raw = runCatching { f.readText().trim().toDouble() }.getOrNull() ?: return null
        val c = if (raw > 1000 || raw < -1000) raw / 1000.0 else raw
        return if (c in 1.0..150.0) c else null
    }

    private fun battery(): Pair<Double?, Double?>? {
        val ctx = appContext ?: return null
        val intent = runCatching { ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull() ?: return null
        val t = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val v = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Int.MIN_VALUE)
        return (if (t != Int.MIN_VALUE) t / 10.0 else null) to (if (v != Int.MIN_VALUE && v > 0) v / 1000.0 else null)
    }

    private fun readText(path: String): String? = runCatching { File(path).readText() }.getOrNull()

    private fun readLong(path: String): Long? = readText(path)?.trim()?.toLongOrNull()
}
