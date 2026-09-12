package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import dev.eikichi.mactrackpad.gesture.ScrollInertia
import dev.eikichi.mactrackpad.gesture.TrackpadAction
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.wake.WakeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TrackpadScreen(
    state: ConnectionState,
    hostName: String,
    sensitivity: Float,
    onMove: (dx: Float, dy: Float) -> Unit,
    onSend: (Message) -> Unit,
    suppressTaps: Boolean = false,
    wakeState: WakeState = WakeState.Idle,
    onWake: () -> Unit = {},
    scrollInvert: Boolean = false,
    tapToClick: Boolean = true,
    textSendMode: SendMode = SendMode.LIVE,
    onTextSendModeChange: (SendMode) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    udpActive: Boolean = false,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val interpreter = remember {
        GestureInterpreter(
            tapSlopPx = with(density) { 10.dp.toPx() },
            pinchThresholdPx = with(density) { 40.dp.toPx() },
        )
    }
    // Reflect the external suppressTaps state into the interpreter on every recomposition.
    interpreter.suppressTaps = suppressTaps
    interpreter.tapToClick = tapToClick
    val inertia = remember { ScrollInertia() }
    val scope = rememberCoroutineScope()
    // A single in-flight inertia coroutine; restarted on each Fling, cancelled on new touch.
    var inertiaJob by remember { mutableStateOf<Job?>(null) }
    var keyboardOpen by rememberSaveable { mutableStateOf(false) }

    fun stopInertia() {
        inertia.stop()
        inertiaJob?.cancel()
        inertiaJob = null
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .imePadding(),
    ) {
        TrackpadTopBar(
            state = state,
            hostName = hostName,
            wakeState = wakeState,
            udpActive = udpActive,
            keyboardOpen = keyboardOpen,
            onWake = onWake,
            onToggleKeyboard = { keyboardOpen = !keyboardOpen },
            onOpenSettings = onOpenSettings,
        )
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .padSurface()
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
                                        c.changedToDown() -> {
                                            // A new finger on the pad cancels any running inertia.
                                            stopInertia()
                                            actions += interpreter.onDown(id, p.x, p.y, t)
                                        }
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
                                    is TrackpadAction.Scroll -> {
                                        // A live scroll (new touch) overrides any decaying fling.
                                        stopInertia()
                                        val k = sensitivity / density.density
                                        val s = if (scrollInvert) -1f else 1f
                                        onSend(Message.Scr(a.dx * k * s, a.dy * k * s))
                                    }
                                    is TrackpadAction.ButtonDown -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onSend(Message.Btn(a.button, "d"))
                                    }
                                    is TrackpadAction.ButtonUp -> {
                                        onSend(Message.Btn(a.button, "u"))
                                    }
                                    is TrackpadAction.Zoom -> {
                                        stopInertia()
                                        onSend(Message.Zoom(a.scale))
                                    }
                                    is TrackpadAction.Fling -> {
                                        val k = sensitivity / density.density
                                        val s = if (scrollInvert) -1f else 1f
                                        inertiaJob?.cancel()
                                        inertia.start(a.vx * k * s, a.vy * k * s)
                                        inertiaJob = scope.launch {
                                            while (inertia.isActive) {
                                                inertia.tick()?.let { onSend(Message.Scr(it.first, it.second)) }
                                                delay(16)
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            interpreter.onCancel()
                        }
                    }
                },
        ) {
            PadHint(Modifier.align(Alignment.BottomCenter))
        }
        if (keyboardOpen) {
            KeyboardPanel(
                onSend = onSend,
                mode = textSendMode,
                onModeChange = onTextSendModeChange,
            )
        } else {
            Spacer(Modifier.navigationBarsPadding().height(8.dp))
        }
    }
}
