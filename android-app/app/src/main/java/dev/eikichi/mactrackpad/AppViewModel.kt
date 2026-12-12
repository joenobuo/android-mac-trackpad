package dev.eikichi.mactrackpad

import android.app.Application
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.eikichi.mactrackpad.gesture.VolumeAction
import dev.eikichi.mactrackpad.gesture.VolumeButtonMapper
import dev.eikichi.mactrackpad.net.BleChannel
import dev.eikichi.mactrackpad.net.BlePermissions
import dev.eikichi.mactrackpad.net.ConnectionManager
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.net.HostResolver
import dev.eikichi.mactrackpad.net.NetworkMonitor
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.net.Discovery
import dev.eikichi.mactrackpad.net.Pairing
import dev.eikichi.mactrackpad.net.PairingRepository
import dev.eikichi.mactrackpad.net.Tier
import dev.eikichi.mactrackpad.settings.Settings
import dev.eikichi.mactrackpad.settings.SettingsRepository
import dev.eikichi.mactrackpad.wake.WakeRunner
import dev.eikichi.mactrackpad.wake.WakeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = PairingRepository(app)
    val discovery = Discovery(app)
    val connection = ConnectionManager(
        viewModelScope, repo, "${Build.MANUFACTURER} ${Build.MODEL}",
        resolveHost = { name -> HostResolver(app).resolve(name, 3_000) },
        // Runtime-permission gate lives in BlePermissions; the settings subscription below
        // (setBleEnabled) decides whether the tier is actually turned on.
        bleFactory = { bleId, sid, onReady, onPong, onLost ->
            if (BlePermissions.granted(app)) BleChannel(getApplication(), bleId, sid, onReady, onPong, onLost) else null
        },
    )
    val pairing = repo.pairing.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val settingsRepo = SettingsRepository(app)
    val settings: StateFlow<Settings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())

    /** Mirrors MainActivity's settings screen visibility so volume keys pass through there. */
    var settingsOpen by mutableStateOf(false)

    private val networkMonitor = NetworkMonitor(app) { up -> if (up) connection.kick() else connection.onNetworkLost() }

    val volumeMapper = VolumeButtonMapper()

    /** Emitted when the window loses focus so the trackpad screen releases held modifiers. */
    private val _holdReleaseRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val holdReleaseRequests: SharedFlow<Unit> = _holdReleaseRequests.asSharedFlow()

    /** True while a volume button is held; disables finger taps so a drag/select can start. */
    var suppressTaps by mutableStateOf(false)
        private set

    private var autoConnectJob: Job? = null

    fun updateSettings(transform: (Settings) -> Settings) {
        viewModelScope.launch { settingsRepo.update(transform) }
    }

    /** Kick the connection on foreground, unless autoConnect() already has a fresh attempt in flight. */
    fun onForeground() {
        if (autoConnectJob?.isActive == true) return
        connection.kick()
    }

    val wakeState: StateFlow<WakeState> = WakeRunner.state
    val activeTier: StateFlow<Tier> = connection.activeTier

    /** Wake the paired Mac; on success reconnect immediately instead of waiting for backoff. */
    fun wake() {
        WakeRunner.start(getApplication<Application>())
    }

    private fun send(actions: List<VolumeAction>) {
        for (a in actions) when (a) {
            is VolumeAction.Button -> connection.send(Message.Btn(a.button, if (a.down) "d" else "u"))
        }
    }

    /**
     * Feed a hardware volume KeyEvent from the Activity. Sends the mapped button actions over the
     * connection, updates [suppressTaps], and returns whether the event was consumed (so the
     * Activity can swallow it to stop the system volume from changing).
     */
    fun onVolumeKey(down: Boolean, keyCode: Int, repeat: Int): Boolean {
        val (consumed, actions) = if (down) volumeMapper.onKeyDown(keyCode, repeat)
        else volumeMapper.onKeyUp(keyCode)
        send(actions)
        suppressTaps = volumeMapper.isAnyDown
        return consumed
    }

    /** Window lost focus: release any held volume buttons and re-enable taps. */
    fun onVolumeFocusLost() {
        send(volumeMapper.onFocusLost())
        suppressTaps = false
        _holdReleaseRequests.tryEmit(Unit)
    }

    /**
     * Reconnect to the saved Mac. [pairing] starts at null because DataStore is read
     * asynchronously, so wait for the first stored pairing instead of sampling `.value`.
     * Repeated calls are no-ops while a wait is pending or a connection already exists.
     */
    fun autoConnect() {
        if (autoConnectJob?.isActive == true) return
        // Anything but Disconnected means a socket is already live (Connecting/Pairing/Connected);
        // `Paired` is persisted before `ready`, so the re-check below can see `Pairing`.
        if (connection.state.value !is ConnectionState.Disconnected) return
        autoConnectJob = viewModelScope.launch {
            val p: Pairing = repo.pairing.filterNotNull().first()
            if (connection.state.value !is ConnectionState.Disconnected) return@launch
            connection.connect(p.host, p.port, p.token)
        }
    }

    init {
        WakeRunner.attach(connection)
        networkMonitor.start()
        // A live connection makes any pending auto-connect wait obsolete.
        viewModelScope.launch {
            connection.state.collect {
                if (it is ConnectionState.Connected) autoConnectJob?.cancel()
                else onVolumeFocusLost()
            }
        }
        viewModelScope.launch {
            settings.collect {
                volumeMapper.upButton = if (it.volumeSwap) "r" else "l"
                volumeMapper.downButton = if (it.volumeSwap) "l" else "r"
            }
        }
        viewModelScope.launch {
            settings.map { it.udpMove }.distinctUntilChanged().collect { connection.setUdpEnabled(it) }
        }
        viewModelScope.launch {
            settings.map { it.bleMove }.distinctUntilChanged().collect { connection.setBleEnabled(it) }
        }
        viewModelScope.launch {
            WakeRunner.state.collect {
                if (it is WakeState.Success) {
                    // Host may have been updated by rediscovery: re-read the stored pairing.
                    repo.pairing.first()?.let(connection::reconnectAfterWake)
                }
            }
        }
    }

    fun unpair() {
        autoConnectJob?.cancel()
        viewModelScope.launch { connection.disconnect(); repo.clear() }
    }

    override fun onCleared() {
        super.onCleared()
        discovery.stop()
        WakeRunner.detach(connection)
        connection.shutdown()
        networkMonitor.stop()
    }
}
