package dev.eikichi.mactrackpad.net

import kotlinx.coroutines.flow.MutableStateFlow

class FakePairingStore : PairingStore {
    override val pairing = MutableStateFlow<Pairing?>(null)
    override suspend fun deviceId() = "test-device"
    override suspend fun save(p: Pairing) { pairing.value = p }
    override suspend fun updateHost(host: String, port: Int) { pairing.value = pairing.value?.copy(host = host, port = port) }
    override suspend fun clear() { pairing.value = null }
}
