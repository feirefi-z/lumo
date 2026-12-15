package com.krnl.launcher.data.repository

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import com.krnl.launcher.domain.CustomWidgetRuntime
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.ScriptEffect
import com.krnl.launcher.domain.WidgetEnv

object CustomWidgetHost {

    interface Ui {
        fun toast(msg: String)
        fun prompt(text: String)
        fun launch(query: String): Boolean = false
    }

    private val lastTick = HashMap<String, Long>()

    fun tap(context: Context, store: CustomWidgetStore, id: String, nx: Float, ny: Float, env: WidgetEnv, w: Float, h: Float, ui: Ui): CustomWidgetSpec? {
        val spec = store.get(id) ?: return null
        val target = CustomWidgetRuntime.tapActions(spec, nx, ny, w, h, env) ?: return null
        return execute(context, store, spec, target.actions, target.locals, env, ui)
    }

    fun event(context: Context, store: CustomWidgetStore, id: String, event: String, env: WidgetEnv, ui: Ui?, immediate: Boolean = true): CustomWidgetSpec? {
        val spec = store.get(id) ?: return null
        val actions = spec.on[event] ?: return null
        return execute(context, store, spec, actions, emptyMap(), env, ui, immediate)
    }

    fun tickDue(context: Context, store: CustomWidgetStore, pinnedKeys: Set<String>, ui: Ui?) {
        val now = SystemClock.uptimeMillis()
        for (w in store.list()) {
            if (w.tick <= 0 || w.tileKey !in pinnedKeys || w.on["tick"].isNullOrEmpty()) continue
            val last = lastTick[w.id] ?: 0L
            if (now - last < w.tick * 1000L - 50L) continue
            lastTick[w.id] = now
            event(context, store, w.id, "tick", WidgetEnv(), ui, immediate = false)
        }
    }

    fun hasTickers(store: CustomWidgetStore, pinnedKeys: Set<String>): Boolean =
        store.list().any { it.tick > 0 && it.tileKey in pinnedKeys && !it.on["tick"].isNullOrEmpty() }

    fun onSaved(context: Context, store: CustomWidgetStore, spec: CustomWidgetSpec) {
        if (!spec.on["load"].isNullOrEmpty()) event(context, store, spec.id, "load", WidgetEnv(), null)
        if (spec.fetch.isNotEmpty()) CustomWidgetRefresher.refreshNow(store, spec.id)
    }

    private fun execute(
        context: Context,
        store: CustomWidgetStore,
        spec: CustomWidgetSpec,
        actions: List<String>,
        locals: Map<String, Any?>,
        env: WidgetEnv,
        ui: Ui?,
        immediate: Boolean = true
    ): CustomWidgetSpec {
        val result = CustomWidgetRuntime.run(spec, actions, env, locals)
        if (result.changed) store.put(result.spec, immediate)
        perform(context, store, result.spec.id, result.effects, ui)
        return result.spec
    }

    fun perform(context: Context, store: CustomWidgetStore, id: String, effects: List<ScriptEffect>, ui: Ui?) {
        for (e in effects) {
            when (e.kind) {
                "fetch" -> CustomWidgetRefresher.refreshNow(store, id, e.arg.ifBlank { null })
                "toast" -> if (e.arg.isNotBlank()) ui?.toast(e.arg.take(120))
                "prompt" -> if (e.arg.isNotBlank()) ui?.prompt(e.arg)
                "url" -> openUrl(context, e.arg, ui)
                "open" -> if (ui?.launch(e.arg) != true && !openApp(context, e.arg)) ui?.toast("app not found")
                "copy" -> runCatching {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("lumo", e.arg))
                    ui?.toast("copied")
                }
                "vibrate" -> vibrate(context)
            }
        }
    }

    private fun openUrl(context: Context, raw: String, ui: Ui?) {
        val uri = raw.trim()
        if (uri.isEmpty()) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { ui?.toast("can't open link") }
    }

    private fun openApp(context: Context, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        val pm = context.packageManager
        pm.getLaunchIntentForPackage(q)?.let {
            return runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
        if (q.contains("://")) {
            openUrl(context, q, null)
            return true
        }
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = runCatching { pm.queryIntentActivities(main, 0) }.getOrDefault(emptyList())
            .map { it to it.loadLabel(pm).toString() }
            .sortedBy { (_, label) -> if (label.equals(q, ignoreCase = true)) 0 else 1 }
            .firstOrNull { (_, label) -> label.contains(q, ignoreCase = true) }?.first ?: return false
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(match.activityInfo.packageName, match.activityInfo.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    @Suppress("DEPRECATION")
    private fun vibrate(context: Context) {
        val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) v.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE)) else v.vibrate(18L)
        }
    }
}
