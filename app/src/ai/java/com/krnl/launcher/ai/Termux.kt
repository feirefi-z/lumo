package com.krnl.launcher.ai

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class TermuxResult(val stdout: String, val stderr: String, val exitCode: Int, val error: String?) {
    val ok: Boolean get() = error == null && exitCode == 0
}

object Termux {
    const val PKG = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val HOME = "/data/data/com.termux/files/home"
    const val PREFIX = "/data/data/com.termux/files/usr"
    const val BASH = "$PREFIX/bin/bash"
    const val BIN = "$HOME/.lumo/bin"
    const val FDROID_PAGE = "https://f-droid.org/packages/com.termux/"
    const val APK_URL = "https://f-droid.org/repo/com.termux_1002.apk"

    private const val SERVICE = "com.termux.app.RunCommandService"
    private const val ACTION = "com.termux.RUN_COMMAND"
    private const val X = "com.termux.RUN_COMMAND_"

    private val nextId = AtomicInteger((System.currentTimeMillis() % 100_000).toInt() * 10)
    private val pending = ConcurrentHashMap<Int, (TermuxResult) -> Unit>()
    private val timeouts = ConcurrentHashMap<Int, Runnable>()
    private val main = Handler(Looper.getMainLooper())

    fun installed(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(PKG, 0)
        true
    }.getOrDefault(false)

    fun permitted(context: Context): Boolean =
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun openApp(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(PKG) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(launch); true }.getOrDefault(false)
    }

    fun run(
        context: Context,
        path: String,
        args: List<String> = emptyList(),
        stdin: String? = null,
        background: Boolean = true,
        label: String? = null,
        timeoutMs: Long = 0L,
        onResult: ((TermuxResult) -> Unit)? = null
    ): Boolean {
        if (!installed(context) || !permitted(context)) {
            onResult?.let { cb -> main.post { cb(TermuxResult("", "", -1, "termux not ready")) } }
            return false
        }
        val intent = Intent(ACTION).setClassName(PKG, SERVICE).apply {
            putExtra("${X}PATH", path)
            if (args.isNotEmpty()) putExtra("${X}ARGUMENTS", args.toTypedArray())
            if (stdin != null) putExtra("${X}STDIN", stdin)
            putExtra("${X}WORKDIR", HOME)
            putExtra("${X}BACKGROUND", background)
            if (!background) putExtra("${X}SESSION_ACTION", "0")
            if (label != null) putExtra("${X}COMMAND_LABEL", label)
        }
        var id = -1
        if (onResult != null) {
            id = nextId.incrementAndGet()
            pending[id] = onResult
            val back = Intent(context, TermuxResultReceiver::class.java).putExtra(K_ID, id)
            val flags = PendingIntent.FLAG_ONE_SHOT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            intent.putExtra("${X}PENDING_INTENT", PendingIntent.getBroadcast(context, id, back, flags))
            if (timeoutMs > 0) {
                val t = Runnable { deliver(id, TermuxResult("", "", -1, "timed out")) }
                timeouts[id] = t
                main.postDelayed(t, timeoutMs)
            }
        }
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
            true
        }.getOrElse { false }
        if (!started && id >= 0) deliver(id, TermuxResult("", "", -1, "could not start termux"))
        return started
    }

    fun script(context: Context, name: String, args: List<String> = emptyList(), stdin: String? = null, background: Boolean = true, timeoutMs: Long = 0L, onResult: ((TermuxResult) -> Unit)? = null): Boolean =
        run(context, "$BIN/$name", args, stdin, background, "lumo $name", timeoutMs, onResult)

    internal fun onResultIntent(intent: Intent) {
        val id = intent.getIntExtra(K_ID, -1)
        if (id < 0) return
        val bundle: Bundle? = intent.getBundleExtra("result")
        val res = if (bundle == null) {
            TermuxResult("", "", -1, "no result")
        } else {
            val err = bundle.getInt("err", -1)
            val errmsg = bundle.getString("errmsg")
            TermuxResult(
                stdout = bundle.getString("stdout").orEmpty(),
                stderr = bundle.getString("stderr").orEmpty(),
                exitCode = bundle.getInt("exitCode", -1),
                error = if (err != -1) (errmsg ?: "termux error $err") else null
            )
        }
        deliver(id, res)
    }

    private fun deliver(id: Int, res: TermuxResult) {
        timeouts.remove(id)?.let { main.removeCallbacks(it) }
        val cb = pending.remove(id) ?: return
        main.post { cb(res) }
    }

    private const val K_ID = "lumo_req"
}

class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Termux.onResultIntent(intent)
    }
}
