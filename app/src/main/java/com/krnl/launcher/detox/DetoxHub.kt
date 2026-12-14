package com.krnl.launcher.detox

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.krnl.launcher.ai.PhoneControlService
import com.krnl.launcher.domain.DetoxLogic
import com.krnl.launcher.domain.DetoxMatch
import com.krnl.launcher.domain.DetoxPresets
import com.krnl.launcher.domain.DetoxState
import com.krnl.launcher.util.StateHolder
import java.time.LocalDate

class DetoxHub private constructor(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    val state = StateHolder(loadInitial())

    private fun todayEpoch(): Long = LocalDate.now().toEpochDay()

    private fun loadInitial(): DetoxState {
        val enabled = prefs.getBoolean(K_ENABLED, false)
        val strict = prefs.getBoolean(K_STRICT, false)
        val browsers = prefs.getBoolean(K_BROWSERS, true)
        val options = prefs.getStringSet(K_OPTIONS, null)?.toSet() ?: DetoxPresets.DEFAULT_ENABLED
        val custom = prefs.getStringSet(K_CUSTOM, null)?.toSet() ?: emptySet()
        val blockedToday = prefs.getInt(K_BLOCKED_TODAY, 0)
        val totalBlocked = prefs.getInt(K_TOTAL_BLOCKED, 0)
        val streakDays = prefs.getInt(K_STREAK, 0)
        val lastDay = prefs.getLong(K_LAST_DAY, 0L)
        val weekRaw = prefs.getString(K_WEEK, null)
            ?.split(',')
            ?.mapNotNull { it.toIntOrNull() }
            ?: List(7) { 0 }
        val lastLabel = prefs.getString(K_LAST_LABEL, null).orEmpty()
        val lastAt = prefs.getLong(K_LAST_AT, 0L)
        val raw = DetoxState(
            enabled = enabled,
            serviceConnected = PhoneControlService.active,
            strictMode = strict,
            blockBrowsers = browsers,
            enabledOptions = options,
            customPackages = custom,
            blockedToday = blockedToday,
            totalBlocked = totalBlocked,
            streakDays = streakDays,
            lastDayEpoch = lastDay,
            weekCounts = DetoxLogic.normalizeWeek(weekRaw),
            lastBlockedLabel = lastLabel,
            lastBlockedAtMs = lastAt
        )
        return DetoxLogic.rolloverDay(raw, todayEpoch())
    }

    private fun save(s: DetoxState) {
        prefs.edit()
            .putBoolean(K_ENABLED, s.enabled)
            .putBoolean(K_STRICT, s.strictMode)
            .putBoolean(K_BROWSERS, s.blockBrowsers)
            .putStringSet(K_OPTIONS, s.enabledOptions)
            .putStringSet(K_CUSTOM, s.customPackages)
            .putInt(K_BLOCKED_TODAY, s.blockedToday)
            .putInt(K_TOTAL_BLOCKED, s.totalBlocked)
            .putInt(K_STREAK, s.streakDays)
            .putLong(K_LAST_DAY, s.lastDayEpoch)
            .putString(K_WEEK, DetoxLogic.normalizeWeek(s.weekCounts).joinToString(","))
            .putString(K_LAST_LABEL, s.lastBlockedLabel)
            .putLong(K_LAST_AT, s.lastBlockedAtMs)
            .apply()
    }

    fun refreshClock() {
        val today = todayEpoch()
        val prev = state.value
        var next = DetoxLogic.rolloverDay(prev, today)
        val svc = PhoneControlService.active
        if (next.serviceConnected != svc) next = next.copy(serviceConnected = svc)
        if (next != prev) {
            state.value = next
            save(next)
            PhoneControlService.instance?.syncDetoxWatch()
        }
    }

    fun setEnabled(on: Boolean) {
        val today = todayEpoch()
        val prev = DetoxLogic.rolloverDay(state.value, today)
        val streak = if (on) prev.streakDays.coerceAtLeast(1) else prev.streakDays
        val next = prev.copy(
            enabled = on,
            serviceConnected = PhoneControlService.active,
            streakDays = streak,
            lastDayEpoch = today
        )
        state.value = next
        save(next)
        PhoneControlService.instance?.syncDetoxWatch()
    }

    fun setStrictMode(on: Boolean) {
        val next = state.value.copy(strictMode = on)
        state.value = next
        save(next)
    }

    fun setBlockBrowsers(on: Boolean) {
        val next = state.value.copy(blockBrowsers = on)
        state.value = next
        save(next)
        PhoneControlService.instance?.syncDetoxWatch()
    }

    fun toggleOption(optionId: String) {
        val prev = state.value
        val nextOpts = if (optionId in prev.enabledOptions) prev.enabledOptions - optionId else prev.enabledOptions + optionId
        val next = prev.copy(enabledOptions = nextOpts)
        state.value = next
        save(next)
        PhoneControlService.instance?.syncDetoxWatch()
    }

    fun setAppOptions(appId: String, activeOptionIds: Set<String>) {
        val spec = DetoxPresets.ALL.firstOrNull { it.id == appId } ?: return
        val allForApp = spec.options.mapTo(HashSet()) { it.id }
        val prev = state.value
        val nextOpts = (prev.enabledOptions - allForApp) + activeOptionIds
        if (nextOpts == prev.enabledOptions) return
        val next = prev.copy(enabledOptions = nextOpts)
        state.value = next
        save(next)
        PhoneControlService.instance?.syncDetoxWatch()
    }

    fun toggleCustomPackage(pkg: String) {
        val prev = state.value
        val nextCustom = if (pkg in prev.customPackages) prev.customPackages - pkg else prev.customPackages + pkg
        val next = prev.copy(customPackages = nextCustom)
        state.value = next
        save(next)
        PhoneControlService.instance?.syncDetoxWatch()
    }

    fun onServiceChanged(connected: Boolean) {
        val prev = state.value
        if (prev.serviceConnected == connected) return
        val next = prev.copy(serviceConnected = connected)
        state.value = next
        save(next)
    }

    fun matchForPackage(pkg: String): DetoxMatch? =
        DetoxLogic.matchPackage(state.value, pkg) { p ->
            runCatching {
                val ai = app.packageManager.getApplicationInfo(p, 0)
                app.packageManager.getApplicationLabel(ai).toString()
            }.getOrDefault(p)
        }

    fun recordBlock(label: String) {
        val now = System.currentTimeMillis()
        val today = todayEpoch()
        main.post {
            val next = DetoxLogic.recordToday(state.value, today, label, now)
            state.value = next
            save(next)
        }
    }

    companion object {
        private const val PREFS = "lumo_detox"
        private const val K_ENABLED = "enabled"
        private const val K_STRICT = "strict"
        private const val K_BROWSERS = "browsers"
        private const val K_OPTIONS = "options"
        private const val K_CUSTOM = "custom"
        private const val K_BLOCKED_TODAY = "blocked_today"
        private const val K_TOTAL_BLOCKED = "total_blocked"
        private const val K_STREAK = "streak"
        private const val K_LAST_DAY = "last_day"
        private const val K_WEEK = "week"
        private const val K_LAST_LABEL = "last_label"
        private const val K_LAST_AT = "last_at"

        @Volatile private var inst: DetoxHub? = null

        fun get(context: Context): DetoxHub =
            inst ?: synchronized(this) { inst ?: DetoxHub(context).also { inst = it } }

        fun peek(): DetoxHub? = inst
    }
}
