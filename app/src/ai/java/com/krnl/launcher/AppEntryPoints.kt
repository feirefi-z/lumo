package com.krnl.launcher

import android.content.Context
import com.krnl.launcher.ai.AiHub

object AppEntryPoints {
    const val IS_STANDALONE_AI = true
    const val APP_TITLE = "Lumo AI"
    const val APK_PREFIX = "standalone-lumo-ai-"
    @Volatile var accent: Int = 0xFF1BA1E2.toInt()
    fun chatActivity(): Class<*> = com.krnl.launcher.ai.StandaloneAiActivity::class.java
    fun setupActivity(): Class<*> = com.krnl.launcher.ai.StandaloneAiActivity::class.java
    fun updateActivity(): Class<*> = com.krnl.launcher.ai.StandaloneAiActivity::class.java
    fun onControlChanged(context: Context, connected: Boolean) {
        if (connected) AiHub.get(context).onControlChanged() else AiHub.peek()?.onControlChanged()
    }
    fun controlAccent(): Int = AiHub.peek()?.accentColor ?: accent
    fun onControlAction(who: String, label: String) {
        AiHub.peek()?.onAction(who, label)
    }
    fun askBeforeRisky(): Boolean = AiHub.peek().let { it == null || it.askBeforeRisky }
}
