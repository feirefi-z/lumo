package com.krnl.launcher.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

data class Reminder(val id: String, val text: String, val atMs: Long)

object ReminderLogic {

    const val MAX = 100
    const val MAX_CHARS = 280
    private const val SEP_REC = "\u001E"
    private const val SEP_FIELD = "\u001F"

    fun add(list: List<Reminder>, r: Reminder): List<Reminder> =
        (list.filterNot { it.id == r.id } + r.copy(text = r.text.take(MAX_CHARS))).sortedBy { it.atMs }.takeLast(MAX)

    fun remove(list: List<Reminder>, id: String): List<Reminder> = list.filterNot { it.id == id }

    fun upcoming(list: List<Reminder>, nowMs: Long): List<Reminder> = list.filter { it.atMs >= nowMs }.sortedBy { it.atMs }

    fun overdue(list: List<Reminder>, nowMs: Long): List<Reminder> = list.filter { it.atMs < nowMs }.sortedByDescending { it.atMs }

    fun encode(list: List<Reminder>): String =
        list.take(MAX).joinToString(SEP_REC) { r ->
            val safe = r.text.replace(SEP_REC, "").replace(SEP_FIELD, "")
            "${r.id}$SEP_FIELD${r.atMs}$SEP_FIELD$safe"
        }

    fun decode(raw: String?): List<Reminder> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(SEP_REC).mapNotNull { rec ->
            val p = rec.split(SEP_FIELD, limit = 3)
            if (p.size < 3 || p[0].isBlank()) return@mapNotNull null
            val at = p[1].toLongOrNull() ?: return@mapNotNull null
            Reminder(p[0], p[2].take(MAX_CHARS), at)
        }.sortedBy { it.atMs }
    }

    fun whenLabel(atMs: Long, now: LocalDateTime, zone: ZoneId, h24: Boolean): String {
        val at = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(atMs), zone)
        val time = timeLabel(at.toLocalTime(), h24)
        val days = java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
        val day = when (days) {
            0L -> "today"
            1L -> "tomorrow"
            -1L -> "yesterday"
            in 2L..6L -> at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()).lowercase(Locale.getDefault())
            else -> "${at.dayOfMonth} ${at.month.getDisplayName(TextStyle.SHORT, Locale.getDefault()).lowercase(Locale.getDefault())}"
        }
        return "$day · $time"
    }

    fun timeLabel(t: LocalTime, h24: Boolean): String =
        if (h24) "%d:%02d".format(t.hour, t.minute)
        else "%d:%02d %s".format((t.hour + 11) % 12 + 1, t.minute, if (t.hour < 12) "am" else "pm")
}

object WhenParser {

    data class Parsed(val text: String, val at: LocalDateTime?)

    private val relRe = Regex("""\bin\s+(\d{1,3}|an?|half\s+an?)\s*(m|mins?|minutes?|h|hrs?|hours?)\b""", RegexOption.IGNORE_CASE)
    private val clockRe = Regex("""\b(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)(?=\s|$|[.,!?])""", RegexOption.IGNORE_CASE)
    private val colonRe = Regex("""\b(?:at\s+)?(\d{1,2}):(\d{2})\b""", RegexOption.IGNORE_CASE)
    private val atRe = Regex("""\bat\s+(\d{1,2})\b""", RegexOption.IGNORE_CASE)
    private val partRe = Regex("""\b(this\s+)?(morning|afternoon|evening|tonight|night|noon|midday|midnight)\b""", RegexOption.IGNORE_CASE)
    private val dayRe = Regex("""\b(today|tomorrow|tmrw|tmr|day\s+after\s+tomorrow)\b""", RegexOption.IGNORE_CASE)
    private val weekdayRe = Regex("""\b(?:on\s+|next\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)\b""", RegexOption.IGNORE_CASE)
    private val leadRe = Regex("""^\s*(remind\s+me\s+(to\s+)?|reminder\s*:?\s*|to\s+)""", RegexOption.IGNORE_CASE)

