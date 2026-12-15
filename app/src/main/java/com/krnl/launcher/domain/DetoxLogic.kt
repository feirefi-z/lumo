package com.krnl.launcher.domain

enum class DetoxOptionKind { FEED, WHOLE_APP }

data class DetoxOption(
    val id: String,
    val label: String,
    val description: String,
    val kind: DetoxOptionKind,
    val viewIdNeedles: List<String> = emptyList(),
    val selectedTabIds: List<String> = emptyList(),
    val browserUrlNeedles: List<String> = emptyList(),
    val defaultEnabled: Boolean = false
)

data class DetoxAppSpec(
    val id: String,
    val label: String,
    val packages: Set<String>,
    val options: List<DetoxOption>,
    val exitTabId: String = ""
)

sealed interface DetoxMatch {
    val label: String
    val actionLabel: String

    data class WholeApp(override val label: String, override val actionLabel: String) : DetoxMatch
    data class Feed(
        override val label: String,
        override val actionLabel: String,
        val fullViewIds: List<String>,
        val selectedTabIds: List<String> = emptyList(),
        val exitTabId: String = ""
    ) : DetoxMatch
    data class Browser(
        override val label: String,
        override val actionLabel: String,
        val urlBarIds: List<String>,
        val blockedNeedles: List<String>
    ) : DetoxMatch
}

data class DetoxState(
    val enabled: Boolean = false,
    val serviceConnected: Boolean = false,
    val strictMode: Boolean = false,
    val blockBrowsers: Boolean = true,
    val enabledOptions: Set<String> = DetoxPresets.DEFAULT_ENABLED,
    val customPackages: Set<String> = emptySet(),
    val blockedToday: Int = 0,
    val totalBlocked: Int = 0,
    val streakDays: Int = 0,
    val lastDayEpoch: Long = 0L,
    val weekCounts: List<Int> = List(7) { 0 },
    val lastBlockedLabel: String = "",
    val lastBlockedAtMs: Long = 0L
) {
    val isActivelyProtecting: Boolean get() = enabled && serviceConnected
    fun savedMinutesToday(): Int = blockedToday * DetoxLogic.MINUTES_SAVED_PER_BLOCK
    fun weekTotal(): Int = weekCounts.sum()
    fun activeAppCount(): Int {
        val presetCount = DetoxPresets.ALL.count { app -> app.options.any { it.id in enabledOptions } }
        return presetCount + customPackages.size
    }
}

object DetoxPresets {
    val BROWSERS: Map<String, List<String>> = mapOf(
        "com.android.chrome" to listOf("url_bar"),
        "com.chrome.beta" to listOf("url_bar"),
        "com.brave.browser" to listOf("url_bar"),
        "com.microsoft.emmx" to listOf("url_bar"),
        "org.mozilla.firefox" to listOf("mozac_browser_toolbar_url_view", "url_bar_title"),
        "org.mozilla.firefox_beta" to listOf("mozac_browser_toolbar_url_view", "url_bar_title"),
        "com.sec.android.app.sbrowser" to listOf("location_bar_edit_text"),
        "com.opera.browser" to listOf("url_field"),
        "com.duckduckgo.mobile.android" to listOf("omnibarTextInput")
    )

