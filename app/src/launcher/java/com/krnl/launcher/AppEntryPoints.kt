package com.krnl.launcher

import android.content.Context

object AppEntryPoints {
    const val IS_STANDALONE_AI = false
    const val APP_TITLE = "Lumo"
    const val APK_PREFIX = "lumo-"
    @Volatile var accent: Int = 0xFF1BA1E2.toInt()
    fun updateActivity(): Class<*> = MainActivity::class.java
    fun onControlChanged(context: Context, connected: Boolean) = Unit
    fun controlAccent(): Int = accent
    fun onControlAction(who: String, label: String) = Unit
    fun askBeforeRisky(): Boolean = true
}
