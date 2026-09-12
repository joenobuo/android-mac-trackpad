package dev.eikichi.mactrackpad

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.ui.PairingScreen
import dev.eikichi.mactrackpad.ui.TrackpadScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme {
                Surface {
                    val pairing by vm.pairing.collectAsStateWithLifecycle()
                    val state by vm.connection.state.collectAsStateWithLifecycle()
                    val services by vm.discovery.services.collectAsStateWithLifecycle()
                    val wakeState by vm.wakeState.collectAsStateWithLifecycle()
                    val p = pairing
                    if (p == null) {
                        PairingScreen(
                            services = services,
                            state = state,
                            onStartDiscovery = { vm.discovery.start() },
                            onStopDiscovery = { vm.discovery.stop() },
                            onConnect = { host, port -> vm.connection.connect(host, port, null) },
                            onSubmitPin = { vm.connection.submitPin(it) },
                        )
                    } else {
                        TrackpadScreen(
                            state = state,
                            hostName = p.hostName,
                            sensitivity = 1.0f,
                            onMove = vm.connection::move,
                            onSend = vm.connection::send,
                            onUnpair = vm::unpair,
                            suppressTaps = vm.suppressTaps,
                            wakeState = wakeState,
                            onWake = vm::wake,
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.autoConnect()
    }

    /** True only when paired and the socket is Connected — the only time we hijack volume keys. */
    private fun canIntercept(): Boolean =
        vm.pairing.value != null && vm.connection.state.value is ConnectionState.Connected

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