    val ALL: List<DetoxAppSpec> = listOf(
        DetoxAppSpec(
            id = "youtube",
            label = "YouTube",
            packages = setOf(
                "com.google.android.youtube",
                "app.revanced.android.youtube",
                "app.rvx.android.youtube"
            ),
            options = listOf(
                DetoxOption(
                    id = "yt:shorts",
                    label = "Shorts",
                    description = "closes shorts player, keeps normal videos & search open",
                    kind = DetoxOptionKind.FEED,
                    viewIdNeedles = listOf(
                        "reel_player_page_container",
                        "reel_recycler",
                        "reel_watch_player",
                        "reel_progress_bar",
                        "reel_player_underlay",
                        "shorts_player",
                        "reel_vod_link"
                    ),
                    browserUrlNeedles = listOf("youtube.com/shorts", "youtu.be/shorts"),
                    defaultEnabled = true
                ),
                DetoxOption(
                    id = "yt:whole",
                    label = "Whole app",
                    description = "closes YouTube completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    browserUrlNeedles = listOf("youtube.com", "youtu.be"),
                    defaultEnabled = false
                )
            )
        ),
        DetoxAppSpec(
            id = "instagram",
            label = "Instagram",
            packages = setOf("com.instagram.android", "com.instagram.lite"),
            exitTabId = "feed_tab",
            options = listOf(
                DetoxOption(
                    id = "ig:reels",
                    label = "Reels",
                    description = "closes reels feed, keeps DMs & posts open",
                    kind = DetoxOptionKind.FEED,
                    viewIdNeedles = listOf(
                        "clips_viewer_view_pager",
                        "clips_video_container",
                        "clips_swipe_refresh_container",
                        "clips_viewer_container",
                        "root_clips_layout"
                    ),
                    selectedTabIds = listOf("clips_tab"),
                    browserUrlNeedles = listOf("instagram.com/reel", "instagram.com/reels"),
                    defaultEnabled = true
                ),
                DetoxOption(
                    id = "ig:explore",
                    label = "Explore",
                    description = "closes explore discovery feed",
                    kind = DetoxOptionKind.FEED,
                    viewIdNeedles = listOf(
                        "explore_action_bar",
                        "explore_action_bar_container",
                        "grid_card_layout_container"
                    ),
                    selectedTabIds = listOf("search_tab"),
                    browserUrlNeedles = listOf("instagram.com/explore"),
                    defaultEnabled = false
                ),
                DetoxOption(
                    id = "ig:whole",
                    label = "Whole app",
                    description = "closes Instagram completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    browserUrlNeedles = listOf("instagram.com"),
                    defaultEnabled = false
                )
            )
        ),
        DetoxAppSpec(
            id = "snapchat",
            label = "Snapchat",
            packages = setOf("com.snapchat.android"),
            options = listOf(
                DetoxOption(
                    id = "sc:spotlight",
                    label = "Spotlight",
                    description = "closes spotlight videos, keeps chats & snaps open",
                    kind = DetoxOptionKind.FEED,
                    viewIdNeedles = listOf(
                        "spotlight_view",
                        "spotlight_player",
                        "opera_spotlight",
                        "spotlight_feed"
                    ),
                    browserUrlNeedles = listOf("snapchat.com/spotlight"),
                    defaultEnabled = true
                ),
                DetoxOption(
                    id = "sc:discover",
                    label = "Discover",
                    description = "closes discover stories feed",
                    kind = DetoxOptionKind.FEED,
                    viewIdNeedles = listOf(
                        "discover_feed_recycler_view",
                        "stories_fragment_recycler_view"
                    ),
                    defaultEnabled = false
                ),
                DetoxOption(
                    id = "sc:whole",
                    label = "Whole app",
                    description = "closes Snapchat completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    defaultEnabled = false
                )
            )
        ),
        DetoxAppSpec(
            id = "facebook",
            label = "Facebook",
            packages = setOf("com.facebook.katana", "com.facebook.lite"),
            options = listOf(
                DetoxOption(
                    id = "fb:reels",
                    label = "Reels",
                    description = "closes reels player, keeps messages & groups open",
                    kind = DetoxOptionKind.FEED,
                    viewIdNeedles = listOf(
                        "fb_shorts_viewer",
                        "reels_viewer",
                        "short_form_video"
                    ),
                    browserUrlNeedles = listOf("facebook.com/reel", "fb.watch"),
                    defaultEnabled = true
                ),
                DetoxOption(
                    id = "fb:whole",
                    label = "Whole app",
                    description = "closes Facebook completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    browserUrlNeedles = listOf("facebook.com"),
                    defaultEnabled = false
                )
            )
        ),
        DetoxAppSpec(
            id = "tiktok",
            label = "TikTok",
            packages = setOf(
                "com.zhiliaoapp.musically",
                "com.ss.android.ugc.trill",
                "com.zhiliaoapp.musically.go"
            ),
            options = listOf(
                DetoxOption(
                    id = "tt:whole",
                    label = "Whole app",
                    description = "blocks TikTok completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    browserUrlNeedles = listOf("tiktok.com"),
                    defaultEnabled = true
                )
            )
        ),
        DetoxAppSpec(
            id = "threads",
            label = "Threads",
            packages = setOf("com.instagram.barcelona"),
            options = listOf(
                DetoxOption(
                    id = "th:whole",
                    label = "Whole app",
                    description = "blocks Threads completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    browserUrlNeedles = listOf("threads.net", "threads.com"),
                    defaultEnabled = false
                )
            )
        ),
        DetoxAppSpec(
            id = "x",
            label = "X",
            packages = setOf("com.twitter.android", "com.twitter.android.lite"),
            options = listOf(
                DetoxOption(
                    id = "x:whole",
                    label = "Whole app",
                    description = "blocks X completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    browserUrlNeedles = listOf("x.com", "twitter.com"),
                    defaultEnabled = false
                )
            )
        ),
        DetoxAppSpec(
            id = "reddit",
            label = "Reddit",
            packages = setOf("com.reddit.frontpage"),
            options = listOf(
                DetoxOption(
                    id = "rd:whole",
                    label = "Whole app",
                    description = "blocks Reddit completely",
                    kind = DetoxOptionKind.WHOLE_APP,
                    browserUrlNeedles = listOf("reddit.com"),
                    defaultEnabled = false
                )
            )
        )
    )

