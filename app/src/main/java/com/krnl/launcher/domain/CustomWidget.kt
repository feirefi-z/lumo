package com.krnl.launcher.domain

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

object CustomWidgetKeys {
    const val PREFIX = "cw:"
    fun isCustom(key: String): Boolean = key.startsWith(PREFIX) && key.length > PREFIX.length
    fun keyFor(id: String): String = PREFIX + sanitizeId(id)
    fun idOf(key: String): String? = if (isCustom(key)) key.removePrefix(PREFIX) else null

    fun sanitizeId(raw: String): String {
        val cleaned = raw.lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_', '-')
            .take(32)
        return cleaned.ifBlank { "widget_${System.currentTimeMillis().toString(36)}" }
    }
}

data class WidgetLayer(
    val type: String,
    val x: Float = 0f,
    val y: Float = 0f,
    val w: Float = 0f,
    val h: Float = 0f,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val r: Float = 0f,
    val x1: Float = 0f,
    val y1: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val startAngle: Float = -90f,
    val sweepAngle: Float = 360f,
    val sweepExpr: String = "",
    val progressExpr: String = "",
    val fill: String = "",
    val stroke: String = "",
    val strokeWidth: Float = 0.03f,
    val cap: String = "round",
    val alpha: Float = 1f,
    val text: String = "",
    val size: Float = 0.14f,
    val color: String = "#FFFFFF",
    val weight: String = "regular",
    val align: String = "left",
    val maxLines: Int = 2,
    val closed: Boolean = false,
    val points: List<Pair<Float, Float>> = emptyList(),
    val values: List<Float> = emptyList(),
    val seriesVar: String = "",
    val bgColor: String = "",
    val gap: Float = 0.02f
)

data class CustomWidgetSpec(
    val id: String,
    val title: String,
    val size: TileSize = TileSize.MEDIUM,
    val bg: String = "accent",
    val bgGradient: List<String> = emptyList(),
    val bgAngle: Float = 135f,
    val borderColor: String = "",
    val borderWidth: Float = 0f,
    val onTap: String = "",
    val counter: Int = 0,
    val counterMax: Int = 100,
    val toggled: Boolean = false,
    val vars: Map<String, String> = emptyMap(),
    val dataUrl: String = "",
    val dataMap: Map<String, String> = emptyMap(),
    val refreshMins: Int = 0,
    val lastFetchMs: Long = 0L,
    val layers: List<WidgetLayer> = emptyList(),
    val updatedAtMs: Long = 0L
) {
    val tileKey: String get() = CustomWidgetKeys.keyFor(id)

    fun needsClockTick(): Boolean = layers.any { l ->
        l.sweepExpr in setOf("second", "minute", "hour") ||
            l.text.contains("{{time") ||
            l.text.contains("{{hour}}") ||
            l.text.contains("{{minute}}") ||
            l.text.contains("{{second}}")
    }
}

object CustomWidgetCodec {
    const val MAX_WIDGETS = 32
    private const val MAX_LAYERS = 48

