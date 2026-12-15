package com.krnl.launcher.ui

import com.krnl.launcher.KrnlApplication
import com.krnl.launcher.data.model.AppEntry
import com.krnl.launcher.data.repository.PayAction
import com.krnl.launcher.data.repository.StartPrefs
import com.krnl.launcher.data.repository.CustomWidgetStore
import com.krnl.launcher.data.repository.TileIcon
import com.krnl.launcher.domain.CustomWidgetKeys
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.domain.AppGroups
import com.krnl.launcher.domain.StartLayout
import com.krnl.launcher.domain.StartTile
import com.krnl.launcher.domain.TileSize
import com.krnl.launcher.domain.WidgetKind
import com.krnl.launcher.ui.lumia.PayTap
import com.krnl.launcher.util.StateHolder
import java.util.concurrent.CopyOnWriteArrayList

data class StartUi(
    val prefs: StartPrefs = StartPrefs(),
    val tiles: List<Pair<StartTile, AppEntry?>> = emptyList(),
    val groups: List<Pair<String, List<AppEntry>>> = emptyList(),
    val pinned: Set<String> = emptySet(),
    val loaded: Boolean = false
)

class StartController(private val krnl: KrnlApplication) {

    private val apps = krnl.appRepository
    private val start = krnl.startRepository
    private val icons = krnl.tileIconCache

    private val messageListeners = CopyOnWriteArrayList<(String) -> Unit>()
    val ui = StateHolder(StartUi(prefs = start.state.value))

    @Volatile
    private var syncedRealApps = false

    init {
        apps.apps.observe { list ->
            recompute()
            if (apps.hasFullList && list.isNotEmpty()) {
                if (!syncedRealApps) {
                    syncedRealApps = true
                    onAppsLoaded(list)
                } else {
                    pruneInstalled(list)
                }
            }
        }
        start.state.observe { recompute() }
    }

    private fun recompute() {
        val list = apps.apps.value
        val prefs = start.state.value
        krnl.ioExecutor.execute {
            val byKey = HashMap<String, AppEntry>(list.size * 2)
            for (a in list) byKey[a.key] = a
            val tiles = ArrayList<Pair<StartTile, AppEntry?>>(prefs.tiles.size)
            val pinned = HashSet<String>(prefs.tiles.size * 2)
            for (t in prefs.tiles) {
                pinned.add(t.key)
                if (WidgetKind.isWidget(t.key) || CustomWidgetKeys.isCustom(t.key)) {
                    tiles.add(t to null)
                } else {
                    byKey[t.key]?.let { tiles.add(t to it) }
                }
            }
            val groups = AppGroups.group(list) { it.label }
            ui.value = StartUi(
                prefs = prefs,
                tiles = tiles,
                groups = groups,
                pinned = pinned,
                loaded = list.isNotEmpty()
            )
        }
    }

    private fun onAppsLoaded(list: List<AppEntry>) {
        if (!start.state.value.initialized) {
            krnl.ioExecutor.execute {
                val slots = apps.resolveDefaultSlots(list)
                val taken = HashSet<String>()
                fun pick(spec: String): String? {
                    if (WidgetKind.isWidget(spec)) return spec.takeIf { taken.add(it) }
                    val key = if (spec.startsWith("#")) {
                        slots.getOrNull(spec.drop(1).toInt())
                    } else {
                        spec.split(',').firstNotNullOfOrNull { pkg ->
                            list.firstOrNull { it.packageName == pkg && it.key !in taken }?.key
                        }
                    }
                    return key?.takeIf { taken.add(it) }
                }
                val seeded = MOSAIC.mapNotNull { (spec, size) -> pick(spec)?.let { it to size } }
                val fill = slots.filterNotNull().filter { it !in taken }.map { it to TileSize.SMALL }
                start.seedIfNeeded(seeded + fill)
            }
        } else {
            pruneInstalled(list)
            start.migrateOnce("widgets_v1") { tiles ->
                val add = listOf(
                    StartTile(WidgetKind.WELLBEING.key, TileSize.MEDIUM),
                    StartTile(WidgetKind.NOTES.key, TileSize.MEDIUM)
                ).filter { w -> tiles.none { it.key == w.key } }
                val at = minOf(5, tiles.size)
                tiles.take(at) + add + tiles.drop(at)
            }
        }
    }

    private fun pruneInstalled(list: List<AppEntry>) {
        if (!start.state.value.initialized) return
        val installed = list.mapTo(HashSet()) { it.key }
        val customStore = CustomWidgetStore.get(krnl)
        start.updateTiles { StartLayout.prune(it) { k -> k in installed || WidgetKind.of(k) != null || customStore.getByKey(k) != null } }
    }

