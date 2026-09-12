package dev.eikichi.mactrackpad.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore("settings")

data class Settings(
    val sensitivity: Float = 1.0f,
    val scrollInvert: Boolean = false,
    val tapToClick: Boolean = true,
    val volumeSwap: Boolean = false,
    val textSendMode: String = "LIVE",
) {
    companion object {
        const val SENSITIVITY_MIN = 0.5f
        const val SENSITIVITY_MAX = 3.0f
    }
}

class SettingsRepository(private val context: Context) {
    private object K {
        val sensitivity = floatPreferencesKey("sensitivity")
        val scrollInvert = booleanPreferencesKey("scrollInvert")
        val tapToClick = booleanPreferencesKey("tapToClick")
        val volumeSwap = booleanPreferencesKey("volumeSwap")
        val textSendMode = stringPreferencesKey("textSendMode")
    }

    val settings: Flow<Settings> = context.settingsStore.data.map { p ->
        Settings(
            sensitivity = (p[K.sensitivity] ?: 1.0f).coerceIn(Settings.SENSITIVITY_MIN, Settings.SENSITIVITY_MAX),
            scrollInvert = p[K.scrollInvert] ?: false,
            tapToClick = p[K.tapToClick] ?: true,
            volumeSwap = p[K.volumeSwap] ?: false,
            textSendMode = p[K.textSendMode] ?: "LIVE",
        )
    }

    suspend fun update(transform: (Settings) -> Settings) {
        context.settingsStore.edit { p ->
            val cur = Settings(
                p[K.sensitivity] ?: 1.0f, p[K.scrollInvert] ?: false, p[K.tapToClick] ?: true,
                p[K.volumeSwap] ?: false, p[K.textSendMode] ?: "LIVE",
            )
            val s = transform(cur)
            p[K.sensitivity] = s.sensitivity.coerceIn(Settings.SENSITIVITY_MIN, Settings.SENSITIVITY_MAX)
            p[K.scrollInvert] = s.scrollInvert
            p[K.tapToClick] = s.tapToClick
            p[K.volumeSwap] = s.volumeSwap
            p[K.textSendMode] = s.textSendMode
        }
    }
}
