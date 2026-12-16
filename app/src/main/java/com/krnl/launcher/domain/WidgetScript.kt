package com.krnl.launcher.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

class ScriptError(message: String) : RuntimeException(message)

data class ScriptEffect(val kind: String, val arg: String = "")

class WidgetEnv(
    val nowMs: Long = System.currentTimeMillis(),
    val zone: ZoneId = ZoneId.systemDefault(),
    val battery: Int = 100,
    val charging: Boolean = false,
    val size: String = "medium",
    val aspect: Float = 1f,
    val accent: String = "#3E65FF",
    val locale: Locale = Locale.getDefault()
) {
    val zoned: ZonedDateTime by lazy { Instant.ofEpochMilli(nowMs).atZone(zone) }
}

sealed class Node {
    data class Lit(val v: Any?) : Node()
    data class Ident(val name: String) : Node()
    data class Member(val obj: Node, val name: String) : Node()
    data class Index(val obj: Node, val idx: Node) : Node()
    data class Call(val name: String, val args: List<Node>) : Node()
    data class Unary(val op: String, val e: Node) : Node()
    data class Binary(val op: String, val a: Node, val b: Node) : Node()
    data class Cond(val c: Node, val a: Node, val b: Node) : Node()
    data class ArrayLit(val items: List<Node>) : Node()
    data class ObjLit(val entries: List<Pair<String, Node>>) : Node()
    data class Lambda(val params: List<String>, val body: Node) : Node()
    data class Assign(val target: Node, val op: String, val value: Node) : Node()
    data class Seq(val items: List<Node>) : Node()
}

class ScriptFn(val params: List<String>, val body: Node, val captured: Map<String, Any?>)

private class Tok(val kind: Char, val text: String, val num: Double = 0.0, val pos: Int = 0)

object WidgetScript {

    private const val MAX_STEPS = 60_000
    private const val MAX_LIST = 512
    private const val MAX_STR = 4_000

