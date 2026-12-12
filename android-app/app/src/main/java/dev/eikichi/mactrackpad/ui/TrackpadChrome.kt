package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardCommandKey
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.net.Tier
import dev.eikichi.mactrackpad.wake.WakeState

/**
 * The top bar got crowded once the shortcut-rail button landed, so the wake button is hidden for
 * now; waking is done from the quick-settings tile. Kept behind a flag so it can come back.
 */
private const val SHOW_WAKE_BUTTON = false

/** Compact header: connection status pill on the left, actions on the right. */
@Composable
fun TrackpadTopBar(
    state: ConnectionState,
    hostName: String,
    wakeState: WakeState,
    activeTier: Tier,
    keyboardOpen: Boolean,
    onWake: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onOpenSettings: () -> Unit,
    railOpen: Boolean = false,
    railHeld: Boolean = false,
    onToggleRail: () -> Unit = {},
) {
    val connected = state is ConnectionState.Connected
    val (dot, label) = when {
        wakeState is WakeState.Working -> MaterialTheme.colorScheme.tertiary to "起こしています… ${wakeState.elapsedSec}s"
        wakeState is WakeState.Success && !connected -> MaterialTheme.colorScheme.tertiary to "起きました · 接続中…"
        wakeState is WakeState.Failed -> MaterialTheme.colorScheme.error to wakeState.message
        connected -> Color(0xFF2E9E5B) to hostName
        state is ConnectionState.Connecting -> MaterialTheme.colorScheme.outline to "接続中…"
        else -> MaterialTheme.colorScheme.outline to "未接続 · 再接続中"
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.weight(1f, fill = false),
        ) {
            Row(
                Modifier.padding(start = 12.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(8.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (connected) {
                    Spacer(Modifier.width(6.dp))
                    // Which path carries the cursor right now, as a glyph rather than a
                    // protocol name: a tinted bolt (UDP) or Bluetooth mark (BT) means the fast
                    // path is live; a muted bolt means we are riding the ordinary connection.
                    val (icon, tint) = when (activeTier) {
                        Tier.UDP -> Icons.Outlined.Bolt to MaterialTheme.colorScheme.primary
                        Tier.BLE -> Icons.Outlined.Bluetooth to MaterialTheme.colorScheme.primary
                        Tier.WS -> Icons.Outlined.Bolt to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    }
                    Icon(
                        icon,
                        contentDescription = "transport ${activeTier.label}",
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        if (SHOW_WAKE_BUTTON && !connected) {
            FilledTonalButton(
                onClick = onWake,
                enabled = wakeState !is WakeState.Working,
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) {
                Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("起こす")
            }
            Spacer(Modifier.width(4.dp))
        }
        // Shortcut rail toggle. Highlighted while open, and while a modifier is held on the Mac
        // even if the rail is closed, so a hold is never invisible.
        FilledTonalIconButton(
            onClick = onToggleRail,
            // Holds only make sense against a live session; while reconnecting they would show
            // a hold the Mac never received.
            enabled = connected,
            colors = if (railOpen || railHeld) IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) else IconButtonDefaults.filledTonalIconButtonColors(),
        ) {
            Icon(Icons.Outlined.KeyboardCommandKey, contentDescription = "ショートカット帯")
        }
        Spacer(Modifier.width(4.dp))
        FilledTonalIconButton(
            onClick = onToggleKeyboard,
            colors = if (keyboardOpen) IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) else IconButtonDefaults.filledTonalIconButtonColors(),
        ) {
            Icon(
                if (keyboardOpen) Icons.Outlined.KeyboardHide else Icons.Outlined.Keyboard,
                contentDescription = "キーボード",
            )
        }
        IconButton(onClick = onOpenSettings) {
            Icon(Icons.Outlined.Tune, contentDescription = "設定")
        }
    }
}

/** The touch surface look: soft rounded slab with a faint edge so it reads as a physical pad. */
@Composable
fun Modifier.padSurface(): Modifier {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(28.dp)
    return this
        .clip(shape)
        .background(
            Brush.verticalGradient(listOf(cs.surfaceContainerHigh, cs.surfaceContainerHighest)),
            shape,
        )
        .border(1.dp, cs.outlineVariant.copy(alpha = 0.6f), shape)
}

/** Low-emphasis gesture cheat sheet pinned to the bottom of the pad. Wraps per item on narrow screens. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PadHint(modifier: Modifier = Modifier) {
    FlowRow(
        modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        HintItem("1本指", "移動 · タップ")
        HintItem("2本指", "スクロール · 右クリック")
        HintItem("ピンチ", "ズーム")
    }
}

@Composable
private fun HintItem(head: String, body: String) {
    val c = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(head, style = MaterialTheme.typography.labelSmall, color = c)
        Spacer(Modifier.width(4.dp))
        Box(Modifier.height(10.dp).width(1.dp).background(c.copy(alpha = 0.35f)))
        Spacer(Modifier.width(4.dp))
        Text(body, style = MaterialTheme.typography.labelSmall, color = c)
    }
}
