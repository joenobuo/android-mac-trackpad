package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.net.DiscoveredMac

@Composable
fun PairingScreen(
    services: List<DiscoveredMac>,
    state: ConnectionState,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onConnect: (host: String, port: Int) -> Unit,
    onSubmitPin: (String) -> Unit,
) {
    var manualHost by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    // Browse only while this screen is actually in the foreground, and resume after ON_STOP.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> onStartDiscovery()
                Lifecycle.Event.ON_STOP -> onStopDiscovery()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onStopDiscovery()
        }
    }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Mac に接続", style = MaterialTheme.typography.headlineSmall)
        Text(
            when (state) {
                is ConnectionState.Disconnected -> state.reason ?: "未接続"
                is ConnectionState.Connecting -> "接続中: ${state.host}"
                is ConnectionState.Pairing -> "Mac のメニューバーに表示された PIN を入力"
                is ConnectionState.Connected -> "接続済み"
            }
        )
        if (state is ConnectionState.Pairing) {
            OutlinedTextField(
                value = pin, onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pin = it },
                label = { Text("6 桁 PIN") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            Button(onClick = { onSubmitPin(pin) }, enabled = pin.length == 6) { Text("ペアリング") }
        } else {
            Text("検出された Mac", style = MaterialTheme.typography.titleMedium)
            if (services.isEmpty()) Text("検索中… 同じ Wi-Fi に接続し、Mac 側アプリが起動しているか確認してください")
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(services) { s ->
                    ListItem(
                        headlineContent = { Text(s.name) },
                        supportingContent = { Text("${s.host}:${s.port}") },
                        trailingContent = { Button(onClick = { onConnect(s.host, s.port) }) { Text("接続") } },
                    )
                }
            }
            HorizontalDivider()
            OutlinedTextField(value = manualHost, onValueChange = { manualHost = it },
                label = { Text("手動: IP アドレス") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { onConnect(manualHost.trim(), 47800) }, enabled = manualHost.isNotBlank()) { Text("IP で接続") }
        }
    }
}
