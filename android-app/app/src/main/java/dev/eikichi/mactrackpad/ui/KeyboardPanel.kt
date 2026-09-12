package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.text.CommitTracker
import dev.eikichi.mactrackpad.text.KeyPanelState
import dev.eikichi.mactrackpad.text.TextEvent
import dev.eikichi.mactrackpad.text.Modifier as KeyMod

enum class SendMode { LIVE, BATCH }

private val specialKeys = listOf(
    "Esc" to "esc", "Tab" to "tab", "⌫" to "backspace", "Del" to "delete",
    "↑" to "up", "↓" to "down", "←" to "left", "→" to "right", "Space" to "space", "Enter" to "enter",
)

private val modifierChips = listOf("⌘" to KeyMod.CMD, "⌃" to KeyMod.CTRL, "⌥" to KeyMod.OPT, "⇧" to KeyMod.SHIFT)

@Composable
fun KeyboardPanel(onSend: (Message) -> Unit, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    val panel = remember { KeyPanelState() }
    val tracker = remember { CommitTracker() }
    var activeMods by remember { mutableStateOf(panel.active) }
    var mode by rememberSaveable { mutableStateOf(SendMode.LIVE) }
    var value by remember { mutableStateOf(TextFieldValue("")) }

    fun sendKey(k: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onSend(panel.press(k))
        activeMods = panel.active
    }

    fun clearField() { value = TextFieldValue(""); tracker.reset() }

    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((label, k) in specialKeys) OutlinedButton(onClick = { sendKey(k) }) { Text(label) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((label, m) in modifierChips) {
                FilterChip(selected = m in activeMods, onClick = { panel.toggle(m); activeMods = panel.active }, label = { Text(label) })
            }
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                SendMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = mode == m,
                        onClick = {
                            if (m == SendMode.LIVE && mode == SendMode.BATCH) clearField()
                            mode = m
                        },
                        shape = SegmentedButtonDefaults.itemShape(i, SendMode.entries.size),
                    ) { Text(if (m == SendMode.LIVE) "ライブ" else "まとめ") }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                placeholder = { Text(if (mode == SendMode.LIVE) "入力すると即送信" else "まとめて送信") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.None),
            )
            if (mode == SendMode.BATCH) {
                Button(onClick = {
                    if (value.text.isNotEmpty()) {
                        onSend(panel.text(value.text)); activeMods = panel.active; clearField()
                    }
                }) { Text("送信") }
            }
        }
    }
}
