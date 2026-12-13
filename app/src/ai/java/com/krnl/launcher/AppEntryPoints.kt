package com.krnl.launcher

object AppEntryPoints {
    const val IS_STANDALONE_AI = true
    const val APP_TITLE = "Lumo AI"
    const val APK_PREFIX = "standalone-lumo-ai-"
    fun chatActivity(): Class<*> = com.krnl.launcher.ai.StandaloneAiActivity::class.java
    fun setupActivity(): Class<*> = com.krnl.launcher.ai.StandaloneAiActivity::class.java
    fun updateActivity(): Class<*> = com.krnl.launcher.ai.StandaloneAiActivity::class.java
}