    val DEFAULT_ENABLED: Set<String> = ALL
        .flatMap { it.options }
        .filter { it.defaultEnabled }
        .mapTo(LinkedHashSet()) { it.id }

    val ALL_PRESET_PACKAGES: Set<String> = ALL.flatMapTo(HashSet()) { it.packages }
}

object DetoxLogic {
    const val MINUTES_SAVED_PER_BLOCK = 3

    fun rolloverDay(state: DetoxState, todayEpoch: Long): DetoxState {
        val baseWeek = normalizeWeek(state.weekCounts)
        if (state.lastDayEpoch == todayEpoch) {
            return if (baseWeek == state.weekCounts) state else state.copy(weekCounts = baseWeek)
        }
        val shift = if (state.lastDayEpoch == 0L) 7 else (todayEpoch - state.lastDayEpoch).coerceIn(0L, 7L).toInt()
        val shiftedWeek = if (shift >= 7) {
            List(7) { 0 }
        } else {
            val next = ArrayList<Int>(7)
            for (i in shift until 7) next += baseWeek[i]
            repeat(shift) { next += 0 }
            next
        }
        val nextStreak = when {
            state.lastDayEpoch == 0L -> if (state.enabled) 1 else 0
            todayEpoch == state.lastDayEpoch + 1L && state.enabled -> (state.streakDays + 1).coerceAtLeast(1)
            state.enabled -> 1
            else -> 0
        }
        return state.copy(
            blockedToday = 0,
            streakDays = nextStreak,
            lastDayEpoch = todayEpoch,
            weekCounts = shiftedWeek
        )
    }

    fun recordToday(state: DetoxState, todayEpoch: Long, label: String, nowMs: Long): DetoxState {
        val rolled = rolloverDay(state, todayEpoch)
        val nextCount = rolled.blockedToday + 1
        val nextWeek = normalizeWeek(rolled.weekCounts).toMutableList()
        nextWeek[6] = nextCount
        return rolled.copy(
            blockedToday = nextCount,
            totalBlocked = rolled.totalBlocked + 1,
            streakDays = rolled.streakDays.coerceAtLeast(1),
            lastDayEpoch = todayEpoch,
            weekCounts = nextWeek,
            lastBlockedLabel = label,
            lastBlockedAtMs = nowMs
        )
    }

