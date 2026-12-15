package com.krnl.launcher

import com.krnl.launcher.domain.CustomWidgetCodec
import com.krnl.launcher.domain.CustomWidgetKeys
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.TileSize
import com.krnl.launcher.domain.WidgetLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class CustomWidgetTest {

    @Test
    fun parseAndRoundTripRichWidget() {
        val raw = """
            {
              "id": "Water Tracker!",
              "title": "Water",
              "size": "wide",
              "bgGradient": ["#0F172A", "#1E293B"],
              "bgAngle": 120,
              "onTap": "increment",
              "counter": 3,
              "counterMax": 8,
              "vars": {"unit": "cups"},
              "layers": [
                {"type":"arc","cx":0.5,"cy":0.5,"r":0.35,"sweepExpr":"counter","stroke":"#38BDF8","strokeWidth":0.06},
                {"type":"path","points":[[0.1,0.8],[0.5,0.4],[0.9,0.2]],"stroke":"#34D399"},
                {"type":"bars","x":0.1,"y":0.6,"w":0.8,"h":0.3,"values":[0.2,0.5,1.0],"color":"#F59E0B"},
                {"type":"text","text":"{{counter}}/{{counterMax}} {{var:unit}}","x":0.5,"y":0.4,"align":"center","size":0.22}
              ]
            }
        """.trimIndent()

        val parsed = CustomWidgetCodec.parseSingle(raw, nowMs = 12345L)
        assertNotNull(parsed)
        parsed!!
        assertEquals("water_tracker", parsed.id)
        assertEquals("cw:water_tracker", parsed.tileKey)
        assertEquals(TileSize.WIDE, parsed.size)
        assertEquals(2, parsed.bgGradient.size)
        assertEquals(4, parsed.layers.size)
        assertEquals(3, parsed.layers[1].points.size)
        assertEquals(3, parsed.layers[2].values.size)
        assertFalse(parsed.needsClockTick())

        val encoded = CustomWidgetCodec.encodeList(listOf(parsed))
        val decoded = CustomWidgetCodec.decodeList(encoded)
        assertEquals(1, decoded.size)
        assertEquals(parsed, decoded.first())
    }

    @Test
    fun tapActionsUpdateCounterAndToggle() {
        val w = CustomWidgetSpec(id = "c", title = "C", onTap = "increment", counter = 7, counterMax = 8)
        val w8 = CustomWidgetCodec.applyTapAction(w)!!
        assertEquals(8, w8.counter)
        val w0 = CustomWidgetCodec.applyTapAction(w8)!!
        assertEquals(0, w0.counter)

        val t = CustomWidgetSpec(id = "t", title = "T", onTap = "toggle", toggled = false)
        assertTrue(CustomWidgetCodec.applyTapAction(t)!!.toggled)
    }

    @Test
    fun resolvesLiveTokensAndClockTick() {
        val spec = CustomWidgetSpec(
            id = "clk",
            title = "Clock",
            counter = 6,
            counterMax = 8,
            toggled = true,
            vars = mapOf("goal" to "Exam"),
            layers = listOf(WidgetLayer(type = "text", text = "{{time24}}"))
        )
        assertTrue(spec.needsClockTick())
        val now = LocalDateTime.of(2026, 12, 15, 9, 5, 42)
        val text = CustomWidgetCodec.resolveTokens(
            "{{time24}} {{battery}} {{counter}}/{{counterMax}} ({{counterPct}}) {{toggle:ACTIVE:IDLE}} {{var:goal}} {{countdown:2027-03-01}}d",
            spec,
            now = now,
            batPct = 82,
            charging = false
        )
        assertEquals("09:05 82% 6/8 (75%) ACTIVE Exam 76d", text)
        assertEquals(76L, CustomWidgetCodec.daysUntil("2027-03-01", LocalDate.of(2026, 12, 15)))
        assertTrue(CustomWidgetKeys.isCustom("cw:clk"))
        assertEquals("clk", CustomWidgetKeys.idOf("cw:clk"))
    }

    @Test
    fun appliesFetchedJsonWithPathsComputedExpressionsAndSeries() {
        val spec = CustomWidgetSpec(
            id = "live",
            title = "Live",
            dataUrl = "https://example.com/api",
            dataMap = mapOf(
                "val" to "data.items.0.current",
                "prev" to "data.items.0.previous",
                "last" to "data.series.-1",
                "pct" to "=pct(val,prev)",
                "diff" to "=diff(val,prev)",
                "series" to "data.series"
            ),
            refreshMins = 10
        )
        val body = """{"data":{"items":[{"current":110.5,"previous":100.0}],"series":[10,20,30,50]}}"""
        val updated = CustomWidgetCodec.applyFetchedJson(spec, body, nowMs = 999L)
        assertNotNull(updated)
        updated!!
        assertEquals("110.50", updated.vars["val"])
        assertEquals("100", updated.vars["prev"])
        assertEquals("50", updated.vars["last"])
        assertEquals("+10.50%", updated.vars["pct"])
        assertEquals("+10.50", updated.vars["diff"])
        val series = CustomWidgetCodec.parseSeries(updated.vars["series"])
        assertEquals(listOf(0f, 0.25f, 0.5f, 1f), series)
        assertEquals(999L, updated.lastFetchMs)
    }
}
