package com.krnl.launcher

import com.krnl.launcher.domain.DetoxLogic
import com.krnl.launcher.domain.DetoxMatch
import com.krnl.launcher.domain.DetoxPresets
import com.krnl.launcher.domain.DetoxState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetoxLogicTest {

    @Test
    fun feedMatchingReturnsQualifiedViewIdsOnlyWhenActive() {
        val active = DetoxState(enabled = true, serviceConnected = true)
        val yt = DetoxLogic.matchPackage(active, "com.google.android.youtube")
        assertTrue(yt is DetoxMatch.Feed)
        val feed = yt as DetoxMatch.Feed
        assertTrue(feed.fullViewIds.contains("com.google.android.youtube:id/reel_player_page_container"))
        assertEquals("shorts closed", feed.actionLabel)

        val ig = DetoxLogic.matchPackage(active, "com.instagram.android")
        assertTrue(ig is DetoxMatch.Feed)
        assertEquals("reels closed", ig?.actionLabel)

        assertNull(DetoxLogic.matchPackage(active.copy(enabled = false), "com.google.android.youtube"))
        assertNull(DetoxLogic.matchPackage(active.copy(serviceConnected = false), "com.google.android.youtube"))
    }

    @Test
    fun perAppGranularOptionsOverrideAndCombineCleanly() {
        val ytWhole = DetoxState(
            enabled = true,
            serviceConnected = true,
            enabledOptions = setOf("yt:shorts", "yt:whole")
        )
        val match = DetoxLogic.matchPackage(ytWhole, "com.google.android.youtube")
        assertTrue(match is DetoxMatch.WholeApp)
        assertEquals("youtube closed", match?.actionLabel)

        val igBoth = DetoxState(
            enabled = true,
            serviceConnected = true,
            enabledOptions = setOf("ig:reels", "ig:explore")
        )
        val igMatch = DetoxLogic.matchPackage(igBoth, "com.instagram.android") as DetoxMatch.Feed
        assertTrue(igMatch.fullViewIds.contains("com.instagram.android:id/clips_viewer_view_pager"))
        assertTrue(igMatch.fullViewIds.contains("com.instagram.android:id/explore_action_bar"))
        assertTrue(igMatch.selectedTabIds.contains("com.instagram.android:id/clips_tab"))
        assertTrue(igMatch.selectedTabIds.contains("com.instagram.android:id/search_tab"))
        assertEquals("com.instagram.android:id/feed_tab", igMatch.exitTabId)
        assertEquals("blocking reels & explore", DetoxLogic.summaryForApp(DetoxPresets.ALL.first { it.id == "instagram" }, igBoth.enabledOptions))
    }

    @Test
    fun browserMatchingDetectsShortVideoUrls() {
        val active = DetoxState(enabled = true, serviceConnected = true, blockBrowsers = true)
        val browser = DetoxLogic.matchPackage(active, "com.android.chrome")
        assertTrue(browser is DetoxMatch.Browser)
        val b = browser as DetoxMatch.Browser
        assertTrue(DetoxLogic.matchesBlockedUrl("https://m.youtube.com/shorts/abc123", b.blockedNeedles))
        assertTrue(DetoxLogic.matchesBlockedUrl("instagram.com/reels/xyz", b.blockedNeedles))
        assertFalse(DetoxLogic.matchesBlockedUrl("https://m.youtube.com/watch?v=abc123", b.blockedNeedles))

        val browserOff = active.copy(blockBrowsers = false)
        assertNull(DetoxLogic.matchPackage(browserOff, "com.android.chrome"))
    }

    @Test
    fun customBlockedPackagesMatchWholeApp() {
        val state = DetoxState(
            enabled = true,
            serviceConnected = true,
            customPackages = setOf("com.discord")
        )
        val match = DetoxLogic.matchPackage(state, "com.discord") { "Discord" }
        assertNotNull(match)
        assertTrue(match is DetoxMatch.WholeApp)
        assertEquals("Discord", match?.label)
        assertEquals("discord closed", match?.actionLabel)
    }

    @Test
    fun rolloverAndRecordTrackWeeklyHistoryAndStreak() {
        val day1 = DetoxState(enabled = true, lastDayEpoch = 20_000L)
        val afterTwo = DetoxLogic.recordToday(
            DetoxLogic.recordToday(day1, 20_000L, "YouTube shorts", 1000L),
            20_000L,
            "YouTube shorts",
            2000L
        )
        assertEquals(2, afterTwo.blockedToday)
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 2), afterTwo.weekCounts)

        val nextDay = DetoxLogic.rolloverDay(afterTwo, 20_001L)
        assertEquals(0, nextDay.blockedToday)
        assertEquals(2, nextDay.streakDays)
        assertEquals(listOf(0, 0, 0, 0, 0, 2, 0), nextDay.weekCounts)

        val gapDay = DetoxLogic.rolloverDay(afterTwo, 20_010L)
        assertEquals(1, gapDay.streakDays)
        assertEquals(listOf(0, 0, 0, 0, 0, 0, 0), gapDay.weekCounts)
    }

    @Test
    fun formattingHelpers() {
        assertEquals("0m", DetoxLogic.formatSaved(0))
        assertEquals("15m", DetoxLogic.formatSaved(15))
        assertEquals("1h", DetoxLogic.formatSaved(60))
        assertEquals("1h 15m", DetoxLogic.formatSaved(75))
    }
}
