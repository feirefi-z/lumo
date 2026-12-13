package com.krnl.launcher

object AppEntryPoints {
    const val IS_STANDALONE_AI = false
    const val APP_TITLE = "Lumo"
    const val APK_PREFIX = "lumo-"
    fun chatActivity(): Class<*> = com.krnl.launcher.ai.AiChatActivity::class.java
    fun setupActivity(): Class<*> = MainActivity::class.java
    fun updateActivity(): Class<*> = MainActivity::class.java
}
