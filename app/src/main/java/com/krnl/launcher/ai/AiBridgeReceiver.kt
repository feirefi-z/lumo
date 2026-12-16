package com.krnl.launcher.ai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.security.MessageDigest

class AiBridgeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val hub = AiHub.get(context)
        val given = intent.getStringExtra("t") ?: return
        if (!MessageDigest.isEqual(given.toByteArray(), hub.token.toByteArray())) return
        when (intent.action) {
            ACTION_CMD, "${context.packageName}.AI_CMD" -> {
                val id = intent.getStringExtra("id")?.takeIf { ID.matches(it) } ?: return
                val cmd = intent.getStringExtra("c").orEmpty().trim().lowercase()
                val args = intent.getStringExtra("a").orEmpty().split('\u001f').dropLastWhile { it.isEmpty() }
                val who = intent.getStringExtra("who").orEmpty().ifBlank { "an agent" }.take(24)
                val chat = intent.getStringExtra("chat").orEmpty().take(96)
                hub.onCommand(id, cmd, args, who, chat)
            }
            ACTION_EVENT, "${context.packageName}.AI_EVENT" -> {
                val chat = intent.getStringExtra("chat").orEmpty()
                val kind = intent.getStringExtra("k").orEmpty()
                val body = intent.getStringExtra("b").orEmpty()
                hub.onEvent(chat, kind, body)
            }
        }
    }

    companion object {
        const val ACTION_CMD = "com.krnl.launcher.AI_CMD"
        const val ACTION_EVENT = "com.krnl.launcher.AI_EVENT"
        private val ID = Regex("[0-9A-Za-z_-]{1,64}")
    }
}
