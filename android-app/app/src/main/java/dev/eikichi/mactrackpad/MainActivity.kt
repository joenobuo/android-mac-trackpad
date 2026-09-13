package dev.eikichi.mactrackpad

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.ui.AppTheme
import dev.eikichi.mactrackpad.ui.PairingScreen
import dev.eikichi.mactrackpad.ui.RailSide
import dev.eikichi.mactrackpad.ui.SendMode
import dev.eikichi.mactrackpad.ui.SettingsScreen
import dev.eikichi.mactrackpad.ui.TrackpadScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    val pairing by vm.pairing.collectAsStateWithLifecycle()
                    val state by vm.connection.state.collectAsStateWithLifecycle()
                    val services by vm.discovery.services.collectAsStateWithLifecycle()
                    val wakeState by vm.wakeState.collectAsStateWithLifecycle()
                    val settings by vm.settings.collectAsStateWithLifecycle()
                    val udpActive by vm.udpActive.collectAsStateWithLifecycle()
                    var showSettings by rememberSaveable { mutableStateOf(false) }
                    LaunchedEffect(showSettings) {
                        vm.settingsOpen = showSettings
                        if (showSettings) vm.onVolumeFocusLost()
                    }
                    BackHandler(enabled = showSettings) { showSettings = false }
                    val p = pairing
                    when {
                        p == null -> PairingScreen(
                            services = services,
                            state = state,
                            onStartDiscovery = { vm.discovery.start() },
                            onStopDiscovery = { vm.discovery.stop() },
                            onConnect = { host, port -> vm.connection.connect(host, port, null) },
                            onSubmitPin = { vm.connection.submitPin(it) },
                        )
                        showSettings -> SettingsScreen(
                            settings = settings,
                            pairing = p,
                            onUpdate = vm::updateSettings,
                            onUnpair = { showSettings = false; vm.unpair() },
                            onBack = { showSettings = false },
                        )
                        else -> TrackpadScreen(
                            state = state,
                            hostName = p.hostName,
                            sensitivity = settings.sensitivity,
                            onMove = vm.connection::move,
                            onSend = vm.connection::send,
                            suppressTaps = vm.suppressTaps,
                            wakeState = wakeState,
                            onWake = vm::wake,
                            scrollInvert = settings.scrollInvert,
                            tapToClick = settings.tapToClick,
                            textSendMode = runCatching { SendMode.valueOf(settings.textSendMode) }.getOrDefault(SendMode.LIVE),
                            onTextSendModeChange = { m -> vm.updateSettings { it.copy(textSendMode = m.name) } },
                            onOpenSettings = { showSettings = true },
                            udpActive = udpActive,
                            railSide = runCatching { RailSide.valueOf(settings.railSide) }.getOrDefault(RailSide.RIGHT),
                            holdReleaseRequests = vm.holdReleaseRequests,
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.autoConnect()
        vm.onForeground()
    }

    /** True only when paired, connected, and the settings screen isn't covering the pad. */
    private fun canIntercept(): Boolean =
        vm.pairing.value != null && vm.connection.state.value is ConnectionState.Connected && !vm.settingsOpen

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode
        if ((kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN) && canIntercept()) {
            when (event.action) {
                KeyEvent.ACTION_DOWN ->
                    if (vm.onVolumeKey(down = true, keyCode = kc, repeat = event.repeatCount)) return true
                KeyEvent.ACTION_UP ->
                    if (vm.onVolumeKey(down = false, keyCode = kc, repeat = event.repeatCount)) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) vm.onVolumeFocusLost()
    }
}
