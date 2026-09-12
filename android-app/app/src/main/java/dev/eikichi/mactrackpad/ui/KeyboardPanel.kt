package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardTab
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Backspace
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.KeyboardReturn
import androidx.compose.material.icons.outlined.SpaceBar
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.text.CommitTracker
import dev.eikichi.mactrackpad.text.KeyPanelState
import dev.eikichi.mactrackpad.text.TextEvent
import dev.eikichi.mactrackpad.text.Modifier as KeyMod

enum class SendMode { LIVE, BATCH }

/** A special key: text label or icon, and the protocol key name it sends. */
private data class SpecialKey(
    val key: String,
    val label: String? = null,
    val icon: ImageVector? = null,
    val desc: String = label ?: key,
)

private val specialKeys = listOf(
    SpecialKey("esc", label = "esc"),
    SpecialKey("tab", icon = Icons.AutoMirrored.Outlined.KeyboardTab, desc = "Tab"),
    SpecialKey("backspace", icon = Icons.Outlined.Backspace, desc = "Backspace"),
    SpecialKey("delete", label = "del"),
    SpecialKey("up", icon = Icons.Outlined.ArrowUpward, desc = "上"),
    SpecialKey("down", icon = Icons.Outlined.ArrowDownward, desc = "下"),
    SpecialKey("left", icon = Icons.Outlined.ChevronLeft, desc = "左"),
    SpecialKey("right", icon = Icons.Outlined.ChevronRight, desc = "右"),
    SpecialKey("space", icon = Icons.Outlined.SpaceBar, desc = "Space"),
    SpecialKey("enter", icon = Icons.Outlined.KeyboardReturn, desc = "Enter"),
)

private val modifierChips = listOf("⌘" to KeyMod.CMD, "⌃" to KeyMod.CTRL, "⌥" to KeyMod.OPT, "⇧" to KeyMod.SHIFT)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyboardPanel(
    onSend: (Message) -> Unit,
    modifier: Modifier = Modifier,
    mode: SendMode = SendMode.LIVE,
    onModeChange: (SendMode) -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val panel = remember { KeyPanelState() }
    val tracker = remember { CommitTracker() }
    var activeMods by remember { mutableStateOf(panel.active) }
    var value by remember { mutableStateOf(TextFieldValue("")) }

    fun sendKey(k: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onSend(panel.press(k))
        activeMods = panel.active
    }

    fun clearField() { value = TextFieldValue(""); tracker.reset() }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Special keys wrap instead of scrolling so nothing is clipped at the edge.
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                maxItemsInEachRow = 5,
            ) {
                for (k in specialKeys) {
                    FilledTonalButton(
                        onClick = { sendKey(k.key) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.weight(1f).height(40.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ),
                    ) {
                        if (k.icon != null) Icon(k.icon, contentDescription = k.desc, modifier = Modifier.width(20.dp))
                        else Text(k.label!!, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((label, m) in modifierChips) {
                    FilterChip(
                        selected = m in activeMods,
                        onClick = { panel.toggle(m); activeMods = panel.active },
                        label = { Text(label, style = MaterialTheme.typography.titleMedium) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
                Spacer(Modifier.weight(1f))
                SingleChoiceSegmentedButtonRow {
                    SendMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = mode == m,
                            onClick = {
                                if (m == SendMode.LIVE && mode == SendMode.BATCH) clearField()
                                onModeChange(m)
                            },
                            shape = SegmentedButtonDefaults.itemShape(i, SendMode.entries.size),
                            icon = {},
                        ) { Text(if (m == SendMode.LIVE) "ライブ" else "まとめ", style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { v ->
                        if (mode == SendMode.BATCH) { value = v; return@OutlinedTextField }
                        val r = tracker.onChange(v.text, v.composition?.start)
                        for (e in r.events) when (e) {
                            is TextEvent.Backspace -> panel.backspace(e.count).forEach(onSend)
                            is TextEvent.Text -> { onSend(panel.text(e.s)); activeMods = panel.active }
                        }
                        if (r.clearField) clearField() else value = v
                    },
                    modifier = Modifier.weight(1f).onPreviewKeyEvent { ev ->
                        if (mode != SendMode.LIVE || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.Backspace -> if (value.text.isEmpty()) { sendKey("backspace"); true } else false
                            Key.Enter -> { sendKey("enter"); true }
                            else -> false
                        }
                    },
                    singleLine = mode == SendMode.LIVE,
                    maxLines = if (mode == SendMode.LIVE) 1 else 4,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(if (mode == SendMode.LIVE) "入力すると即 Mac に送信" else "まとめて送信するテキスト") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.None),
                )
                if (mode == SendMode.BATCH) {
                    FilledTonalIconButton(
                        onClick = {
                            if (value.text.isNotEmpty()) {
                                onSend(panel.text(value.text)); activeMods = panel.active; clearField()
                            }
                        },
                        enabled = value.text.isNotEmpty(),
                    ) { Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "送信") }
                }
            }
        }
    }
}