    fun normalizeWeek(counts: List<Int>): List<Int> {
        if (counts.size == 7) return counts
        val out = MutableList(7) { 0 }
        val take = counts.takeLast(7)
        val start = 7 - take.size
        for (i in take.indices) out[start + i] = take[i].coerceAtLeast(0)
        return out
    }

    fun matchPackage(
        state: DetoxState,
        packageName: String,
        customLabel: (String) -> String = { it }
    ): DetoxMatch? {
        if (!state.isActivelyProtecting || packageName.isBlank()) return null

        for (app in DetoxPresets.ALL) {
            if (packageName !in app.packages) continue
            val wholeOpt = app.options.firstOrNull { it.kind == DetoxOptionKind.WHOLE_APP && it.id in state.enabledOptions }
            if (wholeOpt != null) {
                return DetoxMatch.WholeApp(
                    label = app.label,
                    actionLabel = "${app.label.lowercase()} closed"
                )
            }
            val feedOpts = app.options.filter { it.kind == DetoxOptionKind.FEED && it.id in state.enabledOptions }
            if (feedOpts.isNotEmpty()) {
                val ids = feedOpts.flatMap { opt -> opt.viewIdNeedles.map { "$packageName:id/$it" } }
                val tabIds = feedOpts.flatMap { opt -> opt.selectedTabIds.map { "$packageName:id/$it" } }
                val exitTab = if (app.exitTabId.isNotEmpty()) "$packageName:id/${app.exitTabId}" else ""
                val targetName = if (feedOpts.size == 1) feedOpts.first().label.lowercase() else "feed"
                return DetoxMatch.Feed(
                    label = "${app.label} $targetName",
                    actionLabel = "$targetName closed",
                    fullViewIds = ids,
                    selectedTabIds = tabIds,
                    exitTabId = exitTab
                )
            }
            return null
        }

        if (packageName in state.customPackages) {
            val name = customLabel(packageName).ifBlank { packageName }
            return DetoxMatch.WholeApp(
                label = name,
                actionLabel = "${name.lowercase()} closed"
            )
        }

        if (state.blockBrowsers) {
            val urlBarNeedles = DetoxPresets.BROWSERS[packageName]
            if (urlBarNeedles != null) {
                val blockedUrls = DetoxPresets.ALL
                    .flatMap { it.options }
                    .filter { it.id in state.enabledOptions }
                    .flatMap { it.browserUrlNeedles }
                if (blockedUrls.isNotEmpty()) {
                    return DetoxMatch.Browser(
                        label = "Browser feed",
                        actionLabel = "short feed closed",
                        urlBarIds = urlBarNeedles.map { "$packageName:id/$it" },
                        blockedNeedles = blockedUrls
                    )
                }
            }
        }

        return null
    }

    fun matchesBlockedUrl(urlText: String, needles: List<String>): Boolean {
        val low = urlText.trim().lowercase()
        if (low.isEmpty()) return false
        return needles.any { low.contains(it) }
    }

    fun formatSaved(minutes: Int): String = when {
        minutes <= 0 -> "0m"
        minutes < 60 -> "${minutes}m"
        minutes % 60 == 0 -> "${minutes / 60}h"
        else -> "${minutes / 60}h ${minutes % 60}m"
    }

    fun summaryForApp(app: DetoxAppSpec, enabledOptions: Set<String>): String {
        val active = app.options.filter { it.id in enabledOptions }
        if (active.isEmpty()) return "off"
        if (active.any { it.kind == DetoxOptionKind.WHOLE_APP }) return "blocking whole app"
        return "blocking " + active.joinToString(" & ") { it.label.lowercase() }
    }
}
