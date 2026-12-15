package com.krnl.launcher.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.krnl.launcher.domain.CustomWidgetCodec
import com.krnl.launcher.domain.CustomWidgetSpec
import com.krnl.launcher.util.StateHolder

class CustomWidgetStore private constructor(app: Context) {

    private val prefs: SharedPreferences = app.getSharedPreferences("lumo_custom_widgets", Context.MODE_PRIVATE)
    val widgets = StateHolder(CustomWidgetCodec.decodeList(prefs.getString(K_LIST, null)))

    fun list(): List<CustomWidgetSpec> = widgets.value

    fun get(id: String): CustomWidgetSpec? = widgets.value.firstOrNull { it.id == id }

    fun getByKey(key: String): CustomWidgetSpec? {
        val id = com.krnl.launcher.domain.CustomWidgetKeys.idOf(key) ?: return null
        return get(id)
    }

    fun save(spec: CustomWidgetSpec): CustomWidgetSpec {
        val now = System.currentTimeMillis()
        val existing = get(spec.id)
        val merged = if (existing != null && spec.counter == 0 && existing.counter != 0 && spec.onTap == existing.onTap) {
            spec.copy(counter = existing.counter, toggled = existing.toggled, updatedAtMs = now)
        } else {
            spec.copy(updatedAtMs = now)
        }
        widgets.update { cur ->
            val rest = cur.filterNot { it.id == merged.id }
            (listOf(merged) + rest).take(CustomWidgetCodec.MAX_WIDGETS)
        }
        persist()
        return merged
    }

    fun delete(id: String): Boolean {
        val before = widgets.value.size
        widgets.update { cur -> cur.filterNot { it.id == id } }
        val removed = widgets.value.size != before
        if (removed) persist()
        return removed
    }

    fun applyTap(id: String): CustomWidgetSpec? {
        val cur = get(id) ?: return null
        val next = CustomWidgetCodec.applyTapAction(cur) ?: return null
        widgets.update { list -> list.map { if (it.id == id) next else it } }
        persist()
        return next
    }

    fun updateFetched(updated: CustomWidgetSpec) {
        widgets.update { list ->
            list.map { cur ->
                if (cur.id == updated.id) {
                    cur.copy(vars = updated.vars, lastFetchMs = updated.lastFetchMs)
                } else {
                    cur
                }
            }
        }
        persist()
    }

    private fun persist() {
        prefs.edit().putString(K_LIST, CustomWidgetCodec.encodeList(widgets.value)).apply()
    }

    companion object {
        private const val K_LIST = "widgets_json"
        @Volatile private var inst: CustomWidgetStore? = null

        fun get(context: Context): CustomWidgetStore =
            inst ?: synchronized(this) { inst ?: CustomWidgetStore(context.applicationContext).also { inst = it } }

        fun peek(): CustomWidgetStore? = inst
    }
}