    fun observeMessages(listener: (String) -> Unit): () -> Unit {
        messageListeners.add(listener)
        return { messageListeners.remove(listener) }
    }

    private fun emitMessage(msg: String) {
        for (l in messageListeners) l(msg)
    }

    fun peekIcon(app: AppEntry): TileIcon? = icons.peek(app)
    fun loadIconAsync(app: AppEntry, onLoaded: (TileIcon?) -> Unit) = icons.loadAsync(app, onLoaded)

    fun launch(app: AppEntry) {
        if (!apps.launch(app)) emitMessage("can't open ${app.label.lowercase()}")
    }

    fun pin(app: AppEntry) {
        if (app.key in ui.value.pinned) return
        if (start.state.value.tiles.size >= StartLayout.MAX_TILES) {
            emitMessage("start is full")
            return
        }
        start.updateTiles { StartLayout.pin(it, app.key) }
    }

    val notes get() = krnl.notesRepository.notes
    val widgetData get() = krnl.widgetRepository.data

    fun refreshWidgets() {
        val kinds = ui.value.tiles.mapNotNullTo(HashSet()) { WidgetKind.of(it.first.key) }
        if (kinds.isNotEmpty()) krnl.widgetRepository.refresh(kinds)
    }

    fun toggleWidget(kind: WidgetKind): Boolean {
        if (kind.key in ui.value.pinned) {
            unpin(kind.key)
            return false
        }
        if (start.state.value.tiles.size >= StartLayout.MAX_TILES) {
            emitMessage("start is full")
            return false
        }
        start.updateTiles { StartLayout.pin(it, kind.key, kind.size) }
        return true
    }

    fun toggleCustomWidget(spec: CustomWidgetSpec): Boolean {
        val key = spec.tileKey
        if (key in ui.value.pinned) {
            unpin(key)
            return false
        }
        if (start.state.value.tiles.size >= StartLayout.MAX_TILES) {
            emitMessage("start is full")
            return false
        }
        start.updateTiles { StartLayout.pin(it, key, spec.size) }
        return true
    }

    fun pinCustomWidget(spec: CustomWidgetSpec): Boolean {
        val key = spec.tileKey
        if (key in ui.value.pinned) return true
        if (start.state.value.tiles.size >= StartLayout.MAX_TILES) {
            emitMessage("start is full")
            return false
        }
        start.updateTiles { StartLayout.pin(it, key, spec.size) }
        return true
    }

    fun deleteCustomWidget(id: String) {
        val key = CustomWidgetKeys.keyFor(id)
        if (key in ui.value.pinned) unpin(key)
        CustomWidgetStore.get(krnl).delete(id)
    }

    fun widgetTap(kind: WidgetKind) {
        val w = krnl.widgetRepository
        when (kind) {
            WidgetKind.WELLBEING -> w.openWellbeing()
            WidgetKind.MUSIC -> w.openMusicApp()
            WidgetKind.TORCH -> w.toggleTorch()
            WidgetKind.ALARM -> w.openAlarms()
            WidgetKind.PAY -> if (!w.pay(PayAction.SCAN)) emitMessage("install a UPI app first")
            WidgetKind.NAV -> w.openNav()
            WidgetKind.NOTES, WidgetKind.REMINDERS, WidgetKind.ASSISTANT, WidgetKind.DETOX -> Unit
        }
    }

    fun setTorchLevel(level: Int) = krnl.widgetRepository.setTorchLevel(level)

    fun payTap(tap: PayTap) {
        val action = when (tap) {
            PayTap.SCAN -> PayAction.SCAN
            PayTap.SEND -> PayAction.SEND
            PayTap.BALANCE -> PayAction.BALANCE
        }
        if (!krnl.widgetRepository.pay(action)) emitMessage("install a UPI app first")
    }

    fun payActions(): List<PayAction> {
        val pkg = krnl.payRepository.resolve(start.state.value.upiApp)?.packageName ?: return emptyList()
        return krnl.payRepository.available(pkg).ifEmpty { listOf(PayAction.SCAN) }
    }

    fun runPay(action: PayAction) {
        if (!krnl.widgetRepository.pay(action)) emitMessage("install a UPI app first")
    }

    fun upiLabel(): String = krnl.payRepository.resolve(start.state.value.upiApp)?.label?.lowercase() ?: "no UPI app installed"

