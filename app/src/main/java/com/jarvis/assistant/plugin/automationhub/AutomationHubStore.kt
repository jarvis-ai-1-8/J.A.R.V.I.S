package com.jarvis.assistant.plugin.automationhub

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

interface AutomationHubStateStore {
    fun read(): String?
    fun write(value: String)
}

class SharedPrefsAutomationHubStore(context: Context) : AutomationHubStateStore {
    private val prefs = context.applicationContext.getSharedPreferences("jarvis_automation_hub", Context.MODE_PRIVATE)
    override fun read(): String? = prefs.getString("runs_v1", null)
    override fun write(value: String) { prefs.edit().putString("runs_v1", value).apply() }
}

class InMemoryAutomationHubStore(initial: String? = null) : AutomationHubStateStore {
    private var value: String? = initial
    override fun read(): String? = value
    override fun write(value: String) { this.value = value }
}

class AutomationHubLogStore(
    private val store: AutomationHubStateStore,
    private val gson: Gson = Gson(),
    private val maxRecords: Int = 50
) {
    @Synchronized
    fun list(): List<HubRunRecord> = load().sortedByDescending { it.startedAtMs }

    @Synchronized
    fun get(runId: String): HubRunRecord? = load().find { it.runId == runId }

    @Synchronized
    fun save(record: HubRunRecord) {
        val all = load().toMutableList()
        val idx = all.indexOfFirst { it.runId == record.runId }
        if (idx >= 0) all[idx] = record else all.add(record)
        val trimmed = all.sortedByDescending { it.startedAtMs }.take(maxRecords)
        store.write(gson.toJson(trimmed))
    }

    @Synchronized
    fun clear() {
        store.write("[]")
    }

    private fun load(): List<HubRunRecord> {
        val raw = store.read() ?: return emptyList()
        return try {
            val type = object : TypeToken<List<HubRunRecord>>() {}.type
            gson.fromJson<List<HubRunRecord>>(raw, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }
}
