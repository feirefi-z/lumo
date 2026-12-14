package com.krnl.launcher.util

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.krnl.launcher.AppEntryPoints

class UpdateCompleteReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences(Updater.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(Updater.PENDING_RELAUNCH, false)) return
        val version = prefs.getString(Updater.PENDING_VERSION, null).orEmpty()
        prefs.edit()
            .remove(Updater.PENDING_RELAUNCH)
            .remove(Updater.PENDING_VERSION)
            .apply()
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(Updater.NOTIFY_ID) }

        val relaunch = Intent(context, AppEntryPoints.updateActivity())
            .setAction(Intent.ACTION_MAIN)
            .putExtra(Updater.EXTRA_JUST_UPDATED, version)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        if (!AppEntryPoints.IS_STANDALONE_AI) {
            relaunch.addCategory(Intent.CATEGORY_HOME)
        }
        runCatching { context.startActivity(relaunch) }
    }
}
