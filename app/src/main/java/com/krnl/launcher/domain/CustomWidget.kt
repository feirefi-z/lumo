package com.krnl.launcher.domain

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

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

data class WidgetLayer(val type: String, val props: Map<String, Any?> = emptyMap()) {
    val tap: List<String> get() = CustomWidgetCodec.actionList(props["tap"])
}

data class WidgetFetch(
    val name: String,
    val url: String,
    val every: Int = 15,
    val then: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap()
)

data class CustomWidgetSpec(
    val id: String,
    val title: String,
    val size: TileSize = TileSize.MEDIUM,
    val bg: Any? = "accent",
    val bgGradient: List<Any?> = emptyList(),
    val bgAngle: Any? = 135.0,
    val border: Any? = "",
    val borderWidth: Double = 0.0,
    val init: Map<String, Any?> = emptyMap(),
    val state: Map<String, Any?> = init,
    val on: Map<String, List<String>> = emptyMap(),
    val tick: Int = 0,
    val fetch: List<WidgetFetch> = emptyList(),
    val layers: List<WidgetLayer> = emptyList(),
    val fetchedAt: Map<String, Long> = emptyMap(),
    val error: String = "",
    val rev: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    val tileKey: String get() = CustomWidgetKeys.keyFor(id)

    val clockSeconds: Int by lazy { CustomWidgetRuntime.clockGranularity(this) }

    fun needsClockTick(): Boolean = clockSeconds == 1

    fun stamp(): Long = (id.hashCode().toLong() * 31L + rev) * 31L + updatedAtMs
}

object CustomWidgetCodec {
    const val MAX_WIDGETS = 32
    private const val MAX_LAYERS = 64
    const val MAX_STATE_CHARS = 48_000

    private val LEGACY_TOP = setOf("counter", "counterMax", "toggled", "vars", "onTap", "dataUrl", "dataMap", "dataSources", "refreshMins")
    private val LEGACY_LAYER = setOf("sweepExpr", "progressExpr", "seriesVar")
    val LAYER_TYPES = setOf("rect", "circle", "arc", "line", "path", "bars", "text", "glyph")

