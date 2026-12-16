package com.krnl.launcher.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.Canvas
import com.krnl.launcher.ui.lumia.CORNER_DP
import com.krnl.launcher.ui.lumia.CustomWidgetRenderer
import com.krnl.launcher.ui.lumia.Metro
import com.krnl.launcher.ui.lumia.MetroFonts
import com.krnl.launcher.ui.lumia.bakeCorners
import com.krnl.launcher.ui.lumia.metroFor
import com.krnl.launcher.AppEntryPoints
import com.krnl.launcher.KrnlApplication
import com.krnl.launcher.R
import com.krnl.launcher.data.repository.CustomWidgetHost
import com.krnl.launcher.data.repository.CustomWidgetRefresher
import com.krnl.launcher.data.repository.CustomWidgetStore
import com.krnl.launcher.domain.CustomWidgetCodec
import com.krnl.launcher.domain.CustomWidgetKeys
import com.krnl.launcher.domain.CustomWidgetRuntime
import com.krnl.launcher.domain.SystemStats
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.TileSize
import com.krnl.launcher.domain.WidgetEnv
import com.krnl.launcher.domain.WidgetScript
import com.krnl.launcher.util.StateHolder
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.Executors

data class ModelOption(val id: String, val label: String, val note: String = "")

data class AgentInfo(
    val id: String,
    val name: String,
    val installed: Boolean = false,
    val version: String = "",
    val signedIn: Boolean = false,
    val installing: Boolean = false,
    val progress: String = "",
    val error: String = "",
    val models: List<ModelOption> = AiHub.defaultModelsFor(id)
) {
    val ready: Boolean get() = installed && signedIn
}

data class ChatLine(val role: Char, val text: String)

data class ChatThread(
    val id: String,
    val agent: String,
    val title: String,
    val sessionId: String = "",
    val model: String = "",
    val updatedAtMs: Long = 0L,
    val lines: List<ChatLine> = emptyList()
)

data class AiState(
    val termux: Boolean = false,
    val permitted: Boolean = false,
    val linked: Boolean = false,
    val needsPaste: Boolean = false,
    val preparing: Boolean = false,
    val prepared: Boolean = false,
    val control: Boolean = false,
    val checking: Boolean = false,
    val agents: List<AgentInfo> = AiHub.AGENTS.map { AgentInfo(it.first, it.second) },
    val threads: List<ChatThread> = emptyList(),
    val activeThreads: Map<String, String> = emptyMap(),
    val selectedModels: Map<String, String> = emptyMap(),
    val running: Set<String> = emptySet(),
    val note: String = ""
) {
    fun agent(id: String): AgentInfo? = agents.firstOrNull { it.id == id }
    val anyReady: Boolean get() = agents.any { it.ready }

    fun thread(id: String?): ChatThread? = if (id == null) null else threads.firstOrNull { it.id == id }

    fun activeThread(agent: String): ChatThread? = thread(activeThreads[agent])

    fun latestThread(agent: String): ChatThread? =
        activeThread(agent) ?: threads.firstOrNull { it.agent == agent }

    fun isRunning(agent: String): Boolean {
        val active = activeThreads[agent]
        return active != null && active in running
    }

    fun isAnyRunningFor(agent: String): Boolean =
        threads.any { it.agent == agent && it.id in running }

    fun modelFor(agent: String): String = selectedModels[agent].orEmpty()

    fun modelLabel(agent: String): String {
        val id = modelFor(agent)
        val opts = agent(agent)?.models ?: AiHub.defaultModelsFor(agent)
        return opts.firstOrNull { it.id == id }?.label ?: id.ifBlank { "default" }
    }
}

object ChatHistoryCodec {
    const val MAX_THREADS = 40
    const val MAX_LINES = 240
    private const val SEP_THREAD = "\u001C"
    private const val SEP_FIELD = "\u001D"
    private const val SEP_LINE = "\u001E"
    private const val SEP_ROLE = "\u001F"

    fun trimLines(lines: List<ChatLine>, max: Int = MAX_LINES): List<ChatLine> {
        if (lines.size <= max) return lines
        var excess = lines.size - max
        val kept = ArrayList<ChatLine>(max)
        for (l in lines) {
            if (excess > 0 && l.role == 't') {
                excess--
            } else {
                kept.add(l)
            }
        }
        return if (kept.size <= max) kept else kept.takeLast(max)
    }

    fun oneCardPerWidget(lines: List<ChatLine>): List<ChatLine> {
        val lastAt = HashMap<String, Int>()
        lines.forEachIndexed { i, l -> if (l.role == 'w') lastAt[l.text] = i }
        if (lastAt.size == lines.count { it.role == 'w' }) return lines
        return lines.filterIndexed { i, l -> l.role != 'w' || lastAt[l.text] == i }
    }

    fun titleFrom(firstMessage: String): String {
        val clean = firstMessage.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        return if (clean.length > 52) clean.take(51).trimEnd() + "…" else clean.ifBlank { "new chat" }
    }

    private fun clean(s: String): String =
        s.replace(SEP_THREAD, "").replace(SEP_FIELD, "").replace(SEP_LINE, "").replace(SEP_ROLE, "")

    fun encodeThreads(threads: List<ChatThread>): String =
        threads.sortedByDescending { it.updatedAtMs }.take(MAX_THREADS).joinToString(SEP_THREAD) { t ->
            val lines = trimLines(t.lines).joinToString(SEP_LINE) { l ->
                "${l.role}$SEP_ROLE${clean(l.text)}"
            }
            listOf(
                clean(t.id),
                clean(t.agent),
                clean(t.title),
                clean(t.sessionId),
                clean(t.model),
                t.updatedAtMs.toString(),
                lines
            ).joinToString(SEP_FIELD)
        }

