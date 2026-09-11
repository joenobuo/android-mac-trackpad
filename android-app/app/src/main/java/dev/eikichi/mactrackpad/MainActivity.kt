package dev.eikichi.mactrackpad

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
                    val p = pairing
                    if (p == null) {
                        PairingScreen(
                            services = services,
                            state = state,
                            onStartDiscovery = { vm.discovery.start() },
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

    override fun onStop() {
        super.onStop()
        vm.discovery.stop()
    }
}
