package com.krnl.launcher

import com.krnl.launcher.ai.ChatHistoryCodec
import com.krnl.launcher.ai.ChatLine
import com.krnl.launcher.ai.ChatThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryTest {

    @Test
    fun titleFromTrimsAndTruncates() {
        assertEquals("new chat", ChatHistoryCodec.titleFrom("   \n  "))
        assertEquals("check weather in hyderabad", ChatHistoryCodec.titleFrom("  check   weather\nin hyderabad "))
        val long = "a".repeat(80)
        val titled = ChatHistoryCodec.titleFrom(long)
        assertEquals(52, titled.length)
        assertTrue(titled.endsWith("…"))
    }

    @Test
    fun encodeDecodeRoundTripSortsNewestFirst() {
        val older = ChatThread(
            id = "t1",
            agent = "claude",
            title = "first chat",
            sessionId = "sess-1",
            model = "sonnet",
            updatedAtMs = 1000L,
            lines = listOf(ChatLine('u', "hi"), ChatLine('a', "hello"))
        )
        val newer = ChatThread(
            id = "t2",
            agent = "antigravity",
            title = "second chat",
            sessionId = "conv-2",
            model = "gemini-2.5-pro",
            updatedAtMs = 2000L,
            lines = listOf(ChatLine('u', "ping"), ChatLine('t', "looking"), ChatLine('a', "pong"))
        )
        val decoded = ChatHistoryCodec.decodeThreads(ChatHistoryCodec.encodeThreads(listOf(older, newer)))
        assertEquals(listOf(newer, older), decoded)
    }

    @Test
    fun capsThreadsAndLines() {
        val manyLines = (1..300).map { ChatLine('u', "line $it") }
        val manyThreads = (1..55).map { i ->
            ChatThread("t$i", "claude", "chat $i", updatedAtMs = i.toLong(), lines = manyLines)
        }
        val decoded = ChatHistoryCodec.decodeThreads(ChatHistoryCodec.encodeThreads(manyThreads))
        assertEquals(ChatHistoryCodec.MAX_THREADS, decoded.size)
        assertEquals("t55", decoded.first().id)
        assertEquals(ChatHistoryCodec.MAX_LINES, decoded.first().lines.size)
        assertEquals("line 300", decoded.first().lines.last().text)
    }

    @Test
    fun trimLinesDropsOldestToolTracesFirst() {
        val lines = buildList {
            add(ChatLine('u', "first prompt"))
            repeat(10) { i -> add(ChatLine('t', "tool $i")) }
            add(ChatLine('a', "final answer"))
        }
        val trimmed = ChatHistoryCodec.trimLines(lines, max = 5)
        assertEquals(5, trimmed.size)
        assertEquals(ChatLine('u', "first prompt"), trimmed.first())
        assertEquals(ChatLine('a', "final answer"), trimmed.last())
        assertEquals(listOf("tool 7", "tool 8", "tool 9"), trimmed.filter { it.role == 't' }.map { it.text })
    }

    @Test
    fun parseModelListPrependsDefaultAndDeduplicates() {
        val parsed = ChatHistoryCodec.parseModelList("antigravity", "gemini-2.5-pro,gemini-2.5-flash,gemini-2.5-pro")
        assertEquals(3, parsed.size)
        assertEquals("", parsed[0].id)
        assertEquals("default", parsed[0].label)
        assertEquals("gemini-2.5-pro", parsed[1].id)
        assertEquals("gemini 2.5 pro", parsed[1].label)
        assertEquals("gemini-2.5-flash", parsed[2].id)
    }

    @Test
    fun onlyTheLastCardPerWidgetIsKept() {
        val lines = listOf(
            ChatLine('u', "make a monitor"),
            ChatLine('w', "mon"),
            ChatLine('t', "fixing colours"),
            ChatLine('w', "mon"),
            ChatLine('w', "other"),
            ChatLine('a', "done")
        )
        val kept = ChatHistoryCodec.oneCardPerWidget(lines)
        assertEquals(listOf('u', 't', 'w', 'w', 'a'), kept.map { it.role })
        assertEquals(listOf("mon", "other"), kept.filter { it.role == 'w' }.map { it.text })
    }
}
