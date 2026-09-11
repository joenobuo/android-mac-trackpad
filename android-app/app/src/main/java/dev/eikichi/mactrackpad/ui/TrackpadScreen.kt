package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.gesture.GestureInterpreter
import dev.eikichi.mactrackpad.gesture.TrackpadAction
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.protocol.Message

@Composable
fun TrackpadScreen(
    state: ConnectionState,
    hostName: String,
    sensitivity: Float,
    onMove: (dx: Float, dy: Float) -> Unit,
    onSend: (Message) -> Unit,
    onUnpair: () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val interpreter = remember { GestureInterpreter(tapSlopPx = with(density) { 10.dp.toPx() }) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (state) {
                    is ConnectionState.Connected -> "● $hostName"
                    is ConnectionState.Connecting -> "○ 接続中…"
                    else -> "○ 未接続（再接続中）"
                },
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onUnpair) { Text("ペアリング解除") }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.large)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        try {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val t = System.currentTimeMillis()
                                val actions = mutableListOf<TrackpadAction>()
                                for (c in ev.changes) {
                                    val id = c.id.value.toInt()
                                    val p = c.position
                                    // Per-pointer transitions: the event type describes the event as a
                                    // whole, so a second finger going down would otherwise re-fire
                                    // onDown for fingers that were already pressed.
                                    when {
                                        c.changedToDown() -> actions += interpreter.onDown(id, p.x, p.y, t)
                                        c.changedToUp() -> actions += interpreter.onUp(id, p.x, p.y, t)
                                        c.pressed && c.positionChanged() -> actions += interpreter.onMove(id, p.x, p.y, t)
                                    }
                                    c.consume()
                                }
                                for (a in actions) when (a) {
                                    is TrackpadAction.Move -> {
                                        val k = sensitivity / density.density
                                        onMove(a.dx * k, a.dy * k)
                                    }
                                    is TrackpadAction.Click -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onSend(Message.Click(a.button, a.count))
                                    }
                                    // Scroll/ButtonDown/ButtonUp/Fling wiring lands in later Phase 2 tasks.
                                    is TrackpadAction.Scroll,
                                    is TrackpadAction.ButtonDown,
                                    is TrackpadAction.ButtonUp,
                                    is TrackpadAction.Fling -> {}
                                }
                            }
                        } finally {
                            interpreter.onCancel()
                        }
                    }
                },
        )
    }
}
