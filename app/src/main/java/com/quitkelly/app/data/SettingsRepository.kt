package com.quitkelly.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.quitkelly.app.data.news.NewsSourceCatalog
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** 主题模式：system=跟随系统，light=亮色，dark=暗色。 */
enum class ThemeMode(val value: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun from(value: String?): ThemeMode = entries.find { it.value == value } ?: SYSTEM
    }
}

data class AppSettings(
    val model: String = "deepseek-flash",
    val dailyHour: Int = 8,
    val dailyMinute: Int = 30,
    val enabledSources: Set<String> = NewsSourceCatalog.defaultIds,
    val customRssUrls: List<String> = emptyList(),
    val notificationsEnabled: Boolean = true,
    val currentAgentId: String = BuiltInAgents.DEFAULT_ID,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** 语音朗读语速，1.0 为正常，支持 1.25 / 1.5 / 2.0。 */
    val speechRate: Float = 1.0f
)

private val Context.kellyDataStore by preferencesDataStore(name = "kelly_settings")

private val KEY_HOUR = intPreferencesKey("daily_hour")
private val KEY_MINUTE = intPreferencesKey("daily_minute")
private val KEY_SOURCES = stringPreferencesKey("enabled_sources")
private val KEY_RSS = stringPreferencesKey("custom_rss")
private val KEY_NOTIFY = booleanPreferencesKey("notifications_enabled")
private val KEY_CURRENT_AGENT = stringPreferencesKey("current_agent_id")
private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
private val KEY_SPEECH_RATE = floatPreferencesKey("speech_rate")
private val KEY_SOURCES_MIGRATED = booleanPreferencesKey("sources_migrated_v4")

private val DEFAULT_SOURCES = NewsSourceCatalog.defaultIds.joinToString(",")

class SettingsRepository(context: Context) {

    private val dataStore = context.applicationContext.kellyDataStore

    val flow: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            AppSettings(
                model = "deepseek-flash",
                dailyHour = (prefs[KEY_HOUR] ?: 8).coerceIn(0, 23),
                dailyMinute = (prefs[KEY_MINUTE] ?: 30).coerceIn(0, 59),
                enabledSources = (prefs[KEY_SOURCES] ?: DEFAULT_SOURCES)
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet(),
                customRssUrls = parseRssUrls(prefs[KEY_RSS] ?: ""),
                notificationsEnabled = prefs[KEY_NOTIFY] ?: true,
                currentAgentId = prefs[KEY_CURRENT_AGENT] ?: BuiltInAgents.DEFAULT_ID,
                themeMode = ThemeMode.from(prefs[KEY_THEME_MODE]),
                speechRate = (prefs[KEY_SPEECH_RATE] ?: 1.0f).coerceIn(0.5f, 3.0f)
            )
        }

    suspend fun snapshot(): AppSettings = flow.first()

    suspend fun migrateSourceDefaults() {
        dataStore.edit { prefs ->
            if (prefs[KEY_SOURCES_MIGRATED] == true) return@edit
            val stored = prefs[KEY_SOURCES]
            val ids = if (stored.isNullOrBlank()) {
                NewsSourceCatalog.defaultIds
            } else {
                stored.split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            }
            prefs[KEY_SOURCES] = (ids + NewsSourceCatalog.newIds).joinToString(",")
            prefs[KEY_SOURCES_MIGRATED] = true
        }
    }

    suspend fun setDailyTime(hour: Int, minute: Int) {
        dataStore.edit {
            it[KEY_HOUR] = hour.coerceIn(0, 23)
            it[KEY_MINUTE] = minute.coerceIn(0, 59)
        }
    }

    suspend fun setEnabledSources(ids: Set<String>) {
        dataStore.edit { it[KEY_SOURCES] = ids.joinToString(",") }
    }

    suspend fun setCustomRss(raw: String) {
        dataStore.edit { it[KEY_RSS] = raw }
    }

    suspend fun setNotifications(enabled: Boolean) {
        dataStore.edit { it[KEY_NOTIFY] = enabled }
    }

    suspend fun setCurrentAgentId(agentId: String) {
        dataStore.edit { it[KEY_CURRENT_AGENT] = agentId }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[KEY_THEME_MODE] = mode.value }
    }

    suspend fun setSpeechRate(rate: Float) {
        dataStore.edit { it[KEY_SPEECH_RATE] = rate.coerceIn(0.5f, 3.0f) }
    }

    private fun parseRssUrls(raw: String): List<String> {
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
            .toList()
    }
}
