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
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.krnl.launcher.AppEntryPoints
import com.krnl.launcher.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService

data class ReleaseInfo(
    val version: String,
    val url: String,
    val notes: String = "",
    val sizeBytes: Long = 0L
)

class Updater(context: Context, private val executor: ExecutorService) {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Latest : State
        data class Available(val info: ReleaseInfo) : State {
            val version: String get() = info.version
            val url: String get() = info.url
        }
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

    val latestInfo: ReleaseInfo?
        get() {
            val s = state
            if (s is State.Available) return s.info
            val known = prefs.getString(KNOWN_VERSION, null) ?: return null
            val url = prefs.getString(KNOWN_URL, null) ?: return null
            if (!newer(known, current)) return null
            return ReleaseInfo(
                version = known,
                url = url,
                notes = prefs.getString(KNOWN_NOTES, null).orEmpty(),
                sizeBytes = prefs.getLong(KNOWN_SIZE, 0L)
            )
        }

    val hasUpdate: Boolean get() = latestInfo != null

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
        if (known != null && knownUrl != null && newer(known, current)) {
            state = State.Available(
                ReleaseInfo(
                    version = known,
                    url = knownUrl,
                    notes = prefs.getString(KNOWN_NOTES, null).orEmpty(),
                    sizeBytes = prefs.getLong(KNOWN_SIZE, 0L)
                )
            )
        }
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

    fun recheckNotification() {
        latestInfo?.let { notifyAvailable(it) }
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
                rel != null && newer(rel.version, current) -> {
                    prefs.edit()
                        .putString(KNOWN_VERSION, rel.version)
                        .putString(KNOWN_URL, rel.url)
                        .putString(KNOWN_NOTES, rel.notes)
                        .putLong(KNOWN_SIZE, rel.sizeBytes)
                        .apply()
                    notifyAvailable(rel)
                    set(State.Available(rel))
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
        val info = (s as? State.Available)?.info ?: latestInfo
        if (info == null) {
            check()
            return
        }
        if (s is State.Downloading || s is State.Installing) return
        set(State.Downloading(info.version, 0))
        executor.execute {
            val file = runCatching { download(info.version, info.url) }.getOrNull()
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

    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls()

    fun consumeJustUpdated(): String? {
        if (!prefs.getBoolean(PENDING_RELAUNCH, false)) return null
        val ver = prefs.getString(PENDING_VERSION, null).orEmpty()
        prefs.edit().remove(PENDING_RELAUNCH).remove(PENDING_VERSION).apply()
        cancelNotification()
        return ver.ifBlank { current }
    }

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
                    val installingVersion = latestInfo?.version.orEmpty()
                    prefs.edit()
                        .putBoolean(PENDING_RELAUNCH, true)
                        .putString(PENDING_VERSION, installingVersion)
                        .commit()
                    session.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
            }.isSuccess
            if (!ok) {
                prefs.edit().remove(PENDING_RELAUNCH).remove(PENDING_VERSION).apply()
                set(State.Failed("install failed"))
            }
        }
    }

    private fun recheckAvailable() {
        val info = latestInfo
        set(if (info != null) State.Available(info) else State.Idle)
    }

    private fun fetchLatest(): ReleaseInfo? {
        val api = runCatching { fetchFromApi() }.getOrNull()
        if (api != null) return api.release
        return if (AppEntryPoints.IS_STANDALONE_AI) error("couldn't reach github") else fetchFromRedirect()
    }

    private data class ApiFetch(val release: ReleaseInfo?)

