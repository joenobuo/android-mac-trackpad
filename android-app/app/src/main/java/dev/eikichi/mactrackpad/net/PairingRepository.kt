package dev.eikichi.mactrackpad.net

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("pairing")

data class Pairing(val host: String, val port: Int, val token: String, val macAddr: String, val hostName: String)

/** Test seam: lets `ConnectionManager` be exercised against a fake without touching DataStore. */
interface PairingStore {
    val pairing: Flow<Pairing?>
    suspend fun deviceId(): String
    suspend fun save(p: Pairing)
    suspend fun updateHost(host: String, port: Int)
    suspend fun clear()
}

class PairingRepository(private val context: Context) : PairingStore {
    private object K {
        val host = stringPreferencesKey("host")
        val port = intPreferencesKey("port")
        val token = stringPreferencesKey("token")
        val macAddr = stringPreferencesKey("macAddr")
        val hostName = stringPreferencesKey("hostName")
        val deviceId = stringPreferencesKey("deviceId")
    }

    override val pairing: Flow<Pairing?> = context.dataStore.data.map { p ->
        val host = p[K.host] ?: return@map null
        val token = p[K.token] ?: return@map null
        Pairing(host, p[K.port] ?: 47800, token, p[K.macAddr] ?: "", p[K.hostName] ?: host)
    }

    override suspend fun deviceId(): String {
        val existing = context.dataStore.data.first()[K.deviceId]
        if (existing != null) return existing
        val id = UUID.randomUUID().toString()
        context.dataStore.edit { it[K.deviceId] = id }
        return id
    }

    override suspend fun save(p: Pairing) {
        context.dataStore.edit {
            it[K.host] = p.host; it[K.port] = p.port; it[K.token] = p.token
            it[K.macAddr] = p.macAddr; it[K.hostName] = p.hostName
        }
    }

    override suspend fun updateHost(host: String, port: Int) {
        context.dataStore.edit {
            it[K.host] = host; it[K.port] = port
        }
    }

    override suspend fun clear() {
        context.dataStore.edit {
            it.remove(K.host); it.remove(K.port); it.remove(K.token); it.remove(K.macAddr); it.remove(K.hostName)
        }
    }
}