    fun decodeThreads(raw: String?): List<ChatThread> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<ChatThread>()
        for (rec in raw.split(SEP_THREAD)) {
            val p = rec.split(SEP_FIELD, limit = 7)
            if (p.size < 7) continue
            val id = p[0]
            val agent = p[1]
            if (id.isBlank() || agent.isBlank()) continue
            val lines = if (p[6].isEmpty()) {
                emptyList()
            } else {
                p[6].split(SEP_LINE).mapNotNull { item ->
                    val sep = item.indexOf(SEP_ROLE)
                    if (sep != 1) null else ChatLine(item[0], item.substring(2))
                }
            }
            val title = p[2].ifBlank {
                lines.firstOrNull { it.role == 'u' }?.let { titleFrom(it.text) } ?: "chat"
            }
            out.add(
                ChatThread(
                    id = id,
                    agent = agent,
                    title = title,
                    sessionId = p[3],
                    model = p[4],
                    updatedAtMs = p[5].toLongOrNull() ?: 0L,
                    lines = trimLines(oneCardPerWidget(lines))
                )
            )
        }
        return out.sortedByDescending { it.updatedAtMs }.take(MAX_THREADS)
    }

    fun migrateLegacy(rawChats: String?, sessionFor: (String) -> String, nowMs: Long): List<ChatThread> {
        if (rawChats.isNullOrBlank()) return emptyList()
        return runCatching {
            val o = JSONObject(rawChats)
            val out = ArrayList<ChatThread>()
            var idx = 0
            for (k in o.keys()) {
                val arr = o.getJSONArray(k)
                val lines = ArrayList<ChatLine>(arr.length())
                for (i in 0 until arr.length()) {
                    val s = arr.getString(i)
                    if (s.length >= 2) lines.add(ChatLine(s[0], s.substring(2)))
                }
                if (lines.isEmpty()) continue
                val title = lines.firstOrNull { it.role == 'u' }?.let { titleFrom(it.text) } ?: "chat"
                out.add(
                    ChatThread(
                        id = "t_${k}_${nowMs.toString(36)}_${idx++}",
                        agent = k,
                        title = title,
                        sessionId = sessionFor(k),
                        model = "",
                        updatedAtMs = nowMs - idx,
                        lines = trimLines(lines)
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    fun parseModelList(agent: String, raw: String?): List<ModelOption> {
        val base = AiHub.defaultModelsFor(agent)
        if (raw.isNullOrBlank()) return base
        val discovered = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (discovered.isEmpty()) return base
        val out = ArrayList<ModelOption>(discovered.size + 1)
        out.add(ModelOption("", "default", "account default"))
        for (id in discovered) {
            out.add(ModelOption(id, prettyModelLabel(id), id))
        }
        return out
    }

    fun prettyModelLabel(id: String): String =
        id.substringAfterLast('/')
            .replace('-', ' ')
            .replace('_', ' ')
            .lowercase()
}

class AiHub private constructor(private val app: Context) {

    private val prefs: SharedPreferences = app.getSharedPreferences("lumo_ai", Context.MODE_PRIVATE)
    val state = StateHolder(initialState())
    private val control = Executors.newSingleThreadExecutor { r -> Thread(r, "lumo-control").apply { isDaemon = true } }
    private val controlLock = Any()
    private val openDelta = HashSet<String>()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var runSeq = 0
    private val runIds = HashMap<String, Int>()
    private val installIds = HashMap<String, Int>()
    private val bridge by lazy {
        LocalBridgeServer(
            tokenProvider = { token },
            onCmd = { cmd, args, who, chat -> executeCommandSync(cmd, args, who, chat) },
            onEvent = { chat, kind, body -> mainHandler.post { onEvent(chat, kind, body) } }
        )
    }

    @Volatile var accentColor: Int = 0xFF1BA1E2.toInt()
    @Volatile var chatVisible: String? = null
    @Volatile var pinWidgetHandler: ((CustomWidgetSpec) -> Boolean)? = null

    val askBeforeRisky: Boolean get() = prefs.getBoolean(K_ASK, true)

    val token: String by lazy {
        prefs.getString(K_TOKEN, null) ?: run {
            val b = ByteArray(24)
            SecureRandom().nextBytes(b)
            val t = b.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(K_TOKEN, t).apply()
            t
        }
    }

    var lastAgent: String
        get() = prefs.getString(K_LAST, null)?.takeIf { id -> AGENTS.any { it.first == id } } ?: AGENTS.first().first
        set(v) { prefs.edit().putString(K_LAST, v).apply() }

    private fun initialState(): AiState {
        var threads = ChatHistoryCodec.decodeThreads(prefs.getString(K_THREADS, null))
        if (threads.isEmpty()) {
            val legacy = prefs.getString(K_CHATS, null)
            if (!legacy.isNullOrBlank()) {
                threads = ChatHistoryCodec.migrateLegacy(legacy, { a -> prefs.getString(K_SESSION + a, null).orEmpty() }, System.currentTimeMillis())
                if (threads.isNotEmpty()) {
                    prefs.edit().putString(K_THREADS, ChatHistoryCodec.encodeThreads(threads)).remove(K_CHATS).apply()
                }
            }
        }
        val active = HashMap<String, String>()
        for ((id, _) in AGENTS) {
            val saved = prefs.getString(K_ACTIVE + id, null)
            val chosen = if (saved != null && threads.any { it.id == saved && it.agent == id }) {
                saved
            } else {
                threads.firstOrNull { it.agent == id }?.id
            }
            if (chosen != null) active[id] = chosen
        }
        val models = HashMap<String, String>()
        for ((id, _) in AGENTS) {
            val m = prefs.getString(K_MODEL + id, null).orEmpty()
            if (m.isNotEmpty()) models[id] = m
        }
        val agents = AGENTS.map { (id, name) ->
            val cachedList = prefs.getString(K_MODELS_LIST + id, null)
            AgentInfo(
                id = id,
                name = name,
                installed = prefs.getBoolean(K_INST + id, false),
                version = prefs.getString(K_VER + id, null).orEmpty(),
                signedIn = prefs.getBoolean(K_AUTH + id, false),
                models = ChatHistoryCodec.parseModelList(id, cachedList)
            )
        }
        val termux = Termux.installed(app)
        val permitted = termux && Termux.permitted(app)
        val linked = permitted && prefs.getBoolean(K_LINKED, false)
        val prepared = linked && prefs.getBoolean(K_PREPARED, false)
        return AiState(
            termux = termux,
            permitted = permitted,
            linked = linked,
            prepared = prepared,
            control = PhoneControlService.active,
            agents = agents,
            threads = threads,
            activeThreads = active,
            selectedModels = models
        )
    }

    fun setAskBeforeRisky(on: Boolean) {
        prefs.edit().putBoolean(K_ASK, on).apply()
        state.update { it.copy(note = it.note) }
    }

    fun setModel(agent: String, modelId: String) {
        prefs.edit().putString(K_MODEL + agent, modelId).apply()
        state.update { s ->
            val nextModels = if (modelId.isEmpty()) s.selectedModels - agent else s.selectedModels + (agent to modelId)
            val activeId = s.activeThreads[agent]
            val nextThreads = if (activeId != null) {
                s.threads.map { if (it.id == activeId) it.copy(model = modelId) else it }
            } else {
                s.threads
            }
            s.copy(selectedModels = nextModels, threads = nextThreads)
        }
        saveThreads()
    }

    fun onControlChanged() {
        state.update { it.copy(control = PhoneControlService.active) }
    }

    fun refresh(force: Boolean = false) {
        val termux = Termux.installed(app)
        val permitted = termux && Termux.permitted(app)
        state.update { it.copy(termux = termux, permitted = permitted, control = PhoneControlService.active) }
        if (!termux || !permitted) {
            state.update { it.copy(linked = false, prepared = false) }
            return
        }
        if (state.value.checking || state.value.preparing) return
        state.update { it.copy(checking = true) }
        Termux.run(app, Termux.BASH, listOf("-c", "echo LUMO_OK"), timeoutMs = 8_000L) { r ->
            if (r.stdout.contains("LUMO_OK")) {
                prefs.edit().putBoolean(K_LINKED, true).apply()
                state.update { it.copy(linked = true, needsPaste = false, checking = false) }
                if (force || !scriptsCurrent()) prepare() else status()
            } else {
                state.update { it.copy(linked = false, needsPaste = true, checking = false, note = r.error ?: r.stderr.take(200)) }
            }
        }
    }

    private fun scriptsCurrent(): Boolean = prefs.getInt(K_PUSHED, 0) == setupScript().hashCode()

    private fun prepare() {
        val script = setupScript()
        state.update { it.copy(preparing = true, note = "") }
        Termux.run(app, Termux.BASH, listOf("-s"), stdin = script, label = "lumo setup", timeoutMs = 300_000L) { r ->
            if (r.stdout.contains("LUMO_READY")) {
                prefs.edit().putInt(K_PUSHED, script.hashCode()).putBoolean(K_PREPARED, true).apply()
                state.update { it.copy(preparing = false, prepared = true) }
                status()
            } else {
                val why = (r.error ?: (r.stderr + "\n" + r.stdout).lines().filter { it.isNotBlank() }.takeLast(2).joinToString(" ")).take(220)
                state.update { it.copy(preparing = false, prepared = false, note = "setup failed: $why") }
            }
        }
    }

    fun status() {
        state.update { it.copy(checking = true) }
        Termux.script(app, "lumo-status", timeoutMs = 60_000L) { r ->
            val kv = HashMap<String, String>()
            for (line in r.stdout.lines()) {
                val i = line.indexOf('=')
                if (i > 0) kv[line.substring(0, i).trim()] = line.substring(i + 1).trim()
            }
            if ((r.error != null || r.exitCode != 0) && kv.isEmpty()) {
                state.update { it.copy(checking = false, note = r.error ?: r.stderr.take(160)) }
                if (r.exitCode == 127 || r.stderr.contains("No such file")) {
                    prefs.edit().putInt(K_PUSHED, 0).putBoolean(K_PREPARED, false).apply()
                    state.update { it.copy(prepared = false) }
                }
                return@script
            }
            val edit = prefs.edit()
            val readyNow = kv["control_ready"] == "1"
            edit.putBoolean(K_PREPARED, readyNow)
            for ((id, _) in AGENTS) {
                val rawModels = kv["${id}_models"]
                if (!rawModels.isNullOrBlank()) edit.putString(K_MODELS_LIST + id, rawModels)
                if ("${id}_installed" in kv) {
                    val inst = kv["${id}_installed"] == "1"
                    edit.putBoolean(K_INST + id, inst)
                    edit.putString(K_VER + id, kv["${id}_version"].orEmpty())
                    edit.putBoolean(K_AUTH + id, kv["${id}_auth"] == "1")
                }
            }
            edit.apply()
            state.update { s ->
                s.copy(
                    checking = false,
                    prepared = readyNow,
                    note = "",
                    agents = s.agents.map { a ->
                        val rawModels = kv["${a.id}_models"] ?: prefs.getString(K_MODELS_LIST + a.id, null)
                        val hasKey = "${a.id}_installed" in kv
                        a.copy(
                            installed = if (hasKey) kv["${a.id}_installed"] == "1" else a.installed,
                            version = if (hasKey) kv["${a.id}_version"].orEmpty() else a.version,
                            signedIn = if (hasKey) kv["${a.id}_auth"] == "1" else a.signedIn,
                            models = ChatHistoryCodec.parseModelList(a.id, rawModels)
                        )
                    }
                )
            }
        }
    }

    fun install(agent: String) {
        if (state.value.agent(agent)?.installing == true) return
        val run = ++runSeq
        installIds[agent] = run
        updateAgent(agent) { it.copy(installing = true, progress = "starting", error = "") }
        Termux.script(app, "lumo-install", listOf(agent), timeoutMs = 0L) { r ->
            if (r.error != null) {
                updateAgent(agent) { it.copy(installing = false, progress = "", error = r.error) }
            } else {
                mainHandler.postDelayed({
                    if (state.value.agent(agent)?.installing == true && installIds[agent] == run) {
                        val why = r.stderr.lines().filter { it.isNotBlank() }.takeLast(2).joinToString(" ").ifBlank { "install stopped unexpectedly" }
                        updateAgent(agent) { it.copy(installing = false, progress = "", error = why) }
                        status()
                    }
                }, 4_000L)
            }
        }
    }

    fun login(agent: String) {
        Termux.script(app, "lumo-login", listOf(agent), background = false)
        Termux.openApp(app)
    }

    fun copyPasteLine() {
        val cm = app.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("termux", PASTE_LINE))
    }

    fun openTermux() = Termux.openApp(app)

    fun openTermuxPage() {
        runCatching {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Termux.APK_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching {
                app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Termux.FDROID_PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    fun openAccessibilitySettings() {
        runCatching {
            app.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun openAppInfo() {
        runCatching {
            app.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openTermuxBattery() {
        runCatching {
            app.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${Termux.PKG}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun selectThread(threadId: String): String? {
        val t = state.value.thread(threadId) ?: return null
        lastAgent = t.agent
        prefs.edit().putString(K_ACTIVE + t.agent, t.id).apply()
        if (t.model != state.value.modelFor(t.agent)) {
            prefs.edit().putString(K_MODEL + t.agent, t.model).apply()
        }
        state.update { s ->
            val nextModels = if (t.model.isEmpty()) s.selectedModels - t.agent else s.selectedModels + (t.agent to t.model)
            s.copy(activeThreads = s.activeThreads + (t.agent to t.id), selectedModels = nextModels)
        }
        return t.agent
    }

    fun deleteThread(threadId: String) {
        if (threadId in state.value.running) return
        state.update { s ->
            val remaining = s.threads.filterNot { it.id == threadId }
            val nextActive = HashMap(s.activeThreads)
            val iter = nextActive.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (e.value == threadId) {
                    val replacement = remaining.firstOrNull { it.agent == e.key }?.id
                    if (replacement != null) {
                        e.setValue(replacement)
                        prefs.edit().putString(K_ACTIVE + e.key, replacement).apply()
                    } else {
                        iter.remove()
                        prefs.edit().remove(K_ACTIVE + e.key).apply()
                    }
                }
            }
            s.copy(threads = remaining, activeThreads = nextActive)
        }
        saveThreads()
    }

    fun newChat(agent: String) {
        prefs.edit().remove(K_ACTIVE + agent).apply()
        state.update { it.copy(activeThreads = it.activeThreads - agent) }
    }

    fun send(agent: String, text: String, widgetMaker: Boolean = false, editWidgetId: String? = null) {
        val msg = text.trim()
        if (msg.isEmpty()) return
        val existing = state.value.activeThread(agent)
        if (existing != null && existing.id in state.value.running) return
        lastAgent = agent
        val now = System.currentTimeMillis()
        val model = state.value.modelFor(agent)
        val threadId: String
        val session: String
        if (existing == null) {
            val run = ++runSeq
            threadId = "t_${agent}_${now.toString(36)}_$run"
            session = ""
            val created = ChatThread(
                id = threadId,
                agent = agent,
                title = ChatHistoryCodec.titleFrom(msg),
                sessionId = "",
                model = model,
                updatedAtMs = now,
                lines = listOf(ChatLine('u', msg))
            )
            prefs.edit().putString(K_ACTIVE + agent, threadId).apply()
            state.update { s ->
                val list = (listOf(created) + s.threads).sortedByDescending { it.updatedAtMs }.take(ChatHistoryCodec.MAX_THREADS)
                s.copy(
                    threads = list,
                    activeThreads = s.activeThreads + (agent to threadId),
                    running = s.running + threadId
                )
            }
        } else {
            threadId = existing.id
            session = existing.sessionId
            openDelta.remove(threadId)
            state.update { s ->
                val next = s.threads.map { t ->
                    if (t.id == threadId) {
                        val lines = ChatHistoryCodec.trimLines(t.lines + ChatLine('u', msg))
                        t.copy(updatedAtMs = now, model = model, lines = lines)
                    } else {
                        t
                    }
                }.sortedByDescending { it.updatedAtMs }
                s.copy(threads = next, running = s.running + threadId)
            }
        }
        openDelta.remove(threadId)
        saveThreads()
        val run = ++runSeq
        runIds[threadId] = run
        val port = bridge.ensureStarted()
        val payload = if (widgetMaker) {
            val existingWidgets = CustomWidgetStore.get(app).list().take(12).joinToString(", ") { "${it.id} (${it.title})" }
            buildString {
                append(WIDGET_MAKER_PROMPT)
                if (!editWidgetId.isNullOrBlank()) {
                    append("\nEditing existing widget id: ").append(editWidgetId).append(" (run `lumo widget-get ").append(editWidgetId).append("` first, then save with the same id).")
                } else if (existingWidgets.isNotEmpty()) {
                    append("\nExisting user widgets: ").append(existingWidgets)
                }
                append("\n\nUser request:\n").append(msg)
            }
        } else {
            msg
        }
        val launchRun = {
            val started = Termux.script(app, "lumo-run", listOf(agent, threadId, session, model, port.toString()), stdin = payload) { r ->
                mainHandler.postDelayed({
                    if (threadId in state.value.running && runIds[threadId] == run) {
                        val why = r.error ?: r.stderr.lines().filter { it.isNotBlank() }.takeLast(2).joinToString(" ").ifBlank { "the agent stopped without answering" }
                        finish(threadId, "error: $why")
                    }
                }, 4_000L)
            }
            if (!started) finish(threadId, "error: could not reach Termux")
        }
        if (!scriptsCurrent()) {
            val script = setupScript()
            Termux.run(app, Termux.BASH, listOf("-s"), stdin = script, timeoutMs = 15_000L) { r ->
                if (r.stdout.contains("LUMO_READY")) {
                    prefs.edit().putInt(K_PUSHED, script.hashCode()).apply()
                }
                launchRun()
            }
        } else {
            launchRun()
        }
    }

    fun stop(agent: String) {
        val threadId = state.value.activeThreads[agent] ?: return
        if (threadId !in state.value.running) return
        Termux.script(app, "lumo-stop", listOf(threadId))
    }

    internal fun onEvent(chat: String, kind: String, body: String) {
        if (chat.startsWith("install-")) {
            val agent = chat.removePrefix("install-")
            when (kind) {
                "progress" -> updateAgent(agent) { it.copy(installing = true, progress = body) }
                "done" -> {
                    updateAgent(agent) { it.copy(installing = false, progress = "", error = if (body == "ok") "" else body.removePrefix("error: ")) }
                    status()
                }
            }
            return
        }
        val targetId = resolveThreadId(chat) ?: return
        when (kind) {
            "session" -> if (body.isNotBlank()) {
                updateThread(targetId) { it.copy(sessionId = body) }
                saveThreads()
            }
            "text" -> {
                openDelta.remove(targetId)
                if (body.isNotBlank()) appendLine(targetId, ChatLine('a', body.trim()))
            }
            "delta" -> {
                if (targetId in openDelta) {
                    updateThread(targetId) { t ->
                        val last = t.lines.lastOrNull()
                        val next = if (last != null && last.role == 'a') {
                            t.lines.dropLast(1) + last.copy(text = last.text + body)
                        } else {
                            t.lines + ChatLine('a', body)
                        }
                        t.copy(updatedAtMs = System.currentTimeMillis(), lines = ChatHistoryCodec.trimLines(next))
                    }
                } else if (body.isNotBlank()) {
                    openDelta.add(targetId)
                    appendLine(targetId, ChatLine('a', body.trimStart()))
                }
            }
            "tool" -> {
                openDelta.remove(targetId)
                if (body.isNotBlank()) appendLine(targetId, ChatLine('t', body.trim().take(140)))
            }
            "done" -> finish(targetId, body)
        }
    }

    private fun resolveThreadId(chat: String): String? {
        val s = state.value
        if (s.threads.any { it.id == chat }) return chat
        if (AGENTS.any { it.first == chat }) return s.activeThreads[chat]
        return null
    }

    private fun finish(threadId: String, result: String) {
        if (threadId !in state.value.running) return
        openDelta.remove(threadId)
        when {
            result == "ok" -> Unit
            result == "stopped" -> appendLine(threadId, ChatLine('e', "stopped"))
            else -> appendLine(threadId, ChatLine('e', result.removePrefix("error: ").ifBlank { "something went wrong" }))
        }
        state.update { it.copy(running = it.running - threadId) }
        PhoneControlService.instance?.endRun()
        saveThreads()
        val thread = state.value.thread(threadId) ?: return
        if (chatVisible != thread.agent && chatVisible != thread.id) notifyDone(thread)
    }

    private fun handleWidgetCommand(cmd: String, args: List<String>, who: String, chat: String = ""): Pair<Boolean, String>? {
        val store = CustomWidgetStore.get(app)
        return when (cmd) {
            "widget-save" -> {
                val raw = args.joinToString(" ").trim()
                val parsed = CustomWidgetCodec.parseSingle(raw)
                    ?: return false to "invalid widget JSON: send one JSON object with id, title, size and layers"
                val check = CustomWidgetRuntime.validate(parsed, widgetEnv(parsed.size))
                if (check.errors.isNotEmpty()) {
                    return false to "not saved, fix these:\n" + check.errors.joinToString("\n") { "- $it" }
                }
                val isNew = store.get(parsed.id) == null
                val saved = store.save(parsed)
                mainHandler.post { CustomWidgetHost.onSaved(app, store, saved) }
                val agent = AGENTS.firstOrNull { it.second == displayName(who) || it.first.equals(who, ignoreCase = true) }?.first
                mainHandler.post {
                    val s = state.value
                    val tid = when {
                        chat.isNotEmpty() -> chat.takeIf { it in s.running }
                        !isNew -> null
                        agent != null -> s.threads.firstOrNull { it.agent == agent && it.id in s.running }?.id
                        else -> s.running.firstOrNull()
                    }
                    if (tid != null) {
                        openDelta.remove(tid)
                        if (showWidgetCard(tid, saved.id)) saveThreads()
                    }
                }
                buildString {
                    append("saved widget id=").append(saved.id).append(" size=").append(saved.size.name.lowercase())
                        .append(" layers=").append(saved.layers.size)
                    if (saved.fetch.isNotEmpty()) append(" fetch=").append(saved.fetch.joinToString(",") { it.name })
                    if (check.warnings.isNotEmpty()) {
                        append("\nwarnings:\n")
                        append(check.warnings.joinToString("\n") { "- $it" })
                    }
                    append("\nlook at it with: lumo widget-render ").append(saved.id)
                }.let { true to it }
            }
            "widget-get" -> {
                val id = CustomWidgetKeys.sanitizeId(args.firstOrNull().orEmpty())
                val spec = store.get(id) ?: return false to "widget $id not found"
                true to CustomWidgetCodec.toJson(spec).toString()
            }
            "widget-list" -> {
                val list = store.list()
                if (list.isEmpty()) {
                    true to "no custom widgets saved yet"
                } else {
                    true to list.joinToString("\n") { w ->
                        "${w.id} | ${w.title} | ${w.size.name.lowercase()} | layers=${w.layers.size}" + (if (w.error.isNotEmpty()) " | error: ${w.error}" else "")
                    }
                }
            }
            "widget-render" -> {
                val id = CustomWidgetKeys.sanitizeId(args.firstOrNull().orEmpty())
                val spec = store.get(id) ?: return false to "widget $id not found"
                val size = args.getOrNull(1)?.let { sizeArg(it) } ?: spec.size
                val latch = java.util.concurrent.CountDownLatch(1)
                var image: String? = null
                mainHandler.post {
                    image = runCatching { renderWidget(store.get(id) ?: spec, size) }.getOrNull()
                    latch.countDown()
                }
                latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                image?.let { true to it } ?: (false to "could not render widget $id")
            }
            "widget-tap" -> {
                val id = CustomWidgetKeys.sanitizeId(args.firstOrNull().orEmpty())
                val spec = store.get(id) ?: return false to "widget $id not found"
                val nx = args.getOrNull(1)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
                val ny = args.getOrNull(2)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
                val size = args.getOrNull(3)?.let { sizeArg(it) } ?: spec.size
                val (w, h) = renderDims(size)
                val env = widgetEnv(size, w.toFloat(), h.toFloat())
                val target = CustomWidgetRuntime.tapActions(spec, nx, ny, w.toFloat(), h.toFloat(), env)
                    ?: return true to "nothing handles a tap there (no layer tap, no on.tap, no fetch)"
                val result = CustomWidgetRuntime.run(spec, target.actions, env, target.locals)
                if (result.changed) mainHandler.post { store.put(result.spec) }
                val fetches = result.effects.filter { it.kind == "fetch" }
                if (fetches.isNotEmpty()) mainHandler.post { fetches.forEach { CustomWidgetRefresher.refreshNow(store, id, it.arg.ifBlank { null }) } }
                true to buildString {
                    append("ran: ").append(target.actions.joinToString(" ; "))
                    append("\nstate: ").append(WidgetScript.toJsonString(result.spec.state).take(1500))
                    if (result.effects.isNotEmpty()) append("\neffects (not performed in test, except fetch): ").append(result.effects.joinToString { "${it.kind}(${it.arg})" })
                    if (result.spec.error.isNotEmpty()) append("\nerror: ").append(result.spec.error)
                }
            }
            "widget-delete" -> {
                val id = CustomWidgetKeys.sanitizeId(args.firstOrNull().orEmpty())
                if (store.delete(id)) true to "deleted widget $id" else false to "widget $id not found"
            }
            "widget-pin" -> {
                val id = CustomWidgetKeys.sanitizeId(args.firstOrNull().orEmpty())
                val spec = store.get(id) ?: return false to "widget $id not found"
                val handler = pinWidgetHandler
                if (handler == null) {
                    true to "widget $id is saved; open Lumo launcher -> widgets to add it to Start"
                } else {
                    mainHandler.post { handler(spec) }
                    true to "pinned widget $id to Start"
                }
            }
            else -> null
        }
    }

    private fun sizeArg(raw: String): TileSize? = when (raw.trim().lowercase()) {
        "small", "s" -> TileSize.SMALL
        "medium", "m" -> TileSize.MEDIUM
        "wide", "w", "large" -> TileSize.WIDE
        else -> null
    }

    private fun widgetMetro(): Metro {
        val p = (app as? KrnlApplication)?.startRepository?.state?.value
        return if (p != null) metroFor(p.accent, p.light, p.appColors, p.rounded) else metroFor("cobalt", false)
    }

    private fun renderDims(size: TileSize): Pair<Int, Int> {
        val sw = app.resources.displayMetrics.widthPixels.coerceAtLeast(480)
        val medium = (sw * 0.43f).toInt()
        return when (size) {
            TileSize.SMALL -> (medium * 0.48f).toInt() to (medium * 0.48f).toInt()
            TileSize.MEDIUM -> medium to medium
            TileSize.WIDE -> (medium * 2.04f).toInt() to medium
        }
    }

    private fun widgetEnv(size: TileSize, w: Float = 1f, h: Float = 1f): WidgetEnv {
        SystemStats.init(app)
        return WidgetEnv(size = size.name.lowercase(), aspect = if (h > 0f) w / h else 1f, accent = WidgetScript.hex(widgetMetro().accent))
    }

    private fun renderWidget(spec: CustomWidgetSpec, size: TileSize): String {
        val (w, h) = renderDims(size)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val metro = widgetMetro()
        val fonts = MetroFonts(app)
        val canvas = Canvas(bmp)
        CustomWidgetRenderer.draw(app, canvas, spec, w.toFloat(), h.toFloat(), metro, fonts, System.currentTimeMillis(), size)
        if (metro.rounded) canvas.bakeCorners(w.toFloat(), h.toFloat(), fonts.dp(CORNER_DP), metro.bg)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bmp.recycle()
        return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    private fun executeCommandSync(cmd: String, args: List<String>, who: String, chat: String = ""): Pair<Boolean, String> = synchronized(controlLock) {
        handleWidgetCommand(cmd, args, who, chat)?.let { return@synchronized it }
        val service = PhoneControlService.instance
        if (cmd == "shot") {
            if (service != null) onAction(displayName(who), "taking a screenshot")
            val b64 = service?.screenshotBase64()
            return@synchronized if (b64 != null) {
                true to b64
            } else {
                false to (if (service == null) OFF else "could not take a screenshot")
            }
        }
        if (service == null) return@synchronized false to OFF
        service.handle(cmd, args, displayName(who))
    }

    internal fun onCommand(id: String, cmd: String, args: List<String>, who: String, chat: String = "") {
        control.execute {
            handleWidgetCommand(cmd, args, who, chat)?.let { (ok, text) ->
                if (cmd == "widget-render" && ok) Termux.script(app, "lumo-put", listOf(id, "shot"), stdin = text) else reply(id, ok, text)
                return@execute
            }
            val service = PhoneControlService.instance
            if (cmd == "shot") {
                if (service != null) onAction(displayName(who), "taking a screenshot")
                val b64 = service?.screenshotBase64()
                if (b64 != null) {
                    Termux.script(app, "lumo-put", listOf(id, "shot"), stdin = b64)
                } else {
                    reply(id, false, if (service == null) OFF else "could not take a screenshot")
                }
                return@execute
            }
            if (service == null) {
                reply(id, false, OFF)
                return@execute
            }
            val (ok, text) = service.handle(cmd, args, displayName(who))
            reply(id, ok, text)
        }
    }

    private fun displayName(raw: String): String = AGENTS.firstOrNull { it.first.equals(raw, ignoreCase = true) }?.second ?: raw

    internal fun onAction(who: String, label: String) {
        val agent = AGENTS.firstOrNull { it.second == who || it.first == who }?.first ?: return
        mainHandler.post {
            val s = state.value
            val threadId = s.threads.firstOrNull { it.agent == agent && it.id in s.running }?.id ?: return@post
            openDelta.remove(threadId)
            val last = s.thread(threadId)?.lines?.lastOrNull()
            if (last?.role == 't' && last.text == label) return@post
            appendLine(threadId, ChatLine('t', label))
        }
    }

    private fun reply(id: String, ok: Boolean, text: String) {
        Termux.script(app, "lumo-put", listOf(id), stdin = (if (ok) "ok\n" else "err\n") + text + "\n")
    }

    private fun updateThread(threadId: String, f: (ChatThread) -> ChatThread) {
        state.update { s ->
            s.copy(threads = s.threads.map { if (it.id == threadId) f(it) else it })
        }
    }

    private fun appendLine(threadId: String, line: ChatLine) {
        val now = System.currentTimeMillis()
        updateThread(threadId) { t ->
            val list = t.lines + line
            t.copy(
                updatedAtMs = now,
                lines = ChatHistoryCodec.trimLines(list)
            )
        }
    }

    private fun showWidgetCard(threadId: String, widgetId: String): Boolean {
        val thread = state.value.thread(threadId) ?: return false
        val last = thread.lines.lastOrNull()
        if (last != null && last.role == 'w' && last.text == widgetId) return false
        val now = System.currentTimeMillis()
        updateThread(threadId) { t ->
            val kept = t.lines.filterNot { it.role == 'w' && it.text == widgetId }
            t.copy(updatedAtMs = now, lines = ChatHistoryCodec.trimLines(kept + ChatLine('w', widgetId)))
        }
        return true
    }

    private fun updateAgent(id: String, f: (AgentInfo) -> AgentInfo) {
        state.update { s -> s.copy(agents = s.agents.map { if (it.id == id) f(it) else it }) }
    }

    private fun saveThreads() {
        prefs.edit().putString(K_THREADS, ChatHistoryCodec.encodeThreads(state.value.threads)).apply()
    }

    private fun notifyDone(thread: ChatThread) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Assistant", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val last = thread.lines.lastOrNull { it.role == 'a' || it.role == 'e' }?.text ?: "done"
        val open = Intent(app, AppEntryPoints.chatActivity())
            .setAction(ACTION_CHAT)
            .putExtra(EXTRA_AGENT, thread.agent)
            .putExtra(EXTRA_THREAD, thread.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(app, thread.agent.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(app, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(app))
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(AGENTS.firstOrNull { it.first == thread.agent }?.second ?: thread.agent)
            .setContentText(last.take(200))
            .setStyle(Notification.BigTextStyle().bigText(last.take(1200)))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFY_BASE + AGENTS.indexOfFirst { it.first == thread.agent }, n) }
    }

    private fun setupScript(): String {
        val sb = StringBuilder(32_000)
        sb.append("set -e\numask 077\n")
        sb.append("L=\"\$HOME/.lumo\"\nmkdir -p \"\$L/bin\" \"\$L/inbox\" \"\$L/run\" \"\$L/shots\" \"\$HOME/lumo/.agents/skills/lumo-widget\" \"\$HOME/lumo/.claude/skills/lumo-widget\"\n")
        fun file(dest: String, asset: String) {
            val body = app.assets.open("termux/$asset").bufferedReader().use { it.readText() }
            sb.append("cat > \"").append(dest).append("\" <<'__LUMO_EOF__'\n").append(body)
            if (!body.endsWith("\n")) sb.append('\n')
            sb.append("__LUMO_EOF__\n")
        }
        for (b in BIN_FILES) file("\$L/bin/$b", b)
        file("\$L/env", "env")
        sb.append("printf '\\nexport LUMO_PKG=%s\\nexport LUMO_SETUP_ACTIVITY=%s\\n' '")
            .append(app.packageName)
            .append("' '")
            .append(AppEntryPoints.setupActivity().name)
            .append("' >> \"\$L/env\"\n")
        file("\$L/HELP", "HELP")
        file("\$L/claude.jq", "claude.jq")
        file("\$L/agy.jq", "agy.jq")
        file("\$HOME/lumo/PHONE.md", "PHONE.md")
        for (part in listOf("SKILL", "REFERENCE", "EXAMPLES")) {
            file("\$HOME/lumo/.agents/skills/lumo-widget/$part.md", "lumo-widget.$part.md")
            sb.append("ln -sf ../../../.agents/skills/lumo-widget/$part.md \"\$HOME/lumo/.claude/skills/lumo-widget/$part.md\"\n")
        }
        sb.append("chmod 700 \"\$L\"/bin/*\n")
        sb.append("printf '%s' '").append(token).append("' > \"\$L/token\"\n")
        sb.append("ln -sf PHONE.md \"\$HOME/lumo/AGENTS.md\"\nln -sf PHONE.md \"\$HOME/lumo/GEMINI.md\"\n")
        sb.append("touch \"\$HOME/.bashrc\"\ngrep -q '.lumo/env' \"\$HOME/.bashrc\" || echo '. \"\$HOME/.lumo/env\"' >> \"\$HOME/.bashrc\"\n")
        sb.append("export DEBIAN_FRONTEND=noninteractive\n")
        sb.append("if ! command -v jq >/dev/null || ! command -v setsid >/dev/null; then\n")
        sb.append("  apt-get update -y >/dev/null 2>&1 || true\n")
        sb.append("  apt-get install -y -o Dpkg::Options::=--force-confold jq util-linux >/dev/null\n")
        sb.append("fi\n")
        sb.append("date +%s > \"\$L/version\"\necho LUMO_READY\n")
        return sb.toString()
    }

    companion object {
        val AGENTS = listOf("claude" to "claude", "antigravity" to "antigravity")
        const val PASTE_LINE = "mkdir -p ~/.termux && echo allow-external-apps=true >> ~/.termux/termux.properties && termux-reload-settings"
        const val ACTION_CHAT = "com.krnl.launcher.AI_CHAT"
        const val ACTION_SETUP = "com.krnl.launcher.AI_SETUP"
        const val EXTRA_AGENT = "agent"
        const val EXTRA_THREAD = "thread"
        private const val OFF = "phone control is off. Tell the user to turn on Lumo phone control (Lumo settings, ai mode)."
        private val BIN_FILES = listOf("lumo", "lumo-put", "lumo-run", "lumo-stop", "lumo-install", "lumo-status", "lumo-login")
        private const val WIDGET_MAKER_PROMPT = "[WIDGET MAKER MODE] Use the lumo-widget skill (.agents/skills/lumo-widget/SKILL.md, then REFERENCE.md and EXAMPLES.md beside it) to build or update the requested widget. Save with lumo widget-save, then check it with lumo widget-render before replying."

        private const val K_TOKEN = "token"
        private const val K_PUSHED = "pushed"
        private const val K_SESSION = "session_"
        private const val K_CHATS = "chats"
        private const val K_THREADS = "threads_v1"
        private const val K_ACTIVE = "active_"
        private const val K_MODEL = "model_"
        private const val K_MODELS_LIST = "models_list_"
        private const val K_INST = "inst_"
        private const val K_VER = "ver_"
        private const val K_AUTH = "auth_"
        private const val K_LINKED = "linked"
        private const val K_PREPARED = "prepared"
        private const val K_LAST = "last_agent"
        private const val K_ASK = "ask_risky"
        private const val CHANNEL = "assistant"
        private const val NOTIFY_BASE = 7300

        fun defaultModelsFor(agent: String): List<ModelOption> = when (agent) {
            "claude" -> listOf(
                ModelOption("", "default", "recommended for your plan"),
                ModelOption("sonnet", "sonnet", "fast and smart for daily tasks"),
                ModelOption("opus", "opus", "deepest reasoning"),
                ModelOption("haiku", "haiku", "fastest, lightest")
            )
            else -> listOf(
                ModelOption("", "default", "account default"),
                ModelOption("gemini-2.5-pro", "gemini 2.5 pro", "strongest reasoning"),
                ModelOption("gemini-2.5-flash", "gemini 2.5 flash", "fast everyday tasks"),
                ModelOption("claude-sonnet-4-5", "claude sonnet", "balanced coding and phone tasks")
            )
        }

        @Volatile private var inst: AiHub? = null

        fun get(context: Context): AiHub = inst ?: synchronized(this) {
            inst ?: AiHub(context.applicationContext).also { inst = it }
        }

        fun peek(): AiHub? = inst
    }
}