    fun parseSingle(raw: String, nowMs: Long = System.currentTimeMillis()): CustomWidgetSpec? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { JSONObject(trimmed.substring(start, end + 1)) }.getOrNull() ?: return null
        return fromJson(obj, nowMs)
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
            val w = runCatching { fromJson(obj, 0L) }.getOrNull() ?: continue
            if (seen.add(w.id)) out.add(w)
        }
        return out.take(MAX_WIDGETS)
    }

    fun actionList(raw: Any?): List<String> = when (raw) {
        null -> emptyList()
        is String -> if (raw.isBlank()) emptyList() else listOf(raw.removePrefix("="))
        is List<*> -> raw.mapNotNull { (it as? String)?.takeIf { s -> s.isNotBlank() }?.removePrefix("=") }
        else -> emptyList()
    }

    private fun toJsonValue(v: Any?): Any? = when (v) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().apply { v.forEach { (k, item) -> put(k.toString(), toJsonValue(item)) } }
        is List<*> -> JSONArray().apply { v.forEach { put(toJsonValue(it)) } }
        is Double -> if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong() else v
        is Float -> v.toDouble()
        else -> v
    }

    fun toJson(w: CustomWidgetSpec, includeRuntime: Boolean = true): JSONObject = JSONObject().apply {
        put("v", 2)
        put("id", w.id)
        put("title", w.title)
        put("size", w.size.name.lowercase())
        put("bg", toJsonValue(w.bg))
        if (w.bgGradient.isNotEmpty()) put("bgGradient", toJsonValue(w.bgGradient))
        put("bgAngle", toJsonValue(w.bgAngle))
        if (w.border != null && w.border != "") put("border", toJsonValue(w.border))
        if (w.borderWidth > 0.0) put("borderWidth", w.borderWidth)
        if (w.init.isNotEmpty()) put("state", toJsonValue(w.init))
        if (w.on.isNotEmpty()) put("on", JSONObject().apply { w.on.forEach { (k, v) -> put(k, JSONArray(v)) } })
        if (w.tick > 0) put("tick", w.tick)
        if (w.fetch.isNotEmpty()) {
            put("fetch", JSONArray().apply {
                w.fetch.forEach { f ->
                    put(JSONObject().apply {
                        put("name", f.name)
                        put("url", f.url)
                        put("every", f.every)
                        if (f.then.isNotEmpty()) put("then", JSONArray(f.then))
                        if (f.headers.isNotEmpty()) put("headers", JSONObject(f.headers as Map<*, *>))
                    })
                }
            })
        }
        put("layers", JSONArray().apply {
            w.layers.take(MAX_LAYERS).forEach { l ->
                put(JSONObject().apply {
                    put("type", l.type)
                    l.props.forEach { (k, v) -> put(k, toJsonValue(v)) }
                })
            }
        })
        if (includeRuntime) {
            put("live", toJsonValue(w.state))
            if (w.fetchedAt.isNotEmpty()) put("fetchedAt", JSONObject(w.fetchedAt as Map<*, *>))
            if (w.error.isNotEmpty()) put("error", w.error)
            put("rev", w.rev)
            put("updatedAtMs", w.updatedAtMs)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun mapOf(o: JSONObject?): Map<String, Any?> = (WidgetScript.fromJson(o) as? Map<String, Any?>) ?: emptyMap()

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
        val layersArr = o.optJSONArray("layers")
        val legacy = o.optInt("v", 0) < 2 && (LEGACY_TOP.any { o.has(it) } || (0 until (layersArr?.length() ?: 0)).any { i ->
            val lo = layersArr?.optJSONObject(i)
            lo != null && LEGACY_LAYER.any { lo.has(it) }
        })

        val init = LinkedHashMap(mapOf(o.optJSONObject("state")))
        val on = LinkedHashMap<String, List<String>>()
        o.optJSONObject("on")?.let { obj ->
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val list = actionList(WidgetScript.fromJson(obj.opt(k)))
                if (list.isNotEmpty()) on[k.lowercase()] = list.take(32)
            }
        }
        val fetch = ArrayList<WidgetFetch>()
        val fetchRaw = o.opt("fetch")
        val fetchItems = when (fetchRaw) {
            is JSONArray -> (0 until fetchRaw.length()).mapNotNull { fetchRaw.optJSONObject(it) }
            is JSONObject -> listOf(fetchRaw)
            else -> emptyList()
        }
        fetchItems.take(8).forEachIndexed { i, f ->
            val url = f.optString("url", "").trim().take(1024)
            if (url.isEmpty()) return@forEachIndexed
            val headers = LinkedHashMap<String, String>()
            f.optJSONObject("headers")?.let { h ->
                val it = h.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    headers[k] = h.optString(k, "")
                }
            }
            fetch.add(
                WidgetFetch(
                    name = f.optString("name", "").trim().ifBlank { if (i == 0) "data" else "data$i" },
                    url = url,
                    every = f.optInt("every", 15).coerceIn(0, 1440),
                    then = actionList(WidgetScript.fromJson(f.opt("then"))).take(32),
                    headers = headers
                )
            )
        }

        if (legacy) migrateTop(o, init, on, fetch)

        val layers = ArrayList<WidgetLayer>()
        if (layersArr != null) {
            for (i in 0 until min(layersArr.length(), MAX_LAYERS)) {
                val lo = layersArr.optJSONObject(i) ?: continue
                val type = lo.optString("type", "").trim().lowercase()
                if (type !in LAYER_TYPES) continue
                val props = LinkedHashMap<String, Any?>()
                val it = lo.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    if (k == "type") continue
                    props[k] = WidgetScript.fromJson(lo.opt(k))
                }
                normalizeLayer(type, props, legacy)
                layers.add(WidgetLayer(type, props))
            }
        }

        val live = o.optJSONObject("live")?.let { mapOf(it) }
        val state = LinkedHashMap<String, Any?>(init)
        if (live != null) state.putAll(live)
        val fetchedAt = LinkedHashMap<String, Long>()
        o.optJSONObject("fetchedAt")?.let { fo ->
            val it = fo.keys()
            while (it.hasNext()) {
                val k = it.next()
                fetchedAt[k] = fo.optLong(k, 0L)
            }
        }
        if (legacy && o.optLong("lastFetchMs", 0L) > 0L && fetch.isNotEmpty()) fetchedAt[fetch[0].name] = o.optLong("lastFetchMs")
        val bgGrad = (WidgetScript.fromJson(o.optJSONArray("bgGradient")) as? List<*>)?.toList() ?: emptyList()
        val updated = o.optLong("updatedAtMs", fallbackNowMs).let { if (it <= 0L) fallbackNowMs else it }
        return CustomWidgetSpec(
            id = id,
            title = title,
            size = size,
            bg = WidgetScript.fromJson(o.opt("bg")) ?: "accent",
            bgGradient = bgGrad,
            bgAngle = WidgetScript.fromJson(o.opt("bgAngle")) ?: 135.0,
            border = WidgetScript.fromJson(o.opt("border") ?: o.opt("borderColor")) ?: "",
            borderWidth = o.optDouble("borderWidth", 0.0).coerceIn(0.0, 0.2),
            init = init,
            state = state,
            on = on,
            tick = o.optInt("tick", 0).coerceIn(0, 3600),
            fetch = fetch,
            layers = layers,
            fetchedAt = fetchedAt,
            error = o.optString("error", ""),
            rev = o.optLong("rev", 0L),
            updatedAtMs = updated
        )
    }

    private fun quote(s: String): String = WidgetScript.toJsonString(s)

    private fun migrateTop(o: JSONObject, init: MutableMap<String, Any?>, on: MutableMap<String, List<String>>, fetch: MutableList<WidgetFetch>) {
        if (!init.containsKey("counter")) init["counter"] = o.optInt("counter", 0).toDouble()
        if (!init.containsKey("counterMax")) init["counterMax"] = o.optInt("counterMax", 100).coerceAtLeast(1).toDouble()
        if (!init.containsKey("toggled")) init["toggled"] = o.optBoolean("toggled", false)
        o.optJSONObject("vars")?.let { v ->
            val it = v.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (!init.containsKey(k)) init[k] = v.optString(k, "")
            }
        }
        val act = o.optString("onTap", "").trim()
        val tap = when {
            act.isEmpty() -> null
            act == "increment" -> "counter = counter >= counterMax ? 0 : counter + 1"
            act.startsWith("increment:") -> {
                val step = act.removePrefix("increment:").trim().toIntOrNull() ?: 1
                "counter = counter + $step > counterMax ? 0 : counter + $step"
            }
            act == "decrement" -> "counter = max(0, counter - 1)"
            act == "reset" -> "counter = 0"
            act == "toggle" -> "toggled = !toggled"
            act == "refresh" -> "fetch()"
            act.startsWith("open:") -> "open(${quote(act.substringAfter(':').trim())})"
            act.startsWith("url:") -> "url(${quote(act.substringAfter(':').trim())})"
            act.startsWith("prompt:") -> "prompt(${quote(act.substringAfter(':').trim())})"
            else -> null
        }
        if (tap != null && !on.containsKey("tap")) on["tap"] = listOf(tap)
        val dataUrl = o.optString("dataUrl", "").trim()
        val dataMap = o.optJSONObject("dataMap")
        if (dataUrl.isNotEmpty() && dataMap != null && fetch.isEmpty()) {
            val then = ArrayList<String>()
            val computed = ArrayList<String>()
            val it = dataMap.keys()
            while (it.hasNext()) {
                val k = it.next()
                val expr = dataMap.optString(k, "").trim()
                if (expr.startsWith("=")) {
                    val fn = expr.removePrefix("=").trim()
                    val open = fn.indexOf('(')
                    val close = fn.lastIndexOf(')')
                    if (open <= 0 || close <= open) continue
                    val op = fn.substring(0, open).trim().lowercase()
                    val args = fn.substring(open + 1, close).split(',').map { it.trim() }
                    if (args.size != 2) continue
                    when (op) {
                        "pct" -> computed.add("$k = signed(pct(${args[0]}, ${args[1]}), 2) + '%'")
                        "diff" -> computed.add("$k = signed(${args[0]} - ${args[1]})")
                    }
                } else if (expr.isNotEmpty()) {
                    then.add("$k = get(res, ${quote(expr)}, $k)")
                }
            }
            fetch.add(WidgetFetch("data", dataUrl, o.optInt("refreshMins", 15).coerceIn(0, 1440), then + computed))
        }
    }

    private fun normalizeLayer(type: String, p: MutableMap<String, Any?>, legacy: Boolean) {
        fun alias(from: String, to: String) {
            if (p.containsKey(from) && !p.containsKey(to)) p[to] = p[from]
            p.remove(from)
        }
        alias("strokeWidth", "sw")
        alias("startAngle", "start")
        alias("sweepAngle", "sweep")
        alias("lines", "maxLines")
        alias("onTap", "tap")
        if (type == "bars") alias("bgColor", "bg")
        if (!legacy) return
        val series = p.remove("seriesVar") as? String
        if (!series.isNullOrBlank()) p["values"] = "=split($series, ',')"
        if ((type == "bars" || type == "path") && !p.containsKey("max")) {
            p["min"] = 0.0
            p["max"] = 1.0
        }
        val frac = { e: String ->
            when (e) {
                "counter" -> "clamp(counter / max(1, counterMax), 0, 1)"
                "battery" -> "battery / 100"
                "toggle" -> "(toggled ? 1 : 0)"
                "second" -> "now.second / 60"
                "minute" -> "(now.minute + now.second / 60) / 60"
                "hour" -> "((now.hour % 12) + now.minute / 60) / 12"
                else -> null
            }
        }
        (p.remove("sweepExpr") as? String)?.let { e -> frac(e.lowercase())?.let { p["sweep"] = "=360 * $it" } }
        (p.remove("progressExpr") as? String)?.let { e ->
            frac(e.lowercase())?.let { f -> p["w"] = "=${WidgetScript.num2str(WidgetScript.toNum(p["w"]))} * $f" }
        }
        (p["text"] as? String)?.let { p["text"] = migrateText(it) }
    }

    private val legacyToken = Regex("\\{\\{\\s*([^}]+?)\\s*\\}\\}")

    fun migrateText(raw: String): String = legacyToken.replace(raw) { m ->
        val key = m.groupValues[1]
        when {
            key == "battery" -> "{{battery}}%"
            key == "charging" -> "{{charging ? '⚡' : ''}}"
            key == "counterPct" -> "{{round(counter * 100 / max(1, counterMax))}}%"
            key.startsWith("var:") -> "{{${key.removePrefix("var:")}}}"
            key.startsWith("countdown:") -> "{{max(0, days(${quote(key.removePrefix("countdown:"))}))}}"
            key.startsWith("toggle:") -> {
                val parts = key.removePrefix("toggle:").split(':', limit = 2)
                "{{toggled ? ${quote(parts.getOrElse(0) { "ON" })} : ${quote(parts.getOrElse(1) { "OFF" })}}}"
            }
            else -> m.value
        }
    }
}

