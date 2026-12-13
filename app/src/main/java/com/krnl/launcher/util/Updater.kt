package com.krnl.launcher.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.krnl.launcher.MainActivity
import com.krnl.launcher.R
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService

class Updater(context: Context, private val executor: ExecutorService) {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Latest : State
        data class Available(val version: String, val url: String) : State
        data class Downloading(val version: String, val percent: Int) : State
        data object NeedsPermission : State
        data object Installing : State
        data class Failed(val message: String) : State
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val listeners = ArrayList<(State) -> Unit>(2)
    private var pendingApk: File? = null
    private var lastAttemptMs: Long = 0L

    @Volatile
    var state: State = State.Idle
        private set

    val current: String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty().substringBefore('-')
    }.getOrDefault("")

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirm != null) runCatching { app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    cancelNotification()
                    set(State.Latest)
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> recheckAvailable()
                else -> set(State.Failed(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "install failed"))
            }
        }
    }

    init {
        val filter = IntentFilter(ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            app.registerReceiver(receiver, filter)
        }
        val known = prefs.getString(KNOWN_VERSION, null)
        val knownUrl = prefs.getString(KNOWN_URL, null)
        if (known != null && knownUrl != null && newer(known, current)) state = State.Available(known, knownUrl)
    }

    fun observe(listener: (State) -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    fun close() {
        runCatching { app.unregisterReceiver(receiver) }
        listeners.clear()
        main.removeCallbacksAndMessages(null)
    }

    fun checkIfDue() {
        val now = System.currentTimeMillis()
        val last = prefs.getLong(LAST_CHECK, 0L)
        if (now - last > CHECK_EVERY_MS && now - lastAttemptMs > RETRY_BACKOFF_MS) check()
    }

    fun check() {
        if (state is State.Checking || state is State.Downloading || state is State.Installing) return
        lastAttemptMs = System.currentTimeMillis()
        set(State.Checking)
        executor.execute {
            val result = runCatching { fetchLatest() }
            if (result.isSuccess) prefs.edit().putLong(LAST_CHECK, System.currentTimeMillis()).apply()
            val rel = result.getOrNull()
            when {
                result.isFailure -> set(State.Failed(if (result.exceptionOrNull() is java.net.UnknownHostException) "no internet for lumo" else "couldn't reach github"))
                rel != null && newer(rel.first, current) -> {
                    prefs.edit().putString(KNOWN_VERSION, rel.first).putString(KNOWN_URL, rel.second).apply()
                    notifyAvailable(rel.first)
                    set(State.Available(rel.first, rel.second))
                }
                else -> {
                    cancelNotification()
                    set(State.Latest)
                }
            }
        }
    }

    fun update() {
        val s = state
        if (s is State.NeedsPermission) {
            installPending()
            return
        }
        if (s !is State.Available) {
            check()
            return
        }
        set(State.Downloading(s.version, 0))
        executor.execute {
            val file = runCatching { download(s.version, s.url) }.getOrNull()
            if (file == null) {
                set(State.Failed("download failed"))
            } else {
                pendingApk = file
                main.post { installPending() }
            }
        }
    }

    fun onResume() {
        if (state is State.NeedsPermission && canInstall()) installPending()
    }

    private fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls()

    private fun installPending() {
        val file = pendingApk ?: run {
            recheckAvailable()
            return
        }
        if (!canInstall()) {
            set(State.NeedsPermission)
            runCatching {
                app.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        set(State.Installing)
        cancelNotification()
        executor.execute {
            val ok = runCatching {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("lumo", 0, file.length()).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val intent = Intent(ACTION_STATUS).setPackage(app.packageName)
                    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                    session.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
            }.isSuccess
            if (!ok) set(State.Failed("install failed"))
        }
    }

    private fun recheckAvailable() {
        val known = prefs.getString(KNOWN_VERSION, null)
        val url = prefs.getString(KNOWN_URL, null)
        set(if (known != null && url != null && newer(known, current)) State.Available(known, url) else State.Idle)
    }

    private fun fetchLatest(): Pair<String, String>? {
        val conn = URL(LATEST).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("User-Agent", "lumo-launcher")
        try {
            val code = conn.responseCode
            if (code !in 300..399) error("http $code")
            val location = conn.getHeaderField("Location") ?: return null
            val tag = location.substringAfterLast("/tag/", "").substringBefore('?')
            if (tag.isEmpty()) return null
            return tag.removePrefix("v") to "$DOWNLOAD/$tag/lumo-$tag.apk"
        } finally {
            conn.disconnect()
        }
    }

    private fun download(version: String, url: String): File {
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "lumo-$version.apk")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "lumo-launcher")
        try {
            if (conn.responseCode != 200) error("http ${conn.responseCode}")
            val total = conn.contentLengthLong
            var done = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                set(State.Downloading(version, pct))
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return out
    }

    private fun notifyAvailable(version: String) {
        if (prefs.getString(NOTIFIED_VERSION, null) == version) return
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Notifies you when a new version of Lumo is available"
                }
            )
        }
        val open = Intent(app, MainActivity::class.java)
            .setAction(ACTION_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(app, NOTIFY_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(app, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(app))
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Lumo v$version is ready")
            .setContentText("Tap to download and install the update.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        val posted = runCatching {
            nm.notify(NOTIFY_ID, n)
            true
        }.getOrDefault(false)
        if (posted) prefs.edit().putString(NOTIFIED_VERSION, version).apply()
    }

    private fun cancelNotification() {
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) }
    }

    private fun set(next: State) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            state = next
            for (l in listeners.toList()) l(next)
        } else {
            main.post {
                state = next
                for (l in listeners.toList()) l(next)
            }
        }
    }

    companion object {
        const val ACTION_UPDATE = "com.krnl.launcher.ACTION_UPDATE"
        private const val LATEST = "https://github.com/galawaydude/lumo/releases/latest"
        private const val DOWNLOAD = "https://github.com/galawaydude/lumo/releases/download"
        private const val ACTION_STATUS = "com.krnl.launcher.UPDATE_STATUS"
        private const val PREFS = "lumo_updates"
        private const val LAST_CHECK = "last_check"
        private const val KNOWN_VERSION = "known_version"
        private const val KNOWN_URL = "known_url"
        private const val NOTIFIED_VERSION = "notified_version"
        private const val CHANNEL = "updates"
        private const val NOTIFY_ID = 7400
        private const val CHECK_EVERY_MS = 12L * 60 * 60 * 1000
        private const val RETRY_BACKOFF_MS = 15L * 60 * 1000

        fun newer(a: String, b: String): Boolean {
            val x = a.split('.').map { it.toIntOrNull() ?: 0 }
            val y = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) {
                val p = x.getOrElse(i) { 0 }
                val q = y.getOrElse(i) { 0 }
                if (p != q) return p > q
            }
            return false
        }
    }
}
