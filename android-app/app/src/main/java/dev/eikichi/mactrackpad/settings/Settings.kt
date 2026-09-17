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
    val udpMove: Boolean = true,
    val bleMove: Boolean = false,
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
        val udpMove = booleanPreferencesKey("udpMove")
        val bleMove = booleanPreferencesKey("bleMove")
    }

    /** Reads all persisted keys, applying [Settings]'s defaults and coercing untrusted values. */
    private fun Preferences.toSettings(): Settings {
        val defaults = Settings()
        val rawMode = this[K.textSendMode] ?: defaults.textSendMode
        return Settings(
            sensitivity = (this[K.sensitivity] ?: defaults.sensitivity)
                .coerceIn(Settings.SENSITIVITY_MIN, Settings.SENSITIVITY_MAX),
            scrollInvert = this[K.scrollInvert] ?: defaults.scrollInvert,
            tapToClick = this[K.tapToClick] ?: defaults.tapToClick,
            volumeSwap = this[K.volumeSwap] ?: defaults.volumeSwap,
            textSendMode = if (rawMode == "LIVE" || rawMode == "BATCH") rawMode else "LIVE",
            udpMove = this[K.udpMove] ?: defaults.udpMove,
            bleMove = this[K.bleMove] ?: defaults.bleMove,
        )
    }

    val settings: Flow<Settings> = context.settingsStore.data.map { it.toSettings() }

    suspend fun update(transform: (Settings) -> Settings) {
        context.settingsStore.edit { p ->
            val cur = p.toSettings()
            val s = transform(cur)
            p[K.sensitivity] = s.sensitivity.coerceIn(Settings.SENSITIVITY_MIN, Settings.SENSITIVITY_MAX)
            p[K.scrollInvert] = s.scrollInvert
            p[K.tapToClick] = s.tapToClick
            p[K.volumeSwap] = s.volumeSwap
            p[K.textSendMode] = s.textSendMode
            p[K.udpMove] = s.udpMove
            p[K.bleMove] = s.bleMove
        }
    }
}