data class ActionResult(val spec: CustomWidgetSpec, val effects: List<ScriptEffect>, val changed: Boolean)

data class WidgetCheck(val errors: List<String>, val warnings: List<String>)

data class TapTarget(val actions: List<String>, val locals: Map<String, Any?>)

class LayerProps(val layer: WidgetLayer, val ctx: WidgetScript.Ctx) {
    fun raw(key: String): Any? = layer.props[key]
    fun has(key: String): Boolean = layer.props.containsKey(key)
    fun value(key: String): Any? = WidgetScript.prop(layer.props[key], ctx)
    fun num(key: String, def: Double): Double = WidgetScript.numOrNull(value(key)) ?: def
    fun f(key: String, def: Float): Float = num(key, def.toDouble()).toFloat()
    fun str(key: String, def: String = ""): String = value(key)?.let { WidgetScript.str(it) } ?: def
    fun bool(key: String, def: Boolean): Boolean = if (has(key)) WidgetScript.truthy(value(key)) else def
    fun list(key: String): List<Any?> = when (val v = value(key)) {
        is List<*> -> v
        is String -> v.split(',').map { it.trim() }
        null -> emptyList()
        else -> listOf(v)
    }
}

object CustomWidgetRuntime {

    private const val MAX_INSTANCES = 96

