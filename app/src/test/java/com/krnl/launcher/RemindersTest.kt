package com.krnl.launcher

import com.krnl.launcher.domain.Reminder
import com.krnl.launcher.domain.ReminderLogic
import com.krnl.launcher.domain.WhenParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class RemindersTest {

    private val now = LocalDateTime.of(2026, 12, 9, 15, 10)

    private fun at(input: String) = WhenParser.parse(input, now)

    @Test
    fun relativeMinutesAndHours() {
        assertEquals(now.plusMinutes(20), at("drink water in 20 min").at)
        assertEquals("drink water", at("drink water in 20 min").text)
        assertEquals(now.plusHours(2), at("in 2 hours stretch").at)
        assertEquals(now.plusHours(1), at("call back in an hour").at)
        assertEquals(now.plusMinutes(30), at("tea in half an hour").at)
    }

    @Test
    fun clockTimes() {
        assertEquals(LocalDateTime.of(2026, 12, 9, 18, 0), at("call mom at 6pm").at)
        assertEquals("call mom", at("call mom at 6pm").text)
        assertEquals(LocalDateTime.of(2026, 12, 9, 18, 30), at("gym 6:30 pm").at)
        assertEquals(LocalDateTime.of(2026, 12, 9, 18, 0), at("study at 6").at)
        assertEquals(LocalDateTime.of(2026, 12, 10, 9, 0), at("exam 9am").at)
        assertEquals(LocalDateTime.of(2026, 12, 9, 21, 15), at("meds 21:15").at)
    }

    @Test
    fun daysAndParts() {
        assertEquals(LocalDateTime.of(2026, 12, 10, 9, 0), at("pay rent tomorrow").at)
        assertEquals("pay rent", at("pay rent tomorrow").text)
        assertEquals(LocalDateTime.of(2026, 12, 10, 19, 0), at("tomorrow at 7 pm dinner").at)
        assertEquals(LocalDateTime.of(2026, 12, 9, 20, 0), at("call dad tonight").at)
        assertEquals(LocalDateTime.of(2026, 12, 10, 9, 0), at("run this morning").at)
        assertEquals(LocalDateTime.of(2026, 12, 9, 18, 0), at("this evening groceries").at)
        assertEquals(LocalDateTime.of(2026, 12, 11, 9, 0), at("submit form on friday").at)
        assertEquals(LocalDateTime.of(2026, 12, 16, 9, 0), at("standup on wednesday").at)
        assertEquals(LocalDateTime.of(2026, 12, 16, 9, 0), at("standup wednesday at 9am").at)
        assertEquals(LocalDateTime.of(2026, 12, 9, 19, 0), at("dinner wednesday at 7").at)
        assertEquals(LocalDateTime.of(2026, 12, 9, 19, 0), at("tonight at 7").at)
    }

    @Test
    fun leadingWordsAndNoTime() {
        assertEquals("buy milk", at("remind me to buy milk at 8 pm").text)
        val none = at("buy 2 eggs")
        assertNull(none.at)
        assertEquals("buy 2 eggs", none.text)
    }

    @Test
    fun encodeRoundTripAndOrdering() {
        val list = ReminderLogic.add(
            ReminderLogic.add(emptyList(), Reminder("b", "second", 200L)),
            Reminder("a", "first", 100L)
        )
        assertEquals(listOf("a", "b"), list.map { it.id })
        assertEquals(list, ReminderLogic.decode(ReminderLogic.encode(list)))
        assertEquals(listOf("b"), ReminderLogic.remove(list, "a").map { it.id })
        assertEquals(listOf("b"), ReminderLogic.upcoming(list, 150L).map { it.id })
        assertEquals(listOf("a"), ReminderLogic.overdue(list, 150L).map { it.id })
    }
}