    fun parseSingle(raw: String, nowMs: Long = System.currentTimeMillis()): CustomWidgetSpec? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val jsonStr = extractJsonObject(trimmed) ?: return null
        val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return null
        return fromJson(obj, nowMs)
    }

    private fun extractJsonObject(s: String): String? {
        val start = s.indexOf('{')
        val end = s.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return s.substring(start, end + 1)
    }

    fun encodeList(list: List<CustomWidgetSpec>): String {
        val arr = JSONArray()
        for (w in list.take(MAX_WIDGETS)) arr.put(toJson(w))
        return arr.toString()
    }

    fun decodeList(raw: String?): List<CustomWidgetSpec> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<CustomWidgetSpec>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val w = fromJson(obj, 0L) ?: continue
            if (seen.add(w.id)) out.add(w)
        }
        return out.take(MAX_WIDGETS)
    }

    fun toJson(w: CustomWidgetSpec): JSONObject = JSONObject().apply {
        put("id", w.id)
        put("title", w.title)
        put("size", w.size.name.lowercase())
        put("bg", w.bg)
        if (w.bgGradient.isNotEmpty()) put("bgGradient", JSONArray(w.bgGradient))
        put("bgAngle", w.bgAngle.toDouble())
        if (w.borderColor.isNotEmpty()) put("borderColor", w.borderColor)
        if (w.borderWidth > 0f) put("borderWidth", w.borderWidth.toDouble())
        if (w.onTap.isNotEmpty()) put("onTap", w.onTap)
        put("counter", w.counter)
        put("counterMax", w.counterMax)
        put("toggled", w.toggled)
        if (w.vars.isNotEmpty()) {
            val vObj = JSONObject()
            for ((k, v) in w.vars) vObj.put(k, v)
            put("vars", vObj)
        }
        if (w.dataUrl.isNotEmpty()) put("dataUrl", w.dataUrl)
        if (w.dataMap.isNotEmpty()) {
            val mObj = JSONObject()
            for ((k, v) in w.dataMap) mObj.put(k, v)
            put("dataMap", mObj)
        }
        if (w.refreshMins > 0) put("refreshMins", w.refreshMins)
        if (w.lastFetchMs > 0L) put("lastFetchMs", w.lastFetchMs)
        put("updatedAtMs", w.updatedAtMs)
        val arr = JSONArray()
        for (l in w.layers.take(MAX_LAYERS)) arr.put(layerToJson(l))
        put("layers", arr)
    }

    private fun layerToJson(l: WidgetLayer): JSONObject = JSONObject().apply {
        put("type", l.type)
        put("x", l.x.toDouble())
        put("y", l.y.toDouble())
        put("w", l.w.toDouble())
        put("h", l.h.toDouble())
        put("cx", l.cx.toDouble())
        put("cy", l.cy.toDouble())
        put("r", l.r.toDouble())
        put("x1", l.x1.toDouble())
        put("y1", l.y1.toDouble())
        put("x2", l.x2.toDouble())
        put("y2", l.y2.toDouble())
        put("startAngle", l.startAngle.toDouble())
        put("sweepAngle", l.sweepAngle.toDouble())
        if (l.sweepExpr.isNotEmpty()) put("sweepExpr", l.sweepExpr)
        if (l.progressExpr.isNotEmpty()) put("progressExpr", l.progressExpr)
        if (l.fill.isNotEmpty()) put("fill", l.fill)
        if (l.stroke.isNotEmpty()) put("stroke", l.stroke)
        put("strokeWidth", l.strokeWidth.toDouble())
        put("cap", l.cap)
        put("alpha", l.alpha.toDouble())
        if (l.text.isNotEmpty()) put("text", l.text)
        put("size", l.size.toDouble())
        put("color", l.color)
        put("weight", l.weight)
        put("align", l.align)
        put("maxLines", l.maxLines)
        if (l.closed) put("closed", true)
        if (l.points.isNotEmpty()) {
            val pts = JSONArray()
            for ((px, py) in l.points) pts.put(JSONArray().put(px.toDouble()).put(py.toDouble()))
            put("points", pts)
        }
        if (l.values.isNotEmpty()) {
            val vals = JSONArray()
            for (v in l.values) vals.put(v.toDouble())
            put("values", vals)
        }
        if (l.seriesVar.isNotEmpty()) put("seriesVar", l.seriesVar)
        if (l.bgColor.isNotEmpty()) put("bgColor", l.bgColor)
        put("gap", l.gap.toDouble())
    }

    private fun fromJson(o: JSONObject, fallbackNowMs: Long): CustomWidgetSpec? {
        val rawTitle = o.optString("title", "").trim().take(40)
        val rawId = o.optString("id", "").trim().ifBlank { rawTitle }
        if (rawId.isBlank()) return null
        val id = CustomWidgetKeys.sanitizeId(rawId)
        val title = rawTitle.ifBlank { id.replace('_', ' ') }
        val size = when (o.optString("size", "medium").trim().lowercase()) {
            "small", "s" -> TileSize.SMALL
            "wide", "w", "large" -> TileSize.WIDE
            else -> TileSize.MEDIUM
        }
        val bg = o.optString("bg", "accent").trim().ifBlank { "accent" }
        val bgGrad = ArrayList<String>()
        o.optJSONArray("bgGradient")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optString(i, "").trim()
                if (c.isNotEmpty()) bgGrad.add(c)
            }
        }
        val bgAngle = o.optDouble("bgAngle", 135.0).toFloat()
        val borderColor = o.optString("borderColor", "").trim()
        val borderWidth = o.optDouble("borderWidth", 0.0).toFloat().coerceIn(0f, 0.2f)
        val onTap = o.optString("onTap", "").trim().take(240)
        val counter = o.optInt("counter", 0)
        val counterMax = o.optInt("counterMax", 100).coerceAtLeast(1)
        val toggled = o.optBoolean("toggled", false)
        val vars = LinkedHashMap<String, String>()
        o.optJSONObject("vars")?.let { vObj ->
            val keys = vObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                vars[k] = vObj.optString(k, "")
            }
        }
        val dataUrl = o.optString("dataUrl", "").trim().take(512)
        val dataMap = LinkedHashMap<String, String>()
        o.optJSONObject("dataMap")?.let { mObj ->
            val keys = mObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = mObj.optString(k, "").trim()
                if (v.isNotEmpty()) dataMap[k] = v
            }
        }
        val refreshMins = o.optInt("refreshMins", if (dataUrl.isNotEmpty()) 15 else 0).coerceIn(0, 1440)
        val lastFetchMs = o.optLong("lastFetchMs", 0L).coerceAtLeast(0L)
        val layers = ArrayList<WidgetLayer>()
        o.optJSONArray("layers")?.let { arr ->
            val limit = arr.length().coerceAtMost(MAX_LAYERS)
            for (i in 0 until limit) {
                val lo = arr.optJSONObject(i) ?: continue
                layerFromJson(lo)?.let { layers.add(it) }
            }
        }
        val updated = o.optLong("updatedAtMs", fallbackNowMs).let { if (it <= 0L) fallbackNowMs else it }
        return CustomWidgetSpec(
            id = id,
            title = title,
            size = size,
            bg = bg,
            bgGradient = bgGrad,
            bgAngle = bgAngle,
            borderColor = borderColor,
            borderWidth = borderWidth,
            onTap = onTap,
            counter = counter,
            counterMax = counterMax,
            toggled = toggled,
            vars = vars,
            dataUrl = dataUrl,
            dataMap = dataMap,
            refreshMins = refreshMins,
            lastFetchMs = lastFetchMs,
            layers = layers,
            updatedAtMs = updated
        )
    }

    private fun layerFromJson(o: JSONObject): WidgetLayer? {
        val type = o.optString("type", "").trim().lowercase()
        if (type !in setOf("rect", "circle", "arc", "line", "path", "text", "bars")) return null
        val pts = ArrayList<Pair<Float, Float>>()
        o.optJSONArray("points")?.let { arr ->
            for (i in 0 until arr.length().coerceAtMost(64)) {
                val p = arr.optJSONArray(i) ?: continue
                if (p.length() >= 2) pts.add(p.optDouble(0, 0.0).toFloat() to p.optDouble(1, 0.0).toFloat())
            }
        }
        val vals = ArrayList<Float>()
        o.optJSONArray("values")?.let { arr ->
            for (i in 0 until arr.length().coerceAtMost(32)) {
                vals.add(arr.optDouble(i, 0.0).toFloat().coerceIn(0f, 1f))
            }
        }
        return WidgetLayer(
            type = type,
            x = o.optDouble("x", 0.0).toFloat(),
            y = o.optDouble("y", 0.0).toFloat(),
            w = o.optDouble("w", if (type == "text") 0.9 else 0.0).toFloat(),
            h = o.optDouble("h", 0.0).toFloat(),
            cx = o.optDouble("cx", 0.5).toFloat(),
            cy = o.optDouble("cy", 0.5).toFloat(),
            r = o.optDouble("r", 0.0).toFloat(),
            x1 = o.optDouble("x1", 0.0).toFloat(),
            y1 = o.optDouble("y1", 0.0).toFloat(),
            x2 = o.optDouble("x2", 0.0).toFloat(),
            y2 = o.optDouble("y2", 0.0).toFloat(),
            startAngle = o.optDouble("startAngle", -90.0).toFloat(),
            sweepAngle = o.optDouble("sweepAngle", 360.0).toFloat(),
            sweepExpr = o.optString("sweepExpr", "").trim().lowercase(),
            progressExpr = o.optString("progressExpr", "").trim().lowercase(),
            fill = o.optString("fill", "").trim(),
            stroke = o.optString("stroke", "").trim(),
            strokeWidth = o.optDouble("strokeWidth", 0.03).toFloat().coerceIn(0.002f, 0.3f),
            cap = o.optString("cap", "round").trim().lowercase(),
            alpha = o.optDouble("alpha", 1.0).toFloat().coerceIn(0f, 1f),
            text = o.optString("text", ""),
            size = o.optDouble("size", 0.14).toFloat().coerceIn(0.04f, 0.7f),
            color = o.optString("color", "#FFFFFF").trim().ifBlank { "#FFFFFF" },
            weight = o.optString("weight", "regular").trim().lowercase(),
            align = o.optString("align", "left").trim().lowercase(),
            maxLines = o.optInt("maxLines", 2).coerceIn(1, 8),
            closed = o.optBoolean("closed", false),
            points = pts,
            values = vals,
            seriesVar = o.optString("seriesVar", "").trim(),
            bgColor = o.optString("bgColor", "").trim(),
            gap = o.optDouble("gap", 0.02).toFloat().coerceIn(0f, 0.2f)
        )
    }

    fun applyTapAction(w: CustomWidgetSpec): CustomWidgetSpec? {
        val act = w.onTap.trim()
        if (act.isEmpty()) return null
        return when {
            act == "increment" -> w.copy(counter = if (w.counter >= w.counterMax) 0 else w.counter + 1)
            act.startsWith("increment:") -> {
                val step = act.removePrefix("increment:").trim().toIntOrNull() ?: 1
                val next = w.counter + step
                w.copy(counter = if (next > w.counterMax) 0 else next)
            }
            act == "decrement" -> w.copy(counter = (w.counter - 1).coerceAtLeast(0))
            act == "reset" -> w.copy(counter = 0)
            act == "toggle" -> w.copy(toggled = !w.toggled)
            else -> null
        }
    }

    fun daysUntil(isoDate: String, today: LocalDate = LocalDate.now()): Long? {
        val target = runCatching { LocalDate.parse(isoDate.trim()) }.getOrNull() ?: return null
        return ChronoUnit.DAYS.between(today, target).coerceAtLeast(0L)
    }

    fun extractJsonPath(root: Any?, path: String): Any? {
        var cur: Any? = root
        for (seg in path.split('.')) {
            val s = seg.trim()
            if (s.isEmpty()) continue
            cur = when (cur) {
                is JSONObject -> if (cur.has(s) && !cur.isNull(s)) cur.get(s) else return null
                is JSONArray -> {
                    val idx = s.toIntOrNull() ?: return null
                    val actual = if (idx < 0) cur.length() + idx else idx
                    if (actual in 0 until cur.length() && !cur.isNull(actual)) cur.get(actual) else return null
                }
                else -> return null
            }
        }
        return cur
    }

    fun applyFetchedJson(spec: CustomWidgetSpec, jsonBody: String, nowMs: Long = System.currentTimeMillis()): CustomWidgetSpec? {
        val trimmed = jsonBody.trim()
        val root: Any = when {
            trimmed.startsWith("{") -> runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
            else -> return null
        }
        val nextVars = LinkedHashMap(spec.vars)
        val rawNums = HashMap<String, Double>()
        for ((k, expr) in spec.dataMap) {
            if (expr.startsWith("=")) continue
            val v = extractJsonPath(root, expr) ?: continue
            when (v) {
                is JSONArray -> {
                    val nums = ArrayList<Double>(v.length())
                    for (i in 0 until v.length()) {
                        if (!v.isNull(i)) {
                            val d = v.optDouble(i, Double.NaN)
                            if (!d.isNaN() && !d.isInfinite()) nums.add(d)
                        }
                    }
                    if (nums.isNotEmpty()) {
                        val minV = nums.min()
                        val maxV = nums.max()
                        val span = (maxV - minV).takeIf { it > 1e-9 } ?: 1.0
                        val norm = nums.takeLast(32).joinToString(",") { n ->
                            String.format(Locale.US, "%.3f", ((n - minV) / span).coerceIn(0.0, 1.0))
                        }
                        nextVars[k] = norm
                    }
                }
                is Number -> {
                    val d = v.toDouble()
                    rawNums[k] = d
                    nextVars[k] = formatNumber(d)
                }
                else -> {
                    val s = v.toString().trim()
                    s.toDoubleOrNull()?.let { rawNums[k] = it }
                    nextVars[k] = s
                }
            }
        }
        for ((k, expr) in spec.dataMap) {
            if (!expr.startsWith("=")) continue
            val fn = expr.removePrefix("=").trim()
            val open = fn.indexOf('(')
            val close = fn.lastIndexOf(')')
            if (open <= 0 || close <= open) continue
            val op = fn.substring(0, open).trim().lowercase(Locale.ROOT)
            val args = fn.substring(open + 1, close).split(',').map { it.trim() }
            if (args.size != 2) continue
            val a = rawNums[args[0]] ?: nextVars[args[0]]?.toDoubleOrNull() ?: continue
            val b = rawNums[args[1]] ?: nextVars[args[1]]?.toDoubleOrNull() ?: continue
            when (op) {
                "pct" -> if (kotlin.math.abs(b) > 1e-9) {
                    val p = ((a - b) / b) * 100.0
                    val sign = if (p >= 0.0) "+" else ""
                    nextVars[k] = String.format(Locale.US, "%s%.2f%%", sign, p)
                }
                "diff" -> {
                    val d = a - b
                    val sign = if (d >= 0.0) "+" else ""
                    nextVars[k] = "$sign${formatNumber(d)}"
                }
            }
        }
        return spec.copy(vars = nextVars, lastFetchMs = nowMs)
    }

    private fun formatNumber(d: Double): String {
        val abs = kotlin.math.abs(d)
        return when {
            abs == kotlin.math.floor(abs) && abs < 1_000_000.0 -> d.toLong().toString()
            abs >= 100.0 -> String.format(Locale.US, "%.2f", d)
            abs >= 1.0 -> String.format(Locale.US, "%.2f", d)
            else -> String.format(Locale.US, "%.4f", d)
        }
    }

    fun parseSeries(raw: String?): List<Float> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',').mapNotNull { it.trim().toFloatOrNull()?.coerceIn(0f, 1f) }
    }

    private val tokenRegex = Regex("\\{\\{([^}]+)\\}\\}")

    fun resolveTokens(
        raw: String,
        spec: CustomWidgetSpec,
        now: LocalDateTime = LocalDateTime.now(),
        batPct: Int = 100,
        charging: Boolean = false
    ): String {
        if (!raw.contains("{{")) return raw
        val today = now.toLocalDate()
        return tokenRegex.replace(raw) { m ->
            val key = m.groupValues[1].trim()
            when {
                key == "time" -> {
                    val h12 = now.hour % 12
                    val hr = if (h12 == 0) 12 else h12
                    String.format(Locale.US, "%d:%02d", hr, now.minute)
                }
                key == "time24" -> String.format(Locale.US, "%02d:%02d", now.hour, now.minute)
                key == "ampm" -> if (now.hour < 12) "AM" else "PM"
                key == "hour" -> String.format(Locale.US, "%02d", now.hour)
                key == "minute" -> String.format(Locale.US, "%02d", now.minute)
                key == "second" -> String.format(Locale.US, "%02d", now.second)
                key == "date" -> "${now.dayOfMonth} ${now.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())}"
                key == "day" -> now.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
                key == "dayShort" -> now.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                key == "dayNum" -> now.dayOfMonth.toString()
                key == "month" -> now.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
                key == "monthShort" -> now.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())
                key == "year" -> now.year.toString()
                key == "battery" -> "$batPct%"
                key == "batteryNum" -> batPct.toString()
                key == "charging" -> if (charging) "⚡" else ""
                key == "counter" -> spec.counter.toString()
                key == "counterMax" -> spec.counterMax.toString()
                key == "counterPct" -> "${((spec.counter * 100f) / spec.counterMax.coerceAtLeast(1)).toInt().coerceIn(0, 100)}%"
                key.startsWith("countdown:") -> {
                    val d = daysUntil(key.removePrefix("countdown:"), today)
                    d?.toString() ?: "0"
                }
                key.startsWith("toggle:") -> {
                    val parts = key.removePrefix("toggle:").split(':', limit = 2)
                    if (spec.toggled) parts.getOrElse(0) { "ON" } else parts.getOrElse(1) { "OFF" }
                }
                key.startsWith("var:") -> spec.vars[key.removePrefix("var:")] ?: ""
                else -> m.value
            }
        }
    }
}
