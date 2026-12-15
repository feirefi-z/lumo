package com.krnl.launcher.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.krnl.launcher.domain.CustomWidgetCodec
import com.krnl.launcher.domain.CustomWidgetKeys
import com.krnl.launcher.domain.CustomWidgetRuntime
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.util.StateHolder

class CustomWidgetStore private constructor(app: Context) {

    private val prefs: SharedPreferences = app.getSharedPreferences("lumo_custom_widgets", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    val widgets = StateHolder(CustomWidgetCodec.decodeList(prefs.getString(K_LIST, null)))

    private var pendingWrite = false
    private val persistNow = Runnable { write() }

    fun list(): List<CustomWidgetSpec> = widgets.value

    fun get(id: String): CustomWidgetSpec? = widgets.value.firstOrNull { it.id == id }

    fun getByKey(key: String): CustomWidgetSpec? = CustomWidgetKeys.idOf(key)?.let { get(it) }

    fun save(spec: CustomWidgetSpec): CustomWidgetSpec {
        val merged = CustomWidgetRuntime.mergeForSave(get(spec.id), spec, System.currentTimeMillis())
        widgets.update { cur -> (listOf(merged) + cur.filterNot { it.id == merged.id }).take(CustomWidgetCodec.MAX_WIDGETS) }
        persist(immediate = true)
        return merged
    }

    fun put(spec: CustomWidgetSpec, immediate: Boolean = true) {
        var found = false
        widgets.update { list ->
            list.map {
                if (it.id == spec.id) {
                    found = true
                    spec
                } else {
                    it
                }
            }
        }
        if (found) persist(immediate)
    }

    fun delete(id: String): Boolean {
        val before = widgets.value.size
        widgets.update { cur -> cur.filterNot { it.id == id } }
        val removed = widgets.value.size != before
        if (removed) persist(immediate = true)
        return removed
    }

    private fun persist(immediate: Boolean) {
        main.removeCallbacks(persistNow)
        if (immediate) {
            write()
        } else {
            pendingWrite = true
            main.postDelayed(persistNow, 4_000L)
        }
    }

    private fun write() {
        pendingWrite = false
        prefs.edit().putString(K_LIST, CustomWidgetCodec.encodeList(widgets.value)).apply()
    }

    fun flush() {
        if (pendingWrite) {
            main.removeCallbacks(persistNow)
            write()
        }
    }

    companion object {
        private const val K_LIST = "widgets_json"
        @Volatile private var inst: CustomWidgetStore? = null

        fun get(context: Context): CustomWidgetStore =
            inst ?: synchronized(this) { inst ?: CustomWidgetStore(context.applicationContext).also { inst = it } }

        fun peek(): CustomWidgetStore? = inst
    }
}
