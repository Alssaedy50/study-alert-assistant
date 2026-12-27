package com.studyalert.assistant.data

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("study_alert_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    fun loadSettings(): AppSettings {
        val raw = prefs.getString("app_settings", null) ?: return AppSettings()
        return runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
    }

    fun saveSettings(settings: AppSettings) {
        prefs.edit().putString("app_settings", json.encodeToString(settings)).apply()
    }

    fun loadCachedEvents(): List<StudyEvent> {
        val raw = prefs.getString("cached_events", null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<StudyEvent>>(raw) }.getOrDefault(emptyList())
    }

    fun saveCachedEvents(events: List<StudyEvent>) {
        prefs.edit().putString("cached_events", json.encodeToString(events)).apply()
    }
}
