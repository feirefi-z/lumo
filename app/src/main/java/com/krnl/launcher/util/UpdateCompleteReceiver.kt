package com.krnl.launcher.util

import android.app.ActivityOptions
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.krnl.launcher.AppEntryPoints
import com.krnl.launcher.ui.lumia.LumoPerms

class UpdateCompleteReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences(Updater.PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getBoolean(Updater.PENDING_RELAUNCH, false)
        val savedVer = prefs.getString(Updater.PENDING_VERSION, null).orEmpty()
        prefs.edit()
            .remove(Updater.PENDING_RELAUNCH)
            .remove(Updater.PENDING_VERSION)
            .apply()
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(Updater.NOTIFY_ID) }

        val shouldRelaunch = pending || (!AppEntryPoints.IS_STANDALONE_AI && LumoPerms.isHome(context))
        if (!shouldRelaunch) return

        val installedVer = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty().substringBefore('-')
        }.getOrDefault("")
        val version = savedVer.ifBlank { installedVer }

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

        val sent = runCatching {
            val pi = PendingIntent.getActivity(
                context,
                Updater.NOTIFY_ID + 1,
                relaunch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(context, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
            true
        }.getOrDefault(false)

        if (!sent) runCatching { context.startActivity(relaunch) }
    }
}
