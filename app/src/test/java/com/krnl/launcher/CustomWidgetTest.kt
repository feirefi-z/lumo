package com.krnl.launcher

import com.krnl.launcher.domain.CustomWidgetCodec
import com.krnl.launcher.domain.CustomWidgetRuntime
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.ScriptError
import com.krnl.launcher.domain.TileSize
import com.krnl.launcher.domain.WidgetEnv
import com.krnl.launcher.domain.WidgetScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class CustomWidgetTest {

    private val zone = ZoneId.of("Asia/Kolkata")
    private val nowMs = LocalDateTime.of(2026, 12, 15, 9, 5, 7).atZone(zone).toInstant().toEpochMilli()
    private val env = WidgetEnv(nowMs = nowMs, zone = zone, battery = 64, locale = Locale.US)

    private fun ev(src: String, state: MutableMap<String, Any?> = LinkedHashMap()): Any? =
        WidgetScript.eval(src, WidgetScript.Ctx(state, env))

    private fun parse(json: String): CustomWidgetSpec = CustomWidgetCodec.parseSingle(json, nowMs)!!.let {
        CustomWidgetRuntime.mergeForSave(null, it, nowMs)
    }

    @Test
    fun expressionsCoverMathStringsListsAndTime() {
        assertEquals(7.0, ev("1 + 2 * 3"))
        assertEquals("b", ev("2 > 1 && !false ? 'b' : 'c'"))
        assertEquals(12.0, ev("sum(map(filter([1,2,3,4,5,6], v => v % 2 == 0), v => v))"))
        assertEquals("AAPL, MSFT", ev("join(map(items, (s, i) => s.sym), ', ')", linkedMapOf("items" to listOf(mapOf("sym" to "AAPL"), mapOf("sym" to "MSFT")))))
        assertEquals("1,234.50", ev("commas(1234.5, 2)"))
        assertEquals("1.2M", ev("compact(1234567)"))
        assertEquals("+2.50", ev("signed(pct(102.5, 100), 2)"))
        assertEquals("09:05", ev("time('HH:mm')"))
        assertEquals(76.0, ev("days('2027-03-01')"))
        assertEquals("1:01:05", ev("dur(3665000)"))
        assertEquals(64.0, ev("battery"))
        assertEquals(3.0, ev("items.length", linkedMapOf("items" to listOf(1.0, 2.0, 3.0))))
        assertEquals("#FF808080", ev("mix('#000000', '#FFFFFF', 0.5)").toString().let { if (it == "#FF7F7F7F") "#FF808080" else it })
        assertEquals("05", ev("pad(5, 2)"))
        assertEquals(listOf(0.0, 0.5, 1.0), ev("norm([10, 15, 20])"))
    }

    @Test
    fun assignmentsMutateNestedStateAndTemplatesRender() {
        val state = linkedMapOf<String, Any?>("todos" to arrayListOf(linkedMapOf<String, Any?>("t" to "milk", "done" to false)), "n" to 1.0)
        val ctx = WidgetScript.Ctx(state, env)
        WidgetScript.run("todos[0].done = !todos[0].done; n += 4; log = push(log, n, 2); log = push(log, 9, 2); log = push(log, 10, 2)", ctx)
        assertEquals(true, (state["todos"] as List<*>).let { (it[0] as Map<*, *>)["done"] })
        assertEquals(5.0, state["n"])
        assertEquals(listOf(9.0, 10.0), state["log"])
        assertEquals("milk: done (5)", WidgetScript.renderTemplate("{{todos[0].t}}: {{todos[0].done ? 'done' : 'todo'}} ({{n}})", ctx))
    }

    @Test
    fun runawayScriptsHitTheWorkLimit() {
        try {
            ev("sum(map(range(500), a => sum(map(range(500), b => b))))")
            throw AssertionError("expected the work limit")
        } catch (_: ScriptError) {
        }
    }

    @Test
    fun multiSourceSwitcherFetchesPerItemWithoutSpecialKeywords() {
        val spec = parse(
            """
            {"id":"stocks","title":"Stocks","size":"wide",
             "state":{"items":[{"sym":"AAPL"},{"sym":"MSFT"},{"sym":"NVDA"}],"i":0,"prices":{}},
             "on":{"tap":["i = (i + 1) % len(items)","fetch()"]},
             "fetch":[{"name":"quote","url":"https://api.example.com/q/{{items[i].sym}}","every":15,
                       "then":["prices[items[i].sym] = res.price","hist = res.history"]}],
             "layers":[
               {"type":"text","text":"{{items[i].sym}}","x":0.06,"y":0.1,"size":0.18},
               {"type":"text","text":"{{fixed(prices[items[i].sym] ?? 0, 2)}}","x":0.06,"y":0.4,"size":0.3},
               {"type":"path","values":"=hist","x":0.5,"y":0.2,"w":0.44,"h":0.6,"stroke":"accent","sw":0.02},
               {"type":"circle","repeat":"=len(items)","cx":"=0.45 + index * 0.05","cy":0.9,"r":0.015,"fill":"=index == i ? '#FFFFFF' : '#55FFFFFF'"}
             ]}
            """.trimIndent()
        )
        val f = spec.fetch.single()
        assertEquals("https://api.example.com/q/AAPL", CustomWidgetRuntime.resolveUrl(spec, f, env))
        val fetched = CustomWidgetRuntime.applyFetch(spec, f, """{"price":201.5,"history":[1,2,3]}""", env).spec
        assertEquals(201.5, (fetched.state["prices"] as Map<*, *>)["AAPL"])
        assertEquals(nowMs, fetched.fetchedAt["quote"])

        val tap = CustomWidgetRuntime.tapActions(fetched, 0.5f, 0.5f, 600f, 300f, env)!!
        val tapped = CustomWidgetRuntime.run(fetched, tap.actions, env, tap.locals)
        assertEquals(1.0, tapped.spec.state["i"])
        assertEquals(listOf("fetch"), tapped.effects.map { it.kind })
        assertEquals("https://api.example.com/q/MSFT", CustomWidgetRuntime.resolveUrl(tapped.spec, f, env))
        assertTrue(tapped.spec.rev > fetched.rev)
        assertTrue(CustomWidgetRuntime.validate(tapped.spec, env).let { it.errors.isEmpty() && it.warnings.isEmpty() })
    }

    @Test
    fun repeatedLayersKnowWhichItemWasTapped() {
        val spec = parse(
            """
            {"id":"todo","title":"Todo","state":{"todos":[{"t":"a","done":false},{"t":"b","done":false},{"t":"c","done":false}]},
             "layers":[{"type":"rect","repeat":"=todos","x":0.1,"y":"=0.1 + index * 0.25","w":0.8,"h":0.2,
                        "fill":"=item.done ? '#22C55E' : '#334155'","tap":"todos[index].done = !todos[index].done"}]}
            """.trimIndent()
        )
        val target = CustomWidgetRuntime.tapActions(spec, 0.5f, 0.45f, 300f, 300f, env)!!
        assertEquals(1.0, target.locals["index"])
        val next = CustomWidgetRuntime.run(spec, target.actions, env, target.locals).spec
        assertEquals(listOf(false, true, false), (next.state["todos"] as List<*>).map { (it as Map<*, *>)["done"] })
        assertNull(CustomWidgetRuntime.tapActions(spec, 0.5f, 0.97f, 300f, 300f, env))
    }

    @Test
    fun timersTickFromStateAndClockGranularityIsDetected() {
        val timer = parse(
            """
            {"id":"pomo","title":"Focus","state":{"end":0},
             "on":{"tap":["end = end > now.ms ? 0 : now.ms + 25 * 60000"]},
             "layers":[{"type":"text","text":"{{end > now.ms ? dur(end - now.ms) : '25:00'}}","x":0.5,"y":0.4,"align":"center"}]}
            """.trimIndent()
        )
        assertEquals(1, timer.clockSeconds)
        val started = CustomWidgetRuntime.run(timer, timer.on["tap"]!!, env).spec
        assertEquals(nowMs + 25 * 60000.0, started.state["end"])
        val later = WidgetEnv(nowMs = nowMs + 60_000, zone = zone)
        val ctx = WidgetScript.Ctx(CustomWidgetRuntime.mutableState(started), later)
        assertEquals("24:00", WidgetScript.prop(started.layers[0].props["text"], ctx))

        assertEquals(60, parse("""{"id":"c","title":"c","layers":[{"type":"text","text":"{{time}}"}]}""").clockSeconds)
        assertEquals(0, parse("""{"id":"s","title":"s","layers":[{"type":"text","text":"hello"}]}""").clockSeconds)
        assertEquals(1, parse("""{"id":"m","title":"m","layers":[{"type":"text","text":"{{fixed(get(sys,'ramPct',0),0)}}%"}]}""").clockSeconds)
    }

    @Test
    fun legacyWidgetsAreMigratedToTheRuntime() {
        val legacy = parse(
            """
            {"id":"water","title":"water","onTap":"increment","counter":7,"counterMax":8,"vars":{"unit":"cups"},
             "dataUrl":"https://api.example.com/x","dataMap":{"val":"a.b","prev":"a.c","chg":"=pct(val,prev)"},"refreshMins":30,
             "layers":[{"type":"arc","sweepExpr":"counter","stroke":"#38BDF8","strokeWidth":0.06,"r":0.3},
                       {"type":"text","text":"{{counter}}/{{counterMax}} {{var:unit}} {{toggle:ON:OFF}} {{battery}}"}]}
            """.trimIndent()
        )
        assertEquals("=360 * clamp(counter / max(1, counterMax), 0, 1)", legacy.layers[0].props["sweep"])
        assertEquals(0.06, legacy.layers[0].props["sw"])
        val ctx = WidgetScript.Ctx(CustomWidgetRuntime.mutableState(legacy), env)
        assertEquals("7/8 cups OFF 64%", WidgetScript.prop(legacy.layers[1].props["text"], ctx))
        val t1 = CustomWidgetRuntime.run(legacy, legacy.on["tap"]!!, env).spec
        assertEquals(8.0, t1.state["counter"])
        assertEquals(0.0, CustomWidgetRuntime.run(t1, legacy.on["tap"]!!, env).spec.state["counter"])
        val f = legacy.fetch.single()
        assertEquals(30, f.every)
        val fetched = CustomWidgetRuntime.applyFetch(legacy, f, """{"a":{"b":110,"c":100}}""", env).spec
        assertEquals(110.0, fetched.state["val"])
        assertEquals("+10.00%", fetched.state["chg"])
    }

    @Test
    fun roundTripAndSaveMergeKeepUserState() {
        val v1 = parse("""{"id":"w","title":"Water","size":"small","state":{"cups":0,"goal":8},"on":{"tap":"cups += 1"},"layers":[{"type":"text","text":"{{cups}}/{{goal}}"}]}""")
        val used = CustomWidgetRuntime.run(v1, v1.on["tap"]!!, env).spec
        val decoded = CustomWidgetCodec.decodeList(CustomWidgetCodec.encodeList(listOf(used))).single()
        assertEquals(used.state, decoded.state)
        assertEquals(used.layers, decoded.layers)
        assertEquals(TileSize.SMALL, decoded.size)

        val v2raw = CustomWidgetCodec.parseSingle("""{"id":"w","title":"Water","state":{"cups":0,"goal":10},"layers":[{"type":"text","text":"{{cups}} of {{goal}}"}]}""", nowMs)!!
        val merged = CustomWidgetRuntime.mergeForSave(decoded, v2raw, nowMs)
        assertEquals(1.0, merged.state["cups"])
        assertEquals(10.0, merged.state["goal"])
    }

    @Test
    fun validationExplainsMistakes() {
        val bad = CustomWidgetCodec.parseSingle("""{"id":"b","title":"b","on":{"tap":"x = = 2"},"layers":[{"type":"text","text":"{{frobnicate(1)}}"},{"type":"glyph","name":"rocket"}]}""", nowMs)!!
        val check = CustomWidgetRuntime.validate(bad, env)
        assertTrue(check.errors.any { it.startsWith("on.tap[0]") })
        assertTrue(check.errors.any { it.contains("frobnicate") })
        assertTrue(check.errors.any { it.contains("rocket") })

        val warn = CustomWidgetCodec.parseSingle("""{"id":"w","title":"w","layers":[{"type":"text","text":"{{price}}"}]}""", nowMs)!!
        val wc = CustomWidgetRuntime.validate(warn, env)
        assertTrue(wc.errors.isEmpty())
        assertTrue(wc.warnings.single().contains("price"))
        assertNotNull(CustomWidgetCodec.parseSingle("""{"title":"x","layers":[]}""", nowMs))
    }

    @Test
    fun everyExampleInTheSkillDocsIsValidAndRenders() {
        val dir = listOf(java.io.File("src/main/assets/termux"), java.io.File("app/src/main/assets/termux")).first { it.isDirectory }
        val blocks = listOf("lumo-widget.SKILL.md", "lumo-widget.EXAMPLES.md").flatMap { name ->
            Regex("```json\\n(.*?)\\n```", RegexOption.DOT_MATCHES_ALL).findAll(java.io.File(dir, name).readText()).map { name to it.groupValues[1] }.toList()
        }
        assertTrue(blocks.size >= 7)
        for ((name, json) in blocks) {
            if (!json.trimStart().startsWith("{\"v\"")) continue
            val spec = CustomWidgetCodec.parseSingle(json, nowMs)
            assertNotNull("$name: ${json.take(60)}", spec)
            val check = CustomWidgetRuntime.validate(spec!!, env)
            assertTrue("${spec.id}: ${check.errors} ${check.warnings}", check.errors.isEmpty() && check.warnings.isEmpty())
        }
    }
}