    fun cycleUpiApp() {
        val next = krnl.payRepository.next(krnl.payRepository.resolve(start.state.value.upiApp)?.packageName.orEmpty()) ?: run {
            emitMessage("no UPI app installed")
            return
        }
        start.setUpiApp(next.packageName)
        krnl.widgetRepository.refreshPay()
    }

    fun payTo(vpa: String, amount: String?) {
        val pkg = krnl.payRepository.resolve(start.state.value.upiApp)?.packageName.orEmpty()
        if (!krnl.payRepository.payTo(pkg, vpa, amount)) emitMessage("no UPI app can take this payment")
    }

    val reminders get() = krnl.reminderRepository.reminders
    fun addReminder(text: String, atMs: Long) {
        krnl.reminderRepository.add(text, atMs)
        emitMessage("i'll remind you")
    }
    fun doneReminder(id: String) = krnl.reminderRepository.remove(id)
    fun snoozeReminder(id: String) = krnl.reminderRepository.snooze(id, 60 * 60_000L)

    fun musicPrev() = krnl.widgetRepository.prevMusic()
    fun musicToggle() = krnl.widgetRepository.tapMusic()
    fun musicNext() = krnl.widgetRepository.nextMusic()
    fun musicOpenApp(): Boolean = krnl.widgetRepository.openMusicApp()

    fun newNote(): String = krnl.notesRepository.create()
    fun saveNote(id: String, content: String) = krnl.notesRepository.update(id, content)
    fun deleteNote(id: String) = krnl.notesRepository.delete(id)
    fun closeNote(id: String) = krnl.notesRepository.dropIfBlank(id)

    fun appFor(key: String): AppEntry? = ui.value.tiles.firstOrNull { it.first.key == key }?.second

    fun unpin(key: String) = start.updateTiles { StartLayout.unpin(it, key) }
    fun resize(key: String) = start.updateTiles { StartLayout.resize(it, key) }
    fun move(key: String, toIndex: Int) = start.updateTiles { StartLayout.move(it, key, toIndex) }

    fun setAccent(name: String) = start.setAccent(name)
    fun setLight(light: Boolean) = start.setLight(light)
    fun setMoreTiles(more: Boolean) = start.setMoreTiles(more)
    fun setHaptics(on: Boolean) = start.setHaptics(on)
    fun setAppColors(on: Boolean) = start.setAppColors(on)
    fun setRounded(on: Boolean) = start.setRounded(on)

    fun appInfo(app: AppEntry) = apps.openAppInfo(app)
    fun uninstall(app: AppEntry) = apps.requestUninstall(app)
    fun openHomeSettings() = apps.openDefaultHomeSettings()
    fun resolveAllLabels() = apps.ensureAllLabelsResolved()

    fun lastWallpaperArgb() = start.lastWallpaperArgb()
    fun setLastWallpaperArgb(argb: Int) = start.setLastWallpaperArgb(argb)

    private companion object {
        private val S = TileSize.SMALL
        private val M = TileSize.MEDIUM
        private val W = TileSize.WIDE
        val MOSAIC: List<Pair<String, TileSize>> = listOf(
            "#0" to S, "#1" to S, "com.whatsapp,org.thoughtcrime.securesms" to S, "com.google.android.gm" to S,
            "#2" to M,
            "w:wellbeing" to M, "w:notes" to M,
            "com.spotify.music,com.google.android.apps.youtube.music" to M,
            "#5" to M,
            "com.google.android.youtube" to S, "org.telegram.messenger,com.instagram.android" to S, "#7" to S, "#10" to S,
            "com.anthropic.claude,com.openai.chatgpt" to M,
            "#6" to S, "#4" to S, "com.google.android.calendar" to S, "#9" to S,
            "#11" to M,
            "com.openai.chatgpt,com.deepseek.chat" to S, "com.google.android.apps.youtube.music" to S, "in.swiggy.android" to S, "com.application.zomato" to S,
            "#3" to W,
            "com.android.vending" to M,
            "org.lichess.mobileV2,com.chess" to S, "com.myntra.android" to S, "#8" to S, "com.grofers.customerapp,com.zeptoconsumerapp" to S,
            "com.instagram.android,com.twitter.android,com.reddit.frontpage,com.nextbillion.groww" to M,
            "com.google.android.apps.bard,com.deepseek.chat" to M,
            "com.rapido.passenger,com.ubercab" to S, "com.Dominos,com.ril.ajio" to S, "com.google.android.apps.authenticator2" to S, "com.digilocker.android,com.mygate.user" to S,
            "com.deepseek.chat,money.fold.marble" to M
        )
    }
}