    fun parse(input: String, now: LocalDateTime): Parsed {
        var text = input
        fun cut(r: MatchResult) {
            text = text.replaceRange(r.range, " ")
        }

        relRe.find(text)?.let { m ->
            val n = when {
                m.groupValues[1].lowercase().startsWith("half") -> -1
                m.groupValues[1].lowercase().startsWith("a") -> 1
                else -> m.groupValues[1].toInt()
            }
            val unit = m.groupValues[2].lowercase()
            val hours = unit.startsWith("h")
            val at = when {
                n == -1 -> now.plusMinutes(30)
                hours -> now.plusHours(n.toLong())
                else -> now.plusMinutes(n.toLong())
            }
            cut(m)
            return Parsed(clean(text), at.withSecond(0).withNano(0))
        }

        var date: LocalDate? = null
        var fromWeekday = false
        dayRe.find(text)?.let { m ->
            val w = m.groupValues[1].lowercase()
            date = when {
                w == "today" -> now.toLocalDate()
                w.startsWith("day") -> now.toLocalDate().plusDays(2)
                else -> now.toLocalDate().plusDays(1)
            }
            cut(m)
        }
        if (date == null) {
            weekdayRe.find(text)?.let { m ->
                val dow = weekday(m.groupValues[1].lowercase())
                if (dow != null) {
                    var d = now.toLocalDate()
                    val forceNext = m.value.lowercase().startsWith("next")
                    var add = (dow.value - d.dayOfWeek.value + 7) % 7
                    if (add == 0 && forceNext) add = 7
                    d = d.plusDays(add.toLong())
                    date = d
                    fromWeekday = true
                    cut(m)
                }
            }
        }

        var time: LocalTime? = null
        var ambiguous = false
        clockRe.find(text)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val pm = m.groupValues[3].lowercase().startsWith("p")
            if (h in 1..12 && min in 0..59) {
                if (h == 12) h = 0
                if (pm) h += 12
                time = LocalTime.of(h, min)
                cut(m)
            }
        }
        if (time == null) {
            colonRe.find(text)?.let { m ->
                val h = m.groupValues[1].toInt()
                val min = m.groupValues[2].toInt()
                if (h in 0..23 && min in 0..59) {
                    time = LocalTime.of(h, min)
                    ambiguous = h in 1..11
                    cut(m)
                }
            }
        }
        if (time == null) {
            atRe.find(text)?.let { m ->
                val h = m.groupValues[1].toInt()
                if (h in 0..23) {
                    time = LocalTime.of(h, 0)
                    ambiguous = h in 1..11
                    cut(m)
                }
            }
        }
        var partOfDay: LocalTime? = null
        partRe.find(text)?.let { m ->
            partOfDay = when (m.groupValues[2].lowercase()) {
                "morning" -> LocalTime.of(9, 0)
                "afternoon" -> LocalTime.of(14, 0)
                "evening" -> LocalTime.of(18, 0)
                "tonight", "night" -> LocalTime.of(20, 0)
                "noon", "midday" -> LocalTime.of(12, 0)
                else -> LocalTime.MIDNIGHT
            }
            cut(m)
        }
        val part = partOfDay
        val t0 = time
        if (t0 != null && ambiguous && part != null && part.hour >= 12 && t0.hour < 12) {
            time = t0.plusHours(12)
            ambiguous = false
        }

        val d = date
        val t = time
        if (d == null && t == null && part == null) return Parsed(clean(input), null)

        val at: LocalDateTime = when {
            t != null && d != null -> {
                var base = LocalDateTime.of(d, t)
                if (ambiguous && d == now.toLocalDate() && base.isBefore(now) && t.hour < 12) base = base.plusHours(12)
                if (fromWeekday && base.isBefore(now)) base = base.plusWeeks(1)
                base
            }
            t != null -> {
                var base = LocalDateTime.of(now.toLocalDate(), t)
                if (base.isBefore(now) && ambiguous && t.hour < 12) base = base.plusHours(12)
                if (base.isBefore(now)) base = base.plusDays(1)
                base
            }
            d != null -> {
                var base = LocalDateTime.of(d, part ?: LocalTime.of(9, 0))
                if (fromWeekday && base.isBefore(now)) base = base.plusWeeks(1)
                base
            }
            else -> {
                var base = LocalDateTime.of(now.toLocalDate(), part!!)
                if (part == LocalTime.MIDNIGHT || base.isBefore(now)) base = base.plusDays(1)
                base
            }
        }
        return Parsed(clean(text), at)
    }

    private fun weekday(w: String): DayOfWeek? = when {
        w.startsWith("mon") -> DayOfWeek.MONDAY
        w.startsWith("tue") -> DayOfWeek.TUESDAY
        w.startsWith("wed") -> DayOfWeek.WEDNESDAY
        w.startsWith("thu") -> DayOfWeek.THURSDAY
        w.startsWith("fri") -> DayOfWeek.FRIDAY
        w.startsWith("sat") -> DayOfWeek.SATURDAY
        w.startsWith("sun") -> DayOfWeek.SUNDAY
        else -> null
    }

    private fun clean(s: String): String {
        val collapsed = s.replace(Regex("\\s+"), " ").trim().replace(Regex("\\s+([.,!?])"), "$1")
        val stripped = collapsed.replace(leadRe, "").trim().trimEnd(',', ';', '-').trim()
        return stripped
    }
}
