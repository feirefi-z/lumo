package com.krnl.launcher

import com.krnl.launcher.util.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {

    @Test
    fun versionComparison() {
        assertTrue(Updater.newer("1.0.6", "1.0.5"))
        assertTrue(Updater.newer("1.1.0", "1.0.9"))
        assertTrue(Updater.newer("2.0.0", "1.9.9"))
        assertFalse(Updater.newer("1.0.5", "1.0.5"))
        assertFalse(Updater.newer("1.0.4", "1.0.5"))
    }

    @Test
    fun assetPrefixMatchingSeparatesLauncherAndAi() {
        assertTrue(Updater.matchesAsset("lumo-v1.0.9.apk", "lumo-"))
        assertFalse(Updater.matchesAsset("standalone-lumo-ai-v1.0.9.apk", "lumo-"))
        assertFalse(Updater.matchesAsset("lumo-ai-v1.0.9.apk", "lumo-"))
        assertTrue(Updater.matchesAsset("standalone-lumo-ai-v1.0.9.apk", "standalone-lumo-ai-"))
        assertFalse(Updater.matchesAsset("lumo-v1.0.9.apk", "standalone-lumo-ai-"))
        assertFalse(Updater.matchesAsset("standalone-lumo-ai-v1.0.9.txt", "standalone-lumo-ai-"))
    }

    @Test
    fun parseReleaseNotesExtractsNewSectionBullets() {
        val raw = """
            A tiny Windows Phone style launcher.

            ### New in this version
            - Added **chat history** for AI mode.
            - Added `update` window with live changelog.

            ### Install
            1. Download APK.
        """.trimIndent()
        assertEquals(
            listOf(
                "Added chat history for AI mode.",
                "Added update window with live changelog."
            ),
            Updater.parseReleaseNotes(raw)
        )
    }

    @Test
    fun combineNotesMergesSkippedVersions() {
        val merged = Updater.combineNotes(
            listOf(
                "1.0.12" to "### New in this version\n- Instant relaunch after update.",
                "1.0.11" to "### New in this version\n- Redesigned Detox Mode."
            )
        )
        assertEquals(
            listOf(
                "v1.0.12: Instant relaunch after update.",
                "v1.0.11: Redesigned Detox Mode."
            ),
            Updater.parseReleaseNotes(merged)
        )
    }
}
