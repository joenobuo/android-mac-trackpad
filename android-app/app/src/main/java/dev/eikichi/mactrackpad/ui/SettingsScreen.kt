package dev.eikichi.mactrackpad.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DesktopMac
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eikichi.mactrackpad.net.ConnectionDiagnostics
import dev.eikichi.mactrackpad.net.Tier
import kotlinx.coroutines.flow.StateFlow
import dev.eikichi.mactrackpad.net.BlePermissions
import dev.eikichi.mactrackpad.net.Pairing
import dev.eikichi.mactrackpad.settings.Settings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: Settings,
    pairing: Pairing,
    diagnostics: StateFlow<ConnectionDiagnostics>,
    onUpdate: ((Settings) -> Settings) -> Unit,
    onUnpair: () -> Unit,
    onBack: () -> Unit,
) {
    var confirmUnpair by remember { mutableStateOf(false) }
    // Slider drags locally; persist on release so DataStore isn't hammered per frame.
    var sensitivity by remember(settings.sensitivity) { mutableFloatStateOf(settings.sensitivity) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("設定") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "戻る") }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            SettingsGroup("トラックパッド") {
                SettingRow(Icons.Outlined.Speed, "感度", "%.1f×".format(sensitivity)) {
                    Slider(
                        value = sensitivity,
                        onValueChange = { sensitivity = it },
                        onValueChangeFinished = { onUpdate { it.copy(sensitivity = sensitivity) } },
                        valueRange = Settings.SENSITIVITY_MIN..Settings.SENSITIVITY_MAX,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                SettingSwitch(Icons.Outlined.SwapVert, "スクロール方向を反転", "2本指スクロールと慣性の向き", settings.scrollInvert) {
                    v -> onUpdate { it.copy(scrollInvert = v) }
                }
                SettingSwitch(Icons.Outlined.TouchApp, "タップでクリック", "OFF でもダブルタップ＋ドラッグは使えます", settings.tapToClick) {
                    v -> onUpdate { it.copy(tapToClick = v) }
                }
                SettingSwitch(Icons.Outlined.VolumeUp, "音量ボタンの左右を入れ替え", if (settings.volumeSwap) "UP = 右クリック / DOWN = 左クリック" else "UP = 左クリック / DOWN = 右クリック", settings.volumeSwap) {
                    v -> onUpdate { it.copy(volumeSwap = v) }
                }
            }
            SettingsGroup("接続") {
                SettingSwitch(Icons.Outlined.Bolt, "移動とスクロールを UDP で送る", "低遅延。応答が無ければ自動で TCP に戻り、安定して復活したら（10〜15 秒後）UDP に戻ります", settings.udpMove) {
                    v -> onUpdate { it.copy(udpMove = v) }
                }
                val ctx = LocalContext.current
                var bleReason by remember { mutableStateOf<String?>(null) }
                val askBle = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
                    if (result.values.all { it }) {
                        val why = BlePermissions.available(ctx)
                        if (why == null) onUpdate { it.copy(bleMove = true) } else bleReason = why
                    } else {
                        bleReason = "Bluetooth の権限が必要です"
                    }
                }
                SettingSwitch(
                    Icons.Outlined.Bluetooth, "Bluetooth を使う",
                    bleReason ?: "対応するMacには移動をUDPと同時に送り、先に届いた方を使います。操作中の消費電力が増えます",
                    settings.bleMove,
                ) { v ->
                    if (!v) { bleReason = null; onUpdate { it.copy(bleMove = false) }; return@SettingSwitch }
                    val why = BlePermissions.available(ctx)
                    when {
                        why == null -> { bleReason = null; onUpdate { it.copy(bleMove = true) } }
                        !BlePermissions.granted(ctx) -> askBle.launch(BlePermissions.required())
                        else -> bleReason = why
                    }
                }
                DiagnosticsPanel(diagnostics, settings)
            }
            SettingsGroup("テキスト送信") {
                SettingRow(Icons.Outlined.Keyboard, "送信のタイミング", null) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        SendMode.entries.forEachIndexed { i, m ->
                            SegmentedButton(
                                selected = settings.textSendMode == m.name,
                                onClick = { onUpdate { it.copy(textSendMode = m.name) } },
                                shape = SegmentedButtonDefaults.itemShape(i, SendMode.entries.size),
                            ) { Text(if (m == SendMode.LIVE) "ライブ" else "まとめて") }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (settings.textSendMode == SendMode.LIVE.name) "IME で確定するたびに Mac へ送ります" else "送信ボタンを押したときにまとめて送ります",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SettingsGroup("ペアリング") {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.DesktopMac, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(pairing.hostName, style = MaterialTheme.typography.titleMedium)
                        Text("${pairing.host}:${pairing.port}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("MAC ${pairing.macAddr}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                OutlinedButton(
                    onClick = { confirmUnpair = true },
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Outlined.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("ペアリングを解除")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            icon = { Icon(Icons.Outlined.LinkOff, contentDescription = null) },
            title = { Text("ペアリングを解除しますか？") },
            text = { Text("Mac 側にも解除が通知され、再度 PIN でのペアリングが必要になります。") },
            confirmButton = { TextButton(onClick = { confirmUnpair = false; onUnpair() }) { Text("解除") } },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("キャンセル") } },
        )
    }
}

/** Section title + a rounded card holding its rows. */
@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp),
        )
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) { Column { content() } }
    }
}

/** Icon + title (+ trailing value) with a control rendered beneath. */
@Composable
private fun SettingRow(icon: ImageVector, title: String, value: String?, control: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(16.dp))
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            if (value != null) Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(4.dp))
        Column(Modifier.padding(start = 38.dp)) { control() }
    }
}

/** Icon + title + description + switch, the standard toggle row. */
@Composable
private fun SettingSwitch(icon: ImageVector, title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val Tier.displayName: String
    get() = when (this) {
        Tier.UDP -> "UDP"
        Tier.BLE -> "Bluetooth"
        Tier.WS -> "WebSocket"
    }

@Composable
private fun DiagnosticsPanel(flow: StateFlow<ConnectionDiagnostics>, settings: Settings) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Text(if (expanded) "通信診断を閉じる" else "通信診断を表示")
    }
    if (!expanded) return
    val data by flow.collectAsStateWithLifecycle()
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("移動経路　" + (if (data.parallelMotion) "UDP + Bluetooth" else data.active?.displayName ?: "未接続"), style = MaterialTheme.typography.titleSmall)
        if (data.active == null) {
            Text("接続後に計測を開始します", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        for (tier in Tier.entries) {
            val stats = data.stats[tier]
            val disabled = (tier == Tier.UDP && !settings.udpMove) || (tier == Tier.BLE && !settings.bleMove)
            val bluetooth = data.bleStatus
            val status = when {
                disabled -> "オフ"
                tier == Tier.BLE && bluetooth != null -> bluetooth
                stats?.rttMs != null -> "${stats.rttMs} ms"
                else -> "未計測"
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tier.displayName, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.weight(1.5f)) {
                    Text(status, style = MaterialTheme.typography.bodyMedium)
                    if (!disabled && stats != null && stats.samples > 0) {
                        Text("応答欠落 ${stats.missed}/${stats.samples} 回（${100 * stats.missed / stats.samples}%）",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        HorizontalDivider()
        Text("経路切替　${data.switches} 回", style = MaterialTheme.typography.bodyMedium)
        data.lastReason?.let { Text("前回の理由　$it", style = MaterialTheme.typography.bodyMedium) }
        Text(
            "今回の接続で測定した往復時間です。応答欠落は直近最大20回の定期通信で、次の確認までに応答がなかった割合です。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