    private val cache = object : LinkedHashMap<String, Node>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Node>?): Boolean = size > 768
    }
    private val tplCache = object : LinkedHashMap<String, List<Any>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Any>>?): Boolean = size > 384
    }

    val EFFECTS: Set<String> = setOf("fetch", "open", "url", "prompt", "toast", "vibrate", "copy")

    val FUNCTIONS: Set<String> = setOf(
        "abs", "min", "max", "round", "floor", "ceil", "clamp", "sqrt", "pow", "sin", "cos", "tan", "atan2", "rad", "deg",
        "mod", "lerp", "rand", "sign",
        "str", "num", "int", "bool", "upper", "lower", "trim", "cap", "pad", "replace", "split", "join", "contains",
        "startsWith", "endsWith", "repeatStr", "len", "slice", "first", "last", "at", "push", "unshift", "remove", "insert",
        "range", "map", "filter", "find", "findIndex", "some", "every", "count", "sum", "avg", "sort", "reverse",
        "indexOf", "unique", "keys", "values", "has", "get", "merge", "norm", "type", "json", "parse", "if",
        "fixed", "commas", "compact", "signed", "pct",
        "time", "days", "dur", "ago", "ms", "weekday",
        "mix", "alpha", "hsl", "rgb"
    ) + EFFECTS

    fun compile(src: String): Node {
        synchronized(cache) { cache[src]?.let { return it } }
        val node = Parser(tokenize(src)).parseProgram()
        synchronized(cache) { cache[src] = node }
        return node
    }

    fun template(src: String): List<Any> {
        synchronized(tplCache) { tplCache[src]?.let { return it } }
        val parts = ArrayList<Any>()
        var i = 0
        val sb = StringBuilder()
        while (i < src.length) {
            val open = src.indexOf("{{", i)
            if (open < 0) {
                sb.append(src, i, src.length)
                break
            }
            sb.append(src, i, open)
            val close = src.indexOf("}}", open + 2)
            if (close < 0) {
                sb.append(src, open, src.length)
                break
            }
            if (sb.isNotEmpty()) {
                parts.add(sb.toString())
                sb.setLength(0)
            }
            parts.add(compile(src.substring(open + 2, close)))
            i = close + 2
        }
        if (sb.isNotEmpty()) parts.add(sb.toString())
        synchronized(tplCache) { tplCache[src] = parts }
        return parts
    }

    fun isExpr(v: Any?): Boolean = v is String && v.startsWith("=") && !v.startsWith("==")

    fun isTemplate(v: Any?): Boolean = v is String && v.contains("{{") && v.contains("}}")

    fun nodesOf(raw: Any?): List<Node> = when {
        isExpr(raw) -> listOf(compile((raw as String).substring(1)))
        isTemplate(raw) -> template(raw as String).filterIsInstance<Node>()
        else -> emptyList()
    }

    fun walk(n: Node, f: (Node) -> Unit) {
        f(n)
        when (n) {
            is Node.Member -> walk(n.obj, f)
            is Node.Index -> { walk(n.obj, f); walk(n.idx, f) }
            is Node.Call -> n.args.forEach { walk(it, f) }
            is Node.Unary -> walk(n.e, f)
            is Node.Binary -> { walk(n.a, f); walk(n.b, f) }
            is Node.Cond -> { walk(n.c, f); walk(n.a, f); walk(n.b, f) }
            is Node.ArrayLit -> n.items.forEach { walk(it, f) }
            is Node.ObjLit -> n.entries.forEach { walk(it.second, f) }
            is Node.Lambda -> walk(n.body, f)
            is Node.Assign -> { walk(n.target, f); walk(n.value, f) }
            is Node.Seq -> n.items.forEach { walk(it, f) }
            else -> Unit
        }
    }

    private val OPS2 = setOf("==", "!=", "<=", ">=", "&&", "||", "??", "=>", "+=", "-=", "*=", "/=", "%=")
    private const val OPS1 = "+-*/%<>!?:.,()[]{}=;"

    private fun tokenize(src: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        val n = src.length
        while (i < n) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) -> {
                    val start = i
                    while (i < n && (src[i].isDigit() || src[i] == '.' || src[i] == '_')) i++
                    if (i < n && (src[i] == 'e' || src[i] == 'E') && i + 1 < n &&
                        (src[i + 1].isDigit() || ((src[i + 1] == '-' || src[i + 1] == '+') && i + 2 < n && src[i + 2].isDigit()))
                    ) {
                        i += 2
                        while (i < n && src[i].isDigit()) i++
                    }
                    val text = src.substring(start, i).replace("_", "")
                    val d = text.toDoubleOrNull() ?: throw ScriptError("bad number '$text'")
                    out.add(Tok('n', text, d, start))
                }
                c.isLetter() || c == '_' || c == '$' -> {
                    val start = i
                    while (i < n && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '$')) i++
                    out.add(Tok('i', src.substring(start, i), pos = start))
                }
                c == '"' || c == '\'' || c == '`' -> {
                    val start = i
                    i++
                    val sb = StringBuilder()
                    var closed = false
                    while (i < n) {
                        val ch = src[i]
                        if (ch == '\\' && i + 1 < n) {
                            sb.append(
                                when (val e = src[i + 1]) {
                                    'n' -> '\n'
                                    't' -> '\t'
                                    else -> e
                                }
                            )
                            i += 2
                            continue
                        }
                        if (ch == c) {
                            closed = true
                            i++
                            break
                        }
                        sb.append(ch)
                        i++
                    }
                    if (!closed) throw ScriptError("unclosed string at $start")
                    out.add(Tok('s', sb.toString(), pos = start))
                }
                else -> {
                    val three = if (i + 3 <= n) src.substring(i, i + 3) else ""
                    val two = if (i + 2 <= n) src.substring(i, i + 2) else ""
                    val op = when {
                        three == "===" || three == "!==" -> three
                        two in OPS2 -> two
                        c in OPS1 -> c.toString()
                        else -> throw ScriptError("unexpected '$c' at $i")
                    }
                    out.add(Tok('o', if (op == "===") "==" else if (op == "!==") "!=" else op, pos = i))
                    i += op.length
                }
            }
        }
        out.add(Tok('e', "", pos = n))
        return out
    }

    private class Parser(val toks: List<Tok>) {
        var p = 0

        fun peek(o: Int = 0): Tok = toks[(p + o).coerceAtMost(toks.lastIndex)]
        fun next(): Tok = toks[p.coerceAtMost(toks.lastIndex)].also { p++ }
        fun isOp(t: Tok, s: String) = t.kind == 'o' && t.text == s
        fun expect(s: String) {
            val t = next()
            if (!isOp(t, s)) throw ScriptError("expected '$s' at ${t.pos}${if (t.text.isNotEmpty()) " near '${t.text}'" else ""}")
        }

        fun parseProgram(): Node {
            val items = ArrayList<Node>()
            while (peek().kind != 'e') {
                if (isOp(peek(), ";")) {
                    next()
                    continue
                }
                items.add(parseAssign())
                if (peek().kind != 'e' && !isOp(peek(), ";")) throw ScriptError("unexpected '${peek().text}' at ${peek().pos}")
            }
            if (items.isEmpty()) return Node.Lit(null)
            return if (items.size == 1) items[0] else Node.Seq(items)
        }

        fun parseAssign(): Node {
            val left = parseTernary()
            val t = peek()
            if (t.kind == 'o' && t.text in ASSIGN_OPS) {
                if (left !is Node.Ident && left !is Node.Member && left !is Node.Index) throw ScriptError("can't assign to that at ${t.pos}")
                next()
                return Node.Assign(left, t.text, parseAssign())
            }
            return left
        }

        fun parseTernary(): Node {
            val c = parseBinary(0)
            if (isOp(peek(), "?")) {
                next()
                val a = parseAssign()
                expect(":")
                val b = parseAssign()
                return Node.Cond(c, a, b)
            }
            return c
        }

        fun parseBinary(level: Int): Node {
            if (level >= PREC.size) return parseUnary()
            var left = parseBinary(level + 1)
            while (true) {
                val t = peek()
                if (t.kind == 'o' && t.text in PREC[level]) {
                    next()
                    left = Node.Binary(t.text, left, parseBinary(level + 1))
                } else {
                    return left
                }
            }
        }

        fun parseUnary(): Node {
            val t = peek()
            if (t.kind == 'o' && (t.text == "!" || t.text == "-" || t.text == "+")) {
                next()
                return Node.Unary(t.text, parseUnary())
            }
            return parsePostfix(parsePrimary())
        }

        fun parsePostfix(start: Node): Node {
            var e = start
            while (true) {
                val t = peek()
                when {
                    isOp(t, ".") -> {
                        next()
                        val nm = next()
                        if (nm.kind != 'i' && nm.kind != 'n') throw ScriptError("expected a name after '.' at ${nm.pos}")
                        e = if (nm.kind == 'n') Node.Index(e, Node.Lit(nm.num)) else Node.Member(e, nm.text)
                    }
                    isOp(t, "[") -> {
                        next()
                        val idx = parseAssign()
                        expect("]")
                        e = Node.Index(e, idx)
                    }
                    isOp(t, "(") && e is Node.Member -> {
                        val m = e
                        next()
                        e = Node.Call(m.name, listOf(m.obj) + parseArgs())
                    }
                    else -> return e
                }
            }
        }

        fun parseArgs(): List<Node> {
            val args = ArrayList<Node>()
            if (isOp(peek(), ")")) {
                next()
                return args
            }
            while (true) {
                args.add(parseAssign())
                if (isOp(peek(), ",")) {
                    next()
                    if (isOp(peek(), ")")) {
                        next()
                        return args
                    }
                    continue
                }
                expect(")")
                return args
            }
        }

        fun lambdaAhead(): Boolean {
            var k = 1
            while (true) {
                val t = peek(k)
                if (isOp(t, ")")) return isOp(peek(k + 1), "=>")
                if (t.kind != 'i') return false
                k++
                val sep = peek(k)
                if (isOp(sep, ",")) {
                    k++
                    continue
                }
                if (isOp(sep, ")")) return isOp(peek(k + 1), "=>")
                return false
            }
        }

        fun parsePrimary(): Node {
            val t = peek()
            when (t.kind) {
                'n' -> {
                    next()
                    return Node.Lit(t.num)
                }
                's' -> {
                    next()
                    return Node.Lit(t.text)
                }
                'i' -> {
                    if (isOp(peek(1), "=>")) {
                        next()
                        next()
                        return Node.Lambda(listOf(t.text), parseAssign())
                    }
                    next()
                    when (t.text) {
                        "true" -> return Node.Lit(true)
                        "false" -> return Node.Lit(false)
                        "null", "undefined" -> return Node.Lit(null)
                    }
                    if (isOp(peek(), "(")) {
                        next()
                        return Node.Call(t.text, parseArgs())
                    }
                    return Node.Ident(t.text)
                }
                'o' -> when (t.text) {
                    "(" -> {
                        if (lambdaAhead()) {
                            next()
                            val params = ArrayList<String>()
                            while (!isOp(peek(), ")")) {
                                params.add(next().text)
                                if (isOp(peek(), ",")) next()
                            }
                            next()
                            expect("=>")
                            return Node.Lambda(params, parseAssign())
                        }
                        next()
                        val e = parseAssign()
                        expect(")")
                        return e
                    }
                    "[" -> {
                        next()
                        val items = ArrayList<Node>()
                        while (!isOp(peek(), "]")) {
                            items.add(parseAssign())
                            if (isOp(peek(), ",")) next() else break
                        }
                        expect("]")
                        return Node.ArrayLit(items)
                    }
                    "{" -> {
                        next()
                        val entries = ArrayList<Pair<String, Node>>()
                        while (!isOp(peek(), "}")) {
                            val k = next()
                            if (k.kind != 'i' && k.kind != 's' && k.kind != 'n') throw ScriptError("bad object key at ${k.pos}")
                            val key = if (k.kind == 'n') num2str(k.num) else k.text
                            if (isOp(peek(), ":")) {
                                next()
                                entries.add(key to parseAssign())
                            } else {
                                entries.add(key to Node.Ident(key))
                            }
                            if (isOp(peek(), ",")) next() else break
                        }
                        expect("}")
                        return Node.ObjLit(entries)
                    }
                }
                else -> Unit
            }
            throw ScriptError(if (t.kind == 'e') "unexpected end of expression" else "unexpected '${t.text}' at ${t.pos}")
        }

        companion object {
            val ASSIGN_OPS = setOf("=", "+=", "-=", "*=", "/=", "%=")
            val PREC = listOf(
                setOf("??"), setOf("||"), setOf("&&"), setOf("==", "!="), setOf("<", ">", "<=", ">="), setOf("+", "-"), setOf("*", "/", "%")
            )
        }
    }

    class Ctx(
        val state: MutableMap<String, Any?>,
        val env: WidgetEnv,
        val effects: MutableList<ScriptEffect>? = null,
        val unknown: MutableSet<String>? = null
    ) {
        var steps = 0
        val locals = ArrayList<Map<String, Any?>>(4)
        var mutated = false

        fun with(frame: Map<String, Any?>, block: () -> Unit) {
            locals.add(frame)
            try {
                block()
            } finally {
                locals.removeAt(locals.lastIndex)
            }
        }
    }

    fun eval(src: String, ctx: Ctx): Any? = evalNode(compile(src.removePrefix("=")), ctx)

    fun renderTemplate(src: String, ctx: Ctx): String {
        val sb = StringBuilder()
        for (part in template(src)) {
            if (part is String) sb.append(part) else sb.append(str(evalNode(part as Node, ctx)))
            if (sb.length > MAX_STR) break
        }
        return sb.toString()
    }

    fun prop(raw: Any?, ctx: Ctx): Any? = when {
        isExpr(raw) -> eval(raw as String, ctx)
        isTemplate(raw) -> renderTemplate(raw as String, ctx)
        else -> raw
    }

    fun run(src: String, ctx: Ctx) {
        evalNode(compile(src), ctx)
    }

    private fun lookup(name: String, ctx: Ctx): Any? {
        for (i in ctx.locals.indices.reversed()) {
            val m = ctx.locals[i]
            if (m.containsKey(name)) return m[name]
        }
        if (ctx.state.containsKey(name)) return ctx.state[name]
        val e = ctx.env
        return when (name) {
            "state" -> ctx.state
            "now" -> nowObject(e)
            "battery" -> e.battery.toDouble()
            "charging" -> e.charging
            "size" -> e.size
            "aspect" -> e.aspect.toDouble()
            "accent" -> e.accent
            "PI" -> Math.PI
            "sys" -> SystemStats.snapshot()
            "time" -> {
                val h12 = e.zoned.hour % 12
                String.format(Locale.US, "%d:%02d", if (h12 == 0) 12 else h12, e.zoned.minute)
            }
            "time24" -> String.format(Locale.US, "%02d:%02d", e.zoned.hour, e.zoned.minute)
            "ampm" -> if (e.zoned.hour < 12) "AM" else "PM"
            "hour" -> String.format(Locale.US, "%02d", e.zoned.hour)
            "minute" -> String.format(Locale.US, "%02d", e.zoned.minute)
            "second" -> String.format(Locale.US, "%02d", e.zoned.second)
            "date" -> "${e.zoned.dayOfMonth} ${e.zoned.month.getDisplayName(TextStyle.SHORT, e.locale)}"
            "day" -> e.zoned.dayOfWeek.getDisplayName(TextStyle.FULL, e.locale)
            "dayShort" -> e.zoned.dayOfWeek.getDisplayName(TextStyle.SHORT, e.locale)
            "dayNum" -> e.zoned.dayOfMonth.toDouble()
            "month" -> e.zoned.month.getDisplayName(TextStyle.FULL, e.locale)
            "monthShort" -> e.zoned.month.getDisplayName(TextStyle.SHORT, e.locale)
            "year" -> e.zoned.year.toDouble()
            else -> {
                ctx.unknown?.add(name)
                null
            }
        }
    }

    private fun nowObject(e: WidgetEnv): Map<String, Any?> {
        val z = e.zoned
        val h12 = z.hour % 12
        return mapOf(
            "ms" to e.nowMs.toDouble(),
            "year" to z.year.toDouble(),
            "month" to z.monthValue.toDouble(),
            "day" to z.dayOfMonth.toDouble(),
            "weekday" to z.dayOfWeek.value.toDouble(),
            "hour" to z.hour.toDouble(),
            "hour12" to (if (h12 == 0) 12 else h12).toDouble(),
            "minute" to z.minute.toDouble(),
            "second" to z.second.toDouble(),
            "yday" to z.dayOfYear.toDouble(),
            "ampm" to (if (z.hour < 12) "AM" else "PM"),
            "date" to z.toLocalDate().toString()
        )
    }

    fun evalNode(n: Node, ctx: Ctx): Any? {
        if (++ctx.steps > MAX_STEPS) throw ScriptError("too much work in one expression")
        return when (n) {
            is Node.Lit -> n.v
            is Node.Ident -> lookup(n.name, ctx)
            is Node.Member -> member(evalNode(n.obj, ctx), n.name)
            is Node.Index -> index(evalNode(n.obj, ctx), evalNode(n.idx, ctx))
            is Node.Unary -> {
                val v = evalNode(n.e, ctx)
                when (n.op) {
                    "!" -> !truthy(v)
                    "-" -> -toNum(v)
                    else -> toNum(v)
                }
            }
            is Node.Binary -> binary(n, ctx)
            is Node.Cond -> if (truthy(evalNode(n.c, ctx))) evalNode(n.a, ctx) else evalNode(n.b, ctx)
            is Node.ArrayLit -> ArrayList<Any?>(n.items.size).apply { n.items.forEach { add(evalNode(it, ctx)) } }
            is Node.ObjLit -> LinkedHashMap<String, Any?>().apply { n.entries.forEach { (k, v) -> put(k, evalNode(v, ctx)) } }
            is Node.Lambda -> {
                val captured = HashMap<String, Any?>()
                ctx.locals.forEach { captured.putAll(it) }
                ScriptFn(n.params, n.body, captured)
            }
            is Node.Call -> call(n, ctx)
            is Node.Assign -> assign(n, ctx)
            is Node.Seq -> {
                var last: Any? = null
                for (item in n.items) last = evalNode(item, ctx)
                last
            }
        }
    }

    private fun binary(n: Node.Binary, ctx: Ctx): Any? {
        when (n.op) {
            "&&" -> {
                val a = evalNode(n.a, ctx)
                return if (!truthy(a)) a else evalNode(n.b, ctx)
            }
            "||" -> {
                val a = evalNode(n.a, ctx)
                return if (truthy(a)) a else evalNode(n.b, ctx)
            }
            "??" -> return evalNode(n.a, ctx) ?: evalNode(n.b, ctx)
        }
        return arith(n.op, evalNode(n.a, ctx), evalNode(n.b, ctx))
    }

    private fun arith(op: String, a: Any?, b: Any?): Any? = when (op) {
        "+" -> when {
            a is String || b is String -> (str(a) + str(b)).take(MAX_STR)
            a is List<*> && b is List<*> -> ArrayList<Any?>(a).apply { addAll(b) }
            else -> toNum(a) + toNum(b)
        }
        "-" -> toNum(a) - toNum(b)
        "*" -> toNum(a) * toNum(b)
        "/" -> {
            val dv = toNum(b)
            if (dv == 0.0) 0.0 else toNum(a) / dv
        }
        "%" -> {
            val dv = toNum(b)
            if (dv == 0.0) 0.0 else toNum(a) % dv
        }
        "==" -> looseEq(a, b)
        "!=" -> !looseEq(a, b)
        "<" -> order(a, b) < 0
        ">" -> order(a, b) > 0
        "<=" -> order(a, b) <= 0
        ">=" -> order(a, b) >= 0
        else -> throw ScriptError("unknown operator $op")
    }

    private fun assign(n: Node.Assign, ctx: Ctx): Any? {
        val rhs = evalNode(n.value, ctx)
        val value = if (n.op == "=") rhs else arith(n.op.dropLast(1), evalNode(n.target, ctx), rhs)
        val stored = copyValue(value)
        ctx.mutated = true
        when (val t = n.target) {
            is Node.Ident -> ctx.state[t.name] = stored
            is Node.Member -> setIn(containerFor(t.obj, ctx), t.name, stored)
            is Node.Index -> setIn(containerFor(t.obj, ctx), evalNode(t.idx, ctx), stored)
            else -> throw ScriptError("can't assign")
        }
        return stored
    }

    private fun containerFor(n: Node, ctx: Ctx): Any? = when (n) {
        is Node.Ident -> {
            if (n.name == "state") {
                ctx.state
            } else {
                val cur = ctx.state[n.name]
                if (cur is MutableMap<*, *> || cur is MutableList<*>) cur else LinkedHashMap<String, Any?>().also { ctx.state[n.name] = it }
            }
        }
        is Node.Member -> {
            val parent = containerFor(n.obj, ctx)
            val cur = member(parent, n.name)
            if (cur is MutableMap<*, *> || cur is MutableList<*>) cur else LinkedHashMap<String, Any?>().also { setIn(parent, n.name, it) }
        }
        is Node.Index -> {
            val parent = containerFor(n.obj, ctx)
            val key = evalNode(n.idx, ctx)
            val cur = index(parent, key)
            if (cur is MutableMap<*, *> || cur is MutableList<*>) cur else LinkedHashMap<String, Any?>().also { setIn(parent, key, it) }
        }
        else -> throw ScriptError("can't assign into that")
    }

    @Suppress("UNCHECKED_CAST")
    private fun setIn(container: Any?, key: Any?, value: Any?) {
        when (container) {
            is MutableMap<*, *> -> (container as MutableMap<String, Any?>)[str(key)] = value
            is MutableList<*> -> {
                val list = container as MutableList<Any?>
                val raw = toNum(key).toInt()
                val i = if (raw < 0) list.size + raw else raw
                if (i < 0 || i >= MAX_LIST) throw ScriptError("index $raw out of range")
                while (list.size <= i) list.add(null)
                list[i] = value
            }
            else -> throw ScriptError("can't set '${str(key)}' on ${type(container)}")
        }
    }

    fun member(obj: Any?, name: String): Any? = when (obj) {
        is Map<*, *> -> obj[name]
        is List<*> -> when (name) {
            "length", "size" -> obj.size.toDouble()
            else -> name.toIntOrNull()?.let { index(obj, it.toDouble()) }
        }
        is String -> if (name == "length") obj.length.toDouble() else null
        else -> null
    }

    fun index(obj: Any?, key: Any?): Any? = when (obj) {
        is List<*> -> {
            val raw = toNum(key).toInt()
            val i = if (raw < 0) obj.size + raw else raw
            if (i in obj.indices) obj[i] else null
        }
        is Map<*, *> -> obj[str(key)]
        is String -> {
            val raw = toNum(key).toInt()
            val i = if (raw < 0) obj.length + raw else raw
            if (i in obj.indices) obj[i].toString() else null
        }
        else -> null
    }

    private fun callFn(f: Any?, args: List<Any?>, ctx: Ctx): Any? {
        if (f !is ScriptFn) throw ScriptError("expected a function like v => ...")
        val frame = HashMap<String, Any?>(f.captured)
        f.params.forEachIndexed { i, p -> frame[p] = args.getOrNull(i) }
        ctx.locals.add(frame)
        try {
            return evalNode(f.body, ctx)
        } finally {
            ctx.locals.removeAt(ctx.locals.lastIndex)
        }
    }

    private fun call(n: Node.Call, ctx: Ctx): Any? {
        val name = n.name
        if (name == "if") {
            if (n.args.isEmpty()) return null
            return if (truthy(evalNode(n.args[0], ctx))) n.args.getOrNull(1)?.let { evalNode(it, ctx) } else n.args.getOrNull(2)?.let { evalNode(it, ctx) }
        }
        if (name !in FUNCTIONS) throw ScriptError("unknown function $name()")
        val a = n.args.map { evalNode(it, ctx) }
        fun arg(i: Int): Any? = a.getOrNull(i)
        fun d(i: Int, def: Double = 0.0): Double = if (i < a.size && a[i] != null) toNum(a[i]) else def
        fun s(i: Int): String = str(arg(i))
        fun list(i: Int): List<Any?> = when (val v = arg(i)) {
            is List<*> -> v
            is Map<*, *> -> v.values.toList()
            null -> emptyList()
            else -> listOf(v)
        }
        fun nums(): List<Double> = if (a.size == 1 && a[0] is List<*>) (a[0] as List<*>).mapNotNull { numOrNull(it) } else a.mapNotNull { numOrNull(it) }
        fun each(i: Int, v: Any?, fn: Any?): Any? = callFn(fn, listOf(v, i.toDouble()), ctx)
        if (name in EFFECTS) {
            val effects = ctx.effects ?: return null
            if (effects.size < 16) effects.add(ScriptEffect(name, if (a.isEmpty()) "" else s(0)))
            return null
        }
        return when (name) {
            "abs" -> abs(d(0))
            "min" -> nums().minOrNull() ?: 0.0
            "max" -> nums().maxOrNull() ?: 0.0
            "round" -> {
                val m = Math.pow(10.0, d(1).toInt().coerceIn(0, 8).toDouble())
                (d(0) * m).roundToLong() / m
            }
            "floor" -> floor(d(0))
            "ceil" -> kotlin.math.ceil(d(0))
            "clamp" -> {
                val lo = minOf(d(1), d(2, 1.0))
                val hi = maxOf(d(1), d(2, 1.0))
                d(0).coerceIn(lo, hi)
            }
            "sqrt" -> kotlin.math.sqrt(d(0).coerceAtLeast(0.0))
            "pow" -> Math.pow(d(0), d(1))
            "sin" -> kotlin.math.sin(d(0))
            "cos" -> kotlin.math.cos(d(0))
            "tan" -> kotlin.math.tan(d(0))
            "atan2" -> kotlin.math.atan2(d(0), d(1))
            "rad" -> Math.toRadians(d(0))
            "deg" -> Math.toDegrees(d(0))
            "mod" -> {
                val m = d(1)
                if (m == 0.0) 0.0 else ((d(0) % m) + m) % m
            }
            "lerp" -> d(0) + (d(1) - d(0)) * d(2)
            "rand" -> when (a.size) {
                0 -> Math.random()
                1 -> floor(Math.random() * d(0))
                else -> d(0) + floor(Math.random() * (d(1) - d(0) + 1))
            }
            "sign" -> kotlin.math.sign(d(0))
            "str" -> s(0)
            "num" -> numOrNull(arg(0)) ?: d(1)
            "int" -> (numOrNull(arg(0)) ?: 0.0).toLong().toDouble()
            "bool" -> truthy(arg(0))
            "upper" -> s(0).uppercase()
            "lower" -> s(0).lowercase()
            "trim" -> s(0).trim()
            "cap" -> s(0).replaceFirstChar { it.titlecase() }
            "pad" -> s(0).padStart(d(1).toInt().coerceIn(0, 64), s(2).ifEmpty { "0" }.first())
            "replace" -> s(0).replace(s(1), s(2))
            "split" -> ArrayList<Any?>(s(0).split(s(1)).take(MAX_LIST))
            "join" -> list(0).joinToString(if (a.size > 1) s(1) else ", ") { str(it) }
            "contains" -> when (val v = arg(0)) {
                is List<*> -> v.any { looseEq(it, arg(1)) }
                is Map<*, *> -> v.containsKey(s(1))
                else -> s(0).contains(s(1), ignoreCase = true)
            }
            "startsWith" -> s(0).startsWith(s(1))
            "endsWith" -> s(0).endsWith(s(1))
            "repeatStr" -> s(0).repeat(d(1).toInt().coerceIn(0, 200))
            "len" -> when (val v = arg(0)) {
                is List<*> -> v.size.toDouble()
                is Map<*, *> -> v.size.toDouble()
                null -> 0.0
                else -> str(v).length.toDouble()
            }
            "slice" -> when (val v = arg(0)) {
                is String -> {
                    val (from, to) = span(v.length, a)
                    v.substring(from, to)
                }
                else -> {
                    val l = list(0)
                    val (from, to) = span(l.size, a)
                    ArrayList<Any?>(l.subList(from, to))
                }
            }
            "first" -> list(0).firstOrNull()
            "last" -> list(0).lastOrNull()
            "at" -> index(arg(0), arg(1))
            "push" -> {
                val out = ArrayList<Any?>(list(0))
                out.add(copyValue(arg(1)))
                val cap = if (a.size > 2) d(2).toInt().coerceIn(1, MAX_LIST) else MAX_LIST
                while (out.size > cap) out.removeAt(0)
                out
            }
            "unshift" -> {
                val out = ArrayList<Any?>(list(0))
                out.add(0, copyValue(arg(1)))
                val cap = if (a.size > 2) d(2).toInt().coerceIn(1, MAX_LIST) else MAX_LIST
                while (out.size > cap) out.removeAt(out.lastIndex)
                out
            }
            "remove" -> {
                val out = ArrayList<Any?>(list(0))
                val raw = d(1).toInt()
                val i = if (raw < 0) out.size + raw else raw
                if (i in out.indices) out.removeAt(i)
                out
            }
            "insert" -> {
                val out = ArrayList<Any?>(list(0))
                if (out.size < MAX_LIST) out.add(d(1).toInt().coerceIn(0, out.size), copyValue(arg(2)))
                out
            }
            "range" -> {
                val from = if (a.size >= 2) d(0).toInt() else 0
                val to = if (a.size >= 2) d(1).toInt() else d(0).toInt()
                val step = if (a.size >= 3) d(2).toInt().takeIf { it != 0 } ?: 1 else 1
                val out = ArrayList<Any?>()
                var i = from
                while ((step > 0 && i < to) || (step < 0 && i > to)) {
                    out.add(i.toDouble())
                    if (out.size >= MAX_LIST) break
                    i += step
                }
                out
            }
            "map" -> list(0).mapIndexedTo(ArrayList()) { i, v -> each(i, v, arg(1)) }
            "filter" -> list(0).filterIndexedTo(ArrayList()) { i, v -> truthy(each(i, v, arg(1))) }
            "find" -> list(0).withIndex().firstOrNull { truthy(each(it.index, it.value, arg(1))) }?.value
            "findIndex" -> list(0).withIndex().firstOrNull { truthy(each(it.index, it.value, arg(1))) }?.index?.toDouble() ?: -1.0
            "some" -> list(0).withIndex().any { truthy(each(it.index, it.value, arg(1))) }
            "every" -> list(0).withIndex().all { truthy(each(it.index, it.value, arg(1))) }
            "count" -> if (a.size > 1) list(0).withIndex().count { truthy(each(it.index, it.value, arg(1))) }.toDouble() else list(0).size.toDouble()
            "sum" -> if (a.size > 1) list(0).withIndex().sumOf { toNum(each(it.index, it.value, arg(1))) } else list(0).sumOf { numOrNull(it) ?: 0.0 }
            "avg" -> {
                val l = if (a.size > 1) list(0).withIndex().map { toNum(each(it.index, it.value, arg(1))) } else list(0).mapNotNull { numOrNull(it) }
                if (l.isEmpty()) 0.0 else l.sum() / l.size
            }
            "sort" -> {
                val l = ArrayList<Any?>(list(0))
                if (a.size > 1) {
                    val keys = l.map { callFn(arg(1), listOf(it), ctx) }
                    l.indices.sortedWith { p, q -> order(keys[p], keys[q]) }.mapTo(ArrayList()) { l[it] }
                } else {
                    l.sortWith { p, q -> order(p, q) }
                    l
                }
            }
            "reverse" -> when (val v = arg(0)) {
                is String -> v.reversed()
                else -> ArrayList<Any?>(list(0).reversed())
            }
            "indexOf" -> when (val v = arg(0)) {
                is String -> v.indexOf(s(1)).toDouble()
                else -> list(0).indexOfFirst { looseEq(it, arg(1)) }.toDouble()
            }
            "unique" -> ArrayList<Any?>(list(0).distinct())
            "keys" -> ArrayList<Any?>((arg(0) as? Map<*, *>)?.keys?.map { it.toString() } ?: emptyList())
            "values" -> ArrayList<Any?>((arg(0) as? Map<*, *>)?.values ?: emptyList())
            "has" -> (arg(0) as? Map<*, *>)?.containsKey(s(1)) ?: false
            "get" -> {
                var cur = arg(0)
                for (seg in s(1).split('.')) {
                    if (seg.isEmpty()) continue
                    cur = if (cur is List<*>) index(cur, seg.toDoubleOrNull() ?: return arg(2)) else member(cur, seg)
                    if (cur == null) break
                }
                cur ?: arg(2)
            }
            "merge" -> LinkedHashMap<String, Any?>().apply {
                a.forEach { m -> (m as? Map<*, *>)?.forEach { (k, v) -> put(k.toString(), copyValue(v)) } }
            }
            "norm" -> {
                val l = list(0).map { numOrNull(it) ?: 0.0 }
                if (l.isEmpty()) {
                    ArrayList<Any?>()
                } else {
                    val lo = if (a.size > 1) d(1) else l.min()
                    val hi = if (a.size > 2) d(2) else l.max()
                    val spanV = (hi - lo).takeIf { abs(it) > 1e-12 } ?: 1.0
                    l.mapTo(ArrayList<Any?>()) { ((it - lo) / spanV).coerceIn(0.0, 1.0) }
                }
            }
            "type" -> type(arg(0))
            "json" -> toJsonString(arg(0)).take(MAX_STR)
            "parse" -> fromJsonString(s(0))
            "fixed" -> String.format(Locale.US, "%.${d(1).toInt().coerceIn(0, 10)}f", d(0))
            "commas" -> String.format(Locale.US, "%,.${d(1).toInt().coerceIn(0, 10)}f", d(0))
            "compact" -> compact(d(0))
            "signed" -> {
                val v = d(0)
                val body = if (a.size > 1) String.format(Locale.US, "%.${d(1).toInt().coerceIn(0, 10)}f", v) else num2str(v)
                if (v > 0) "+$body" else body
            }
            "pct" -> {
                val base = d(1)
                if (base == 0.0) 0.0 else (d(0) - base) / abs(base) * 100.0
            }
            "time" -> {
                val pattern = s(0).ifEmpty { "HH:mm" }
                val ms = if (a.size > 1 && arg(1) != null) toNum(arg(1)).toLong() else ctx.env.nowMs
                runCatching { DateTimeFormatter.ofPattern(pattern, ctx.env.locale).format(Instant.ofEpochMilli(ms).atZone(ctx.env.zone)) }
                    .getOrElse { throw ScriptError("bad time pattern '$pattern'") }
            }
            "days" -> {
                val target = parseDate(s(0), ctx.env) ?: throw ScriptError("days() needs a date like '2027-03-01'")
                ChronoUnit.DAYS.between(ctx.env.zoned.toLocalDate(), target).toDouble()
            }
            "dur" -> dur(d(0))
            "ago" -> ago(ctx.env.nowMs - d(0))
            "ms" -> {
                if (a.isEmpty()) {
                    ctx.env.nowMs.toDouble()
                } else {
                    val raw = s(0)
                    val v = runCatching { LocalDateTime.parse(raw).atZone(ctx.env.zone).toInstant().toEpochMilli() }.getOrNull()
                        ?: runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
                        ?: parseDate(raw, ctx.env)?.atStartOfDay(ctx.env.zone)?.toInstant()?.toEpochMilli()
                        ?: throw ScriptError("ms() can't read '$raw'")
                    v.toDouble()
                }
            }
            "weekday" -> {
                val ms = if (a.isNotEmpty()) toNum(arg(0)).toLong() else ctx.env.nowMs
                Instant.ofEpochMilli(ms).atZone(ctx.env.zone).dayOfWeek.getDisplayName(if (truthy(arg(1))) TextStyle.FULL else TextStyle.SHORT, ctx.env.locale)
            }
            "mix" -> {
                val c1 = parseColor(s(0), ctx.env) ?: 0xFF000000.toInt()
                val c2 = parseColor(s(1), ctx.env) ?: 0xFFFFFFFF.toInt()
                val t = d(2, 0.5).coerceIn(0.0, 1.0)
                fun ch(c: Int, sh: Int) = (c ushr sh) and 0xFF
                fun m(sh: Int) = (ch(c1, sh) + (ch(c2, sh) - ch(c1, sh)) * t).toInt().coerceIn(0, 255)
                hex((m(24) shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0))
            }
            "alpha" -> {
                val c = parseColor(s(0), ctx.env) ?: 0xFFFFFFFF.toInt()
                hex(((d(1, 1.0).coerceIn(0.0, 1.0) * 255).toInt() shl 24) or (c and 0xFFFFFF))
            }
            "hsl" -> hex(hslToArgb(d(0), d(1, 0.7), d(2, 0.5), d(3, 1.0)))
            "rgb" -> hex(
                ((d(3, 1.0).coerceIn(0.0, 1.0) * 255).toInt() shl 24) or
                    (d(0).toInt().coerceIn(0, 255) shl 16) or (d(1).toInt().coerceIn(0, 255) shl 8) or d(2).toInt().coerceIn(0, 255)
            )
            else -> throw ScriptError("unknown function $name()")
        }
    }

    private fun span(len: Int, a: List<Any?>): Pair<Int, Int> {
        fun norm(v: Any?, def: Int): Int {
            if (v == null) return def
            val i = toNum(v).toInt()
            return (if (i < 0) len + i else i).coerceIn(0, len)
        }
        val from = norm(a.getOrNull(1), 0)
        return from to norm(a.getOrNull(2), len).coerceAtLeast(from)
    }

    private fun parseDate(raw: String, env: WidgetEnv): LocalDate? {
        val t = raw.trim()
        runCatching { return LocalDate.parse(t) }
        runCatching { return LocalDateTime.parse(t).toLocalDate() }
        runCatching { return Instant.parse(t).atZone(env.zone).toLocalDate() }
        val n = t.toDoubleOrNull() ?: return null
        return Instant.ofEpochMilli(n.toLong()).atZone(env.zone).toLocalDate()
    }

    private fun dur(msIn: Double): String {
        val total = (abs(msIn) / 1000.0).toLong()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        val sign = if (msIn < 0) "-" else ""
        return if (h > 0) String.format(Locale.US, "%s%d:%02d:%02d", sign, h, m, s) else String.format(Locale.US, "%s%d:%02d", sign, m, s)
    }

    private fun ago(diffMs: Double): String {
        val s = (diffMs / 1000).toLong()
        return when {
            s < 45 -> "just now"
            s < 3600 -> "${(s + 30) / 60}m ago"
            s < 86_400 -> "${s / 3600}h ago"
            else -> "${s / 86_400}d ago"
        }
    }

    private fun compact(v: Double): String {
        val av = abs(v)
        fun f(q: Double, suf: String): String {
            val body = if (q >= 100) String.format(Locale.US, "%.0f", q) else String.format(Locale.US, "%.1f", q).removeSuffix(".0")
            return (if (v < 0) "-" else "") + body + suf
        }
        return when {
            av >= 1e12 -> f(av / 1e12, "T")
            av >= 1e9 -> f(av / 1e9, "B")
            av >= 1e6 -> f(av / 1e6, "M")
            av >= 1e3 -> f(av / 1e3, "K")
            else -> num2str(v)
        }
    }

    fun hslToArgb(hIn: Double, sIn: Double, lIn: Double, aIn: Double = 1.0): Int {
        val h = ((hIn % 360) + 360) % 360 / 360.0
        val s = sIn.coerceIn(0.0, 1.0)
        val l = lIn.coerceIn(0.0, 1.0)
        fun hue(p: Double, q: Double, tIn: Double): Double {
            var t = tIn
            if (t < 0) t += 1.0
            if (t > 1) t -= 1.0
            return when {
                t < 1.0 / 6 -> p + (q - p) * 6 * t
                t < 0.5 -> q
                t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
                else -> p
            }
        }
        val rgbv = if (s == 0.0) {
            Triple(l, l, l)
        } else {
            val q = if (l < 0.5) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            Triple(hue(p, q, h + 1.0 / 3), hue(p, q, h), hue(p, q, h - 1.0 / 3))
        }
        val al = (aIn.coerceIn(0.0, 1.0) * 255).toInt()
        return (al shl 24) or ((rgbv.first * 255).toInt().coerceIn(0, 255) shl 16) or
            ((rgbv.second * 255).toInt().coerceIn(0, 255) shl 8) or (rgbv.third * 255).toInt().coerceIn(0, 255)
    }

    fun hex(argb: Int): String = String.format(Locale.US, "#%08X", argb)

    fun parseColor(raw: String, env: WidgetEnv? = null): Int? {
        val s = raw.trim().lowercase(Locale.ROOT)
        if (s.isEmpty()) return null
        return when (s) {
            "accent" -> env?.let { parseColor(it.accent) }
            "white" -> 0xFFFFFFFF.toInt()
            "black" -> 0xFF000000.toInt()
            "transparent", "none" -> 0
            "red" -> 0xFFE51400.toInt()
            "green" -> 0xFF339933.toInt()
            "blue" -> 0xFF1BA1E2.toInt()
            "orange" -> 0xFFF09609.toInt()
            "yellow" -> 0xFFE3C800.toInt()
            "purple" -> 0xFFA200FF.toInt()
            "pink" -> 0xFFE671B8.toInt()
            "gray", "grey" -> 0xFF8E8E93.toInt()
            else -> {
                val h = s.removePrefix("#")
                if (!h.all { it.isDigit() || it in 'a'..'f' }) return null
                when (h.length) {
                    3 -> h.map { "$it$it".toInt(16) }.let { (0xFF shl 24) or (it[0] shl 16) or (it[1] shl 8) or it[2] }
                    4 -> h.map { "$it$it".toInt(16) }.let { (it[0] shl 24) or (it[1] shl 16) or (it[2] shl 8) or it[3] }
                    6 -> (0xFF shl 24) or h.toLong(16).toInt()
                    8 -> h.toLong(16).toInt()
                    else -> null
                }
            }
        }
    }

    fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Double -> v != 0.0 && !v.isNaN()
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty() && v != "false" && v != "0"
        is List<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }

    fun numOrNull(v: Any?): Double? = when (v) {
        is Double -> v.takeIf { !it.isNaN() && !it.isInfinite() }
        is Number -> v.toDouble()
        is Boolean -> if (v) 1.0 else 0.0
        is String -> v.trim().removeSuffix("%").replace(",", "").toDoubleOrNull()
        else -> null
    }

    fun toNum(v: Any?): Double = numOrNull(v) ?: 0.0

    fun num2str(dv: Double): String {
        if (dv.isNaN() || dv.isInfinite()) return "0"
        val ad = abs(dv)
        if (dv == floor(dv) && ad < 1e15) return dv.toLong().toString()
        val s = when {
            ad >= 1000 -> String.format(Locale.US, "%.2f", dv)
            ad >= 1 -> String.format(Locale.US, "%.3f", dv)
            else -> String.format(Locale.US, "%.5f", dv)
        }
        return s.trimEnd('0').trimEnd('.')
    }

    fun str(v: Any?): String = when (v) {
        null -> ""
        is String -> v
        is Number -> num2str(v.toDouble())
        is Boolean -> v.toString()
        is List<*>, is Map<*, *> -> toJsonString(v)
        is ScriptFn -> "fn"
        else -> v.toString()
    }

    fun type(v: Any?): String = when (v) {
        null -> "null"
        is String -> "string"
        is Number -> "number"
        is Boolean -> "bool"
        is List<*> -> "list"
        is Map<*, *> -> "map"
        else -> "fn"
    }

    private fun looseEq(a: Any?, b: Any?): Boolean {
        if (a == null || b == null) return a == b
        if (a is Number || b is Number) {
            val p = numOrNull(a)
            val q = numOrNull(b)
            if (p != null && q != null) return p == q
        }
        if (a is Boolean || b is Boolean) return truthy(a) == truthy(b)
        return a == b
    }

    private fun order(a: Any?, b: Any?): Int {
        val p = numOrNull(a)
        val q = numOrNull(b)
        if (p != null && q != null) return p.compareTo(q)
        return str(a).compareTo(str(b))
    }

    fun copyValue(v: Any?): Any? = when (v) {
        is Map<*, *> -> LinkedHashMap<String, Any?>().apply { v.forEach { (k, item) -> put(k.toString(), copyValue(item)) } }
        is List<*> -> ArrayList<Any?>(v.size).apply { v.forEach { add(copyValue(it)) } }
        is Int -> v.toDouble()
        is Long -> v.toDouble()
        is Float -> v.toDouble()
        else -> v
    }

    fun toJsonString(v: Any?): String {
        val sb = StringBuilder()
        writeJson(v, sb)
        return sb.toString()
    }

    private fun writeJson(v: Any?, sb: StringBuilder) {
        when (v) {
            null -> sb.append("null")
            is String -> {
                sb.append('"')
                for (c in v) {
                    when (c) {
                        '"' -> sb.append("\\\"")
                        '\\' -> sb.append("\\\\")
                        '\n' -> sb.append("\\n")
                        '\r' -> sb.append("\\r")
                        '\t' -> sb.append("\\t")
                        else -> if (c < ' ') sb.append(String.format(Locale.US, "\\u%04x", c.code)) else sb.append(c)
                    }
                }
                sb.append('"')
            }
            is Boolean -> sb.append(v)
            is Number -> sb.append(num2str(v.toDouble()))
            is List<*> -> {
                sb.append('[')
                v.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    writeJson(item, sb)
                }
                sb.append(']')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, item) in v) {
                    if (!first) sb.append(',')
                    first = false
                    writeJson(k.toString(), sb)
                    sb.append(':')
                    writeJson(item, sb)
                }
                sb.append('}')
            }
            else -> writeJson(v.toString(), sb)
        }
    }

    fun fromJsonString(raw: String): Any? {
        val t = raw.trim()
        return runCatching {
            when {
                t.startsWith("{") -> fromJson(org.json.JSONObject(t))
                t.startsWith("[") -> fromJson(org.json.JSONArray(t))
                else -> fromJson(org.json.JSONTokener(t).nextValue())
            }
        }.getOrElse { t }
    }

    fun fromJson(v: Any?): Any? = when (v) {
        null, org.json.JSONObject.NULL -> null
        is org.json.JSONObject -> LinkedHashMap<String, Any?>().apply {
            val it = v.keys()
            while (it.hasNext()) {
                val k = it.next()
                put(k, fromJson(v.opt(k)))
            }
        }
        is org.json.JSONArray -> ArrayList<Any?>(v.length()).apply {
            for (i in 0 until v.length()) add(fromJson(v.opt(i)))
        }
        is Number -> v.toDouble()
        is Boolean -> v
        else -> v.toString()
    }
}