    @Suppress("UNCHECKED_CAST")
    fun mutableState(spec: CustomWidgetSpec): MutableMap<String, Any?> = WidgetScript.copyValue(spec.state) as MutableMap<String, Any?>

    fun forEachLayer(
        spec: CustomWidgetSpec,
        ctx: WidgetScript.Ctx,
        onError: ((Int, String) -> Unit)? = null,
        block: (Int, LayerProps) -> Unit
    ) {
        var instances = 0
        spec.layers.forEachIndexed { i, layer ->
            try {
                val rep = layer.props["repeat"]
                if (rep == null) {
                    val lp = LayerProps(layer, ctx)
                    if (lp.bool("visible", true)) block(i, lp)
                } else {
                    val items: List<Any?> = when (val v = WidgetScript.prop(rep, ctx)) {
                        is List<*> -> v
                        is Map<*, *> -> v.entries.map { mapOf("key" to it.key.toString(), "value" to it.value) }
                        else -> {
                            val n = WidgetScript.toNum(v).toInt().coerceIn(0, MAX_INSTANCES)
                            (0 until n).map { it.toDouble() }
                        }
                    }
                    for ((idx, item) in items.withIndex()) {
                        if (++instances > MAX_INSTANCES) break
                        ctx.with(mapOf("item" to item, "index" to idx.toDouble(), "total" to items.size.toDouble())) {
                            val lp = LayerProps(layer, ctx)
                            if (lp.bool("visible", true)) block(i, lp)
                        }
                    }
                }
            } catch (e: ScriptError) {
                onError?.invoke(i, e.message ?: "error")
            } catch (e: RuntimeException) {
                onError?.invoke(i, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun bounds(lp: LayerProps, w: Float, h: Float): FloatArray? {
        val m = min(w, h)
        return when (lp.layer.type) {
            "circle", "arc" -> {
                val cx = lp.f("cx", 0.5f) * w
                val cy = lp.f("cy", 0.5f) * h
                val r = lp.f("r", 0f) * m + lp.f("sw", 0.03f) * m / 2f
                floatArrayOf(cx - r, cy - r, cx + r, cy + r)
            }
            "line" -> {
                val x1 = lp.f("x1", 0f) * w
                val y1 = lp.f("y1", 0f) * h
                val x2 = lp.f("x2", 0f) * w
                val y2 = lp.f("y2", 0f) * h
                val pad = max(lp.f("sw", 0.03f), 0.06f) * m
                floatArrayOf(min(x1, x2) - pad, min(y1, y2) - pad, max(x1, x2) + pad, max(y1, y2) + pad)
            }
            "text" -> {
                val bw = lp.f("w", 0.9f) * w
                val x = lp.f("x", 0f) * w
                val left = when (lp.str("align", "left")) {
                    "center" -> x - bw / 2f
                    "right" -> x - bw
                    else -> x
                }
                val top = lp.f("y", 0f) * h
                val lines = lp.num("maxLines", 2.0).toInt().coerceIn(1, 8)
                val bh = if (lp.has("h")) lp.f("h", 0f) * h else lp.f("size", 0.14f) * h * 1.25f * lines
                floatArrayOf(left, top, left + bw, top + bh)
            }
            "glyph" -> {
                val s = lp.f("s", 0.3f) * m
                val x = lp.f("x", 0.5f) * w
                val y = lp.f("y", 0.5f) * h
                floatArrayOf(x - s / 2f, y - s / 2f, x + s / 2f, y + s / 2f)
            }
            else -> {
                val x = lp.f("x", 0f) * w
                val y = lp.f("y", 0f) * h
                floatArrayOf(x, y, x + lp.f("w", 0f) * w, y + lp.f("h", 0f) * h)
            }
        }
    }

    fun hitTarget(spec: CustomWidgetSpec, nx: Float, ny: Float, w: Float, h: Float, env: WidgetEnv): TapTarget? {
        val ctx = WidgetScript.Ctx(mutableState(spec), env)
        val px = nx * w
        val py = ny * h
        val slop = min(w, h) * 0.03f
        var hit: TapTarget? = null
        forEachLayer(spec, ctx) { _, lp ->
            val actions = lp.layer.tap
            if (actions.isEmpty()) return@forEachLayer
            val b = bounds(lp, w, h) ?: return@forEachLayer
            if (px >= b[0] - slop && px <= b[2] + slop && py >= b[1] - slop && py <= b[3] + slop) {
                val locals = HashMap<String, Any?>()
                ctx.locals.forEach { locals.putAll(it) }
                hit = TapTarget(actions, locals)
            }
        }
        return hit
    }

    fun tapActions(spec: CustomWidgetSpec, nx: Float, ny: Float, w: Float, h: Float, env: WidgetEnv): TapTarget? {
        val local = hitTarget(spec, nx, ny, w, h, env)
        val base = mapOf("tapX" to nx.toDouble(), "tapY" to ny.toDouble())
        if (local != null) return TapTarget(local.actions, base + local.locals)
        spec.on["tap"]?.let { return TapTarget(it, base) }
        if (spec.fetch.isNotEmpty()) return TapTarget(listOf("fetch()"), base)
        return null
    }

    fun run(
        spec: CustomWidgetSpec,
        actions: List<String>,
        env: WidgetEnv,
        locals: Map<String, Any?> = emptyMap(),
        nowMs: Long = env.nowMs
    ): ActionResult {
        if (actions.isEmpty()) return ActionResult(spec, emptyList(), false)
        val state = mutableState(spec)
        val effects = ArrayList<ScriptEffect>()
        val ctx = WidgetScript.Ctx(state, env, effects)
        var error = ""
        ctx.with(locals) {
            for (a in actions) {
                try {
                    WidgetScript.run(a, ctx)
                } catch (e: ScriptError) {
                    error = "action '${a.take(60)}': ${e.message}"
                    break
                } catch (e: RuntimeException) {
                    error = "action '${a.take(60)}': ${e.message ?: e.javaClass.simpleName}"
                    break
                }
            }
        }
        if (ctx.mutated && WidgetScript.toJsonString(state).length > CustomWidgetCodec.MAX_STATE_CHARS) {
            return ActionResult(spec.copy(error = "state grew past ${CustomWidgetCodec.MAX_STATE_CHARS} chars, change ignored"), emptyList(), true)
        }
        val changedState = ctx.mutated && state != spec.state
        val next = when {
            changedState -> spec.copy(state = state, error = error, rev = spec.rev + 1)
            error != spec.error -> spec.copy(error = error, rev = spec.rev + 1)
            else -> spec
        }
        return ActionResult(next, effects, next !== spec)
    }

    fun resolveUrl(spec: CustomWidgetSpec, f: WidgetFetch, env: WidgetEnv): String? = try {
        val ctx = WidgetScript.Ctx(mutableState(spec), env)
        WidgetScript.prop(f.url, ctx)?.let { WidgetScript.str(it).trim() }?.takeIf { it.startsWith("https://", ignoreCase = true) }
    } catch (_: RuntimeException) {
        null
    }

    fun applyFetch(spec: CustomWidgetSpec, f: WidgetFetch, body: String, env: WidgetEnv): ActionResult {
        val res = WidgetScript.fromJsonString(body)
        val stamped = spec.copy(fetchedAt = spec.fetchedAt + (f.name to env.nowMs))
        if (f.then.isEmpty()) {
            val size = WidgetScript.toJsonString(res).length
            if (size > 24_000) {
                return ActionResult(stamped.copy(error = "fetch '${f.name}' returned $size chars; add a 'then' that keeps only what you need", rev = spec.rev + 1), emptyList(), true)
            }
            val r = run(stamped, listOf("${f.name} = res"), env, mapOf("res" to res))
            return r.copy(spec = r.spec.copy(rev = spec.rev + 1), changed = true)
        }
        val r = run(stamped, f.then, env, mapOf("res" to res))
        return r.copy(spec = r.spec.copy(rev = maxOf(r.spec.rev, spec.rev + 1)), changed = true)
    }

    fun dueFetches(spec: CustomWidgetSpec, nowMs: Long): List<WidgetFetch> = spec.fetch.filter { f ->
        f.every > 0 && nowMs - (spec.fetchedAt[f.name] ?: 0L) >= f.every * 60_000L
    }

    fun mergeForSave(old: CustomWidgetSpec?, incoming: CustomWidgetSpec, nowMs: Long): CustomWidgetSpec {
        if (old == null) return incoming.copy(state = LinkedHashMap(incoming.init), fetchedAt = emptyMap(), error = "", rev = 0L, updatedAtMs = nowMs)
        val state = LinkedHashMap<String, Any?>()
        for ((k, v) in old.state) if (!old.init.containsKey(k) || incoming.init.containsKey(k)) state[k] = v
        for ((k, v) in incoming.init) {
            val keepOld = old.state.containsKey(k) && old.init.containsKey(k) && old.init[k] == v &&
                WidgetScript.type(old.state[k]) == WidgetScript.type(v)
            state[k] = if (keepOld) old.state[k] else v
        }
        val sameFetch = old.fetch.map { it.url } == incoming.fetch.map { it.url }
        return incoming.copy(
            state = state,
            fetchedAt = if (sameFetch) old.fetchedAt else emptyMap(),
            error = "",
            rev = old.rev + 1,
            updatedAtMs = nowMs
        )
    }

    fun clockGranularity(spec: CustomWidgetSpec): Int {
        var level = 0
        val minuteIdents = setOf("now", "time", "time24", "ampm", "hour", "minute", "date", "day", "dayShort", "dayNum", "month", "monthShort", "year", "battery", "charging")
        fun scan(raw: Any?) {
            when (raw) {
                is String -> {
                    val nodes = runCatching { WidgetScript.nodesOf(raw) }.getOrElse { emptyList() }
                    for (n in nodes) {
                        WidgetScript.walk(n) { node ->
                            when (node) {
                                is Node.Ident -> {
                                    if (node.name == "second" || node.name == "sys") level = 1
                                    else if (node.name in minuteIdents && level == 0) level = 60
                                }
                                is Node.Member -> if (node.obj is Node.Ident && (node.obj as Node.Ident).name == "now" && (node.name == "second" || node.name == "ms")) level = 1
                                is Node.Call -> when (node.name) {
                                    "dur" -> level = 1
                                    "time" -> {
                                        val pat = (node.args.firstOrNull() as? Node.Lit)?.v as? String
                                        if (pat == null || pat.contains('s')) level = 1 else if (level == 0) level = 60
                                    }
                                    "days", "weekday", "ago", "ms" -> if (level == 0) level = 60
                                }
                                else -> Unit
                            }
                        }
                    }
                }
                is List<*> -> raw.forEach { scan(it) }
                is Map<*, *> -> raw.values.forEach { scan(it) }
            }
        }
        scan(spec.bg)
        scan(spec.bgGradient)
        scan(spec.border)
        for (l in spec.layers) {
            for ((k, v) in l.props) if (k != "tap") scan(v)
            if (level == 1) return 1
        }
        return level
    }

    fun validate(spec: CustomWidgetSpec, env: WidgetEnv): WidgetCheck {
        val issues = ArrayList<String>()
        fun checkSyntax(where: String, raw: Any?) {
            when (raw) {
                is String -> try {
                    WidgetScript.nodesOf(raw).forEach { n ->
                        WidgetScript.walk(n) { node ->
                            if (node is Node.Call && node.name != "if" && node.name !in WidgetScript.FUNCTIONS) {
                                issues.add("$where: unknown function ${node.name}()")
                            }
                        }
                    }
                } catch (e: ScriptError) {
                    issues.add("$where: ${e.message}")
                }
                is List<*> -> raw.forEachIndexed { i, v -> checkSyntax("$where[$i]", v) }
                is Map<*, *> -> raw.forEach { (k, v) -> checkSyntax("$where.$k", v) }
            }
        }
        fun checkAction(where: String, a: String) {
            try {
                WidgetScript.walk(WidgetScript.compile(a)) { node ->
                    if (node is Node.Call && node.name != "if" && node.name !in WidgetScript.FUNCTIONS) issues.add("$where: unknown function ${node.name}()")
                }
            } catch (e: ScriptError) {
                issues.add("$where: ${e.message}")
            }
        }
        checkSyntax("bg", spec.bg)
        checkSyntax("bgGradient", spec.bgGradient)
        spec.on.forEach { (k, list) -> list.forEachIndexed { i, a -> checkAction("on.$k[$i]", a) } }
        spec.fetch.forEachIndexed { i, f ->
            checkSyntax("fetch[$i].url", f.url)
            f.then.forEachIndexed { j, a -> checkAction("fetch[$i].then[$j]", a) }
            if (!f.url.startsWith("https://", ignoreCase = true) && !WidgetScript.isExpr(f.url)) issues.add("fetch[$i].url must start with https://")
        }
        spec.layers.forEachIndexed { i, l ->
            l.props.forEach { (k, v) -> if (k == "tap") l.tap.forEachIndexed { j, a -> checkAction("layers[$i].tap[$j]", a) } else checkSyntax("layers[$i].$k", v) }
            if (l.type == "glyph" && l.props["name"] is String && !WidgetScript.isExpr(l.props["name"]) && (l.props["name"] as String).uppercase() !in GLYPH_NAMES) {
                issues.add("layers[$i].name: unknown glyph '${l.props["name"]}'")
            }
        }
        if (spec.layers.isEmpty()) issues.add("layers is empty, add at least one layer")
        if (issues.isNotEmpty()) return WidgetCheck(issues.distinct().take(24), emptyList())
        val unknown = HashSet<String>()
        val known = HashSet<String>()
        spec.fetch.forEach { known.add(it.name) }
        spec.on.values.flatten().plus(spec.fetch.flatMap { it.then }).plus(spec.layers.flatMap { it.tap }).forEach { a ->
            runCatching {
                WidgetScript.walk(WidgetScript.compile(a)) { node ->
                    if (node is Node.Assign && node.target is Node.Ident) known.add((node.target as Node.Ident).name)
                }
            }
        }
        for (size in listOf("small", "medium", "wide")) {
            val ctx = WidgetScript.Ctx(mutableState(spec), WidgetEnv(env.nowMs, env.zone, env.battery, env.charging, size, if (size == "wide") 2f else 1f, env.accent, env.locale), null, unknown)
            runCatching { WidgetScript.prop(spec.bg, ctx) }.onFailure { issues.add("bg: ${it.message}") }
            forEachLayer(spec, ctx, onError = { i, msg -> issues.add("layers[$i] ($size): $msg") }) { _, lp ->
                lp.layer.props.forEach { (k, v) ->
                    if (k != "tap" && k != "repeat") {
                        try {
                            WidgetScript.prop(v, ctx)
                        } catch (e: RuntimeException) {
                            issues.add("layers[${spec.layers.indexOf(lp.layer)}].$k ($size): ${e.message}")
                        }
                    }
                }
            }
        }
        val missing = unknown - known - setOf("item", "index", "total", "res", "tapX", "tapY")
        if (missing.isNotEmpty()) issues.add("these names are not in state and are never assigned, so they read as empty: ${missing.sorted().joinToString(", ")}")
        return WidgetCheck(emptyList(), issues.distinct().take(24))
    }

    val GLYPH_NAMES: Set<String> by lazy { com.krnl.launcher.ui.lumia.Glyph.entries.mapTo(HashSet()) { it.name } }
}