    private fun fetchFromApi(): ApiFetch? {
        val conn = URL(API_RELEASES).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("User-Agent", "lumo-launcher")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val list = JSONArray(body)
            val prefix = AppEntryPoints.APK_PREFIX
            var latestTag = ""
            var latestUrl = ""
            var latestSize = 0L
            val newerReleases = ArrayList<Pair<String, String>>()
            for (r in 0 until list.length()) {
                val json = list.optJSONObject(r) ?: continue
                if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) continue
                val tag = json.optString("tag_name").trim()
                if (tag.isEmpty()) continue
                val ver = tag.removePrefix("v")
                val notes = json.optString("body").trim()
                val exactName = "${prefix}${tag}.apk"
                val assets = json.optJSONArray("assets") ?: continue
                var matchedUrl: String? = null
                var matchedSize = 0L
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name")
                    val u = a.optString("browser_download_url")
                    if (u.isBlank()) continue
                    if (name == exactName) {
                        matchedUrl = u
                        matchedSize = a.optLong("size", 0L)
                        break
                    }
                    if (matchedUrl == null && matchesAsset(name, prefix)) {
                        matchedUrl = u
                        matchedSize = a.optLong("size", 0L)
                    }
                }
                if (matchedUrl != null) {
                    if (latestUrl.isEmpty()) {
                        latestTag = ver
                        latestUrl = matchedUrl
                        latestSize = matchedSize
                    }
                    if (newer(ver, current)) {
                        newerReleases += ver to notes
                    } else if (latestUrl.isNotEmpty()) {
                        break
                    }
                }
            }
            if (latestUrl.isEmpty()) return ApiFetch(null)
            val combinedNotes = if (newerReleases.isNotEmpty()) {
                combineNotes(newerReleases)
            } else {
                ""
            }
            return ApiFetch(ReleaseInfo(latestTag, latestUrl, combinedNotes, latestSize))
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchFromRedirect(): ReleaseInfo? {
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
            return ReleaseInfo(tag.removePrefix("v"), "$DOWNLOAD/$tag/${AppEntryPoints.APK_PREFIX}$tag.apk")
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

    private fun canNotify(nm: NotificationManager): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return nm.areNotificationsEnabled()
    }

    private fun notifyAvailable(info: ReleaseInfo) {
        if (prefs.getString(NOTIFIED_VERSION, null) == info.version) return
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (!canNotify(nm)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Notifies you when a new version of Lumo is available"
                }
            )
        }
        val bullets = parseReleaseNotes(info.notes)
        val summary = bullets.firstOrNull() ?: "Tap to see what's new and install the update."
        val bigText = if (bullets.isNotEmpty()) {
            bullets.take(5).joinToString("\n") { "• $it" }
        } else {
            "Tap to download and install Lumo v${info.version}."
        }
        val open = Intent(app, AppEntryPoints.updateActivity())
            .setAction(ACTION_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(app, NOTIFY_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(app, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(app))
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("${AppEntryPoints.APP_TITLE} v${info.version} is ready")
            .setContentText(summary.take(180))
            .setStyle(Notification.BigTextStyle().bigText(bigText.take(900)))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        val posted = runCatching {
            nm.notify(NOTIFY_ID, n)
            true
        }.getOrDefault(false)
        if (posted) prefs.edit().putString(NOTIFIED_VERSION, info.version).apply()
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
        const val EXTRA_JUST_UPDATED = "com.krnl.launcher.EXTRA_JUST_UPDATED"
        private const val API_RELEASES = "https://api.github.com/repos/galawaydude/lumo/releases?per_page=15"
        private const val LATEST = "https://github.com/galawaydude/lumo/releases/latest"
        private const val DOWNLOAD = "https://github.com/galawaydude/lumo/releases/download"
        private const val ACTION_STATUS = "com.krnl.launcher.UPDATE_STATUS"
        internal const val PREFS = "lumo_updates"
        internal const val PENDING_RELAUNCH = "pending_relaunch"
        internal const val PENDING_VERSION = "pending_version"
        private const val LAST_CHECK = "last_check"
        private const val KNOWN_VERSION = "known_version"
        private const val KNOWN_URL = "known_url"
        private const val KNOWN_NOTES = "known_notes"
        private const val KNOWN_SIZE = "known_size"
        private const val NOTIFIED_VERSION = "notified_version"
        private const val CHANNEL = "updates"
        internal const val NOTIFY_ID = 7400
        private const val CHECK_EVERY_MS = 12L * 60 * 60 * 1000
        private const val RETRY_BACKOFF_MS = 15L * 60 * 1000

        fun matchesAsset(name: String, prefix: String): Boolean {
            if (!name.startsWith(prefix) || !name.endsWith(".apk")) return false
            if (prefix == "lumo-" && name.startsWith("lumo-ai-")) return false
            return true
        }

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

        fun combineNotes(releases: List<Pair<String, String>>): String {
            if (releases.isEmpty()) return ""
            if (releases.size == 1) return releases.first().second
            val bullets = ArrayList<String>()
            val seen = HashSet<String>()
            for ((ver, raw) in releases.take(6)) {
                val items = parseReleaseNotes(raw)
                for (item in items) {
                    val key = item.lowercase()
                    if (seen.add(key)) {
                        bullets += "- v$ver: $item"
                        if (bullets.size >= 10) break
                    }
                }
                if (bullets.size >= 10) break
            }
            return if (bullets.isEmpty()) releases.first().second else bullets.joinToString("\n")
        }

        fun parseReleaseNotes(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            val lines = raw.lines()
            val section = ArrayList<String>()
            var inNew = false
            var sawHeading = false
            for (line in lines) {
                val t = line.trim()
                if (t.startsWith("#")) {
                    val low = t.lowercase()
                    if (low.contains("new") || low.contains("change") || low.contains("fix") || low.contains("release")) {
                        inNew = true
                        sawHeading = true
                    } else if (inNew) {
                        break
                    }
                    continue
                }
                if (inNew && (t.startsWith("- ") || t.startsWith("* "))) {
                    val item = t.substring(2).replace("`", "").replace("**", "").trim()
                    if (item.isNotEmpty()) section += item
                }
            }
            if (section.isNotEmpty()) return section
            if (!sawHeading) {
                val fallback = lines.map { it.trim() }
                    .filter { it.startsWith("- ") || it.startsWith("* ") }
                    .map { it.substring(2).replace("`", "").replace("**", "").trim() }
                    .filter { it.isNotEmpty() }
                if (fallback.isNotEmpty()) return fallback
            }
            return lines.map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .take(4)
                .map { it.replace("`", "").replace("**", "") }
        }
    }
}
