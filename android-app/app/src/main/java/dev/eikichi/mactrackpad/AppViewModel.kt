package dev.eikichi.mactrackpad

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.eikichi.mactrackpad.net.ConnectionManager
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.net.Discovery
import dev.eikichi.mactrackpad.net.Pairing
import dev.eikichi.mactrackpad.net.PairingRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = PairingRepository(app)
    val discovery = Discovery(app)
    val connection = ConnectionManager(viewModelScope, repo, "${Build.MANUFACTURER} ${Build.MODEL}")
    val pairing = repo.pairing.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var autoConnectJob: Job? = null

    /**
     * Reconnect to the saved Mac. [pairing] starts at null because DataStore is read
     * asynchronously, so wait for the first stored pairing instead of sampling `.value`.
     * Repeated calls are no-ops while a wait is pending or a connection already exists.
     */
    fun autoConnect() {
        if (autoConnectJob?.isActive == true) return
        if (connection.state.value.let { it is ConnectionState.Connected || it is ConnectionState.Connecting }) return
        autoConnectJob = viewModelScope.launch {
            val p: Pairing = repo.pairing.filterNotNull().first()
            val s = connection.state.value
            if (s is ConnectionState.Connected || s is ConnectionState.Connecting) return@launch
            connection.connect(p.host, p.port, p.token)
        }
    }

    fun unpair() {
        autoConnectJob?.cancel()
        viewModelScope.launch { connection.disconnect(); repo.clear() }
    }

    override fun onCleared() { discovery.stop() }
}
