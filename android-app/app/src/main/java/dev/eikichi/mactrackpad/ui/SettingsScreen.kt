package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.net.Pairing
import dev.eikichi.mactrackpad.settings.Settings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: Settings,
    pairing: Pairing,
    onUpdate: ((Settings) -> Settings) -> Unit,
    onUnpair: () -> Unit,
    onBack: () -> Unit,
) {
    var confirmUnpair by remember { mutableStateOf(false) }
    // Slider drags locally; persist on release so DataStore isn't hammered per frame.
    var sensitivity by remember(settings.sensitivity) { mutableFloatStateOf(settings.sensitivity) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("設定") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") } },
        )
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("トラックパッド", style = MaterialTheme.typography.titleMedium)
            Text("感度 ${"%.1f".format(sensitivity)}")
            Slider(
                value = sensitivity,
                onValueChange = { sensitivity = it },
                onValueChangeFinished = { onUpdate { it.copy(sensitivity = sensitivity) } },
                valueRange = Settings.SENSITIVITY_MIN..Settings.SENSITIVITY_MAX,
                steps = 24,
            )
            SettingSwitch("スクロール方向を反転", settings.scrollInvert) { v -> onUpdate { it.copy(scrollInvert = v) } }
            SettingSwitch("タップでクリック", settings.tapToClick) { v -> onUpdate { it.copy(tapToClick = v) } }
            SettingSwitch("音量ボタンの左右を入れ替え（UP=右 / DOWN=左）", settings.volumeSwap) { v -> onUpdate { it.copy(volumeSwap = v) } }
            SettingSwitch("移動を UDP で送る（低遅延。通らない環境では自動で TCP）", settings.udpMove) { v -> onUpdate { it.copy(udpMove = v) } }

            HorizontalDivider()
            Text("テキスト送信", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SendMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = settings.textSendMode == m.name,
                        onClick = { onUpdate { it.copy(textSendMode = m.name) } },
                        shape = SegmentedButtonDefaults.itemShape(i, SendMode.entries.size),
                    ) { Text(if (m == SendMode.LIVE) "ライブ" else "まとめ") }
                }
            }

            HorizontalDivider()
            Text("ペアリング", style = MaterialTheme.typography.titleMedium)
            Text(pairing.hostName)
            Text("${pairing.host}:${pairing.port}", style = MaterialTheme.typography.bodySmall)
            Text("MAC ${pairing.macAddr}", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { confirmUnpair = true }) { Text("ペアリング解除") }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("ペアリングを解除しますか？") },
            text = { Text("Mac 側にも解除が通知され、再度 PIN でのペアリングが必要になります。") },
            confirmButton = { TextButton(onClick = { confirmUnpair = false; onUnpair() }) { Text("解除") } },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
