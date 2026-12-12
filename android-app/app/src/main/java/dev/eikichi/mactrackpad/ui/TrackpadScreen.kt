package dev.eikichi.mactrackpad.ui

import android.view.MotionEvent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.platform.LocalView
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.runtime.LaunchedEffect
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
import dev.eikichi.mactrackpad.net.Tier
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.text.ShortcutRailState
import dev.eikichi.mactrackpad.wake.WakeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TrackpadScreen(
    state: ConnectionState,
    hostName: String,
    sensitivity: Float,
    onMove: (dx: Float, dy: Float, timeMs: Long) -> Unit,
    onSend: (Message) -> Unit,
    suppressTaps: Boolean = false,
    wakeState: WakeState = WakeState.Idle,
    onWake: () -> Unit = {},
    scrollInvert: Boolean = false,
    tapToClick: Boolean = true,
    textSendMode: SendMode = SendMode.LIVE,
    onTextSendModeChange: (SendMode) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    activeTier: Tier = Tier.WS,
    holdReleaseRequests: Flow<Unit> = emptyFlow(),
) {
    val view = LocalView.current
    val wifi = rememberPadWifi(state is ConnectionState.Connected && activeTier != Tier.BLE)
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
    var railOpen by rememberSaveable { mutableStateOf(false) }
    val rail = remember { ShortcutRailState() }
    // Bumped after every rail mutation so held/sticky colors recompose (ShortcutRailState is plain).
    var railVersion by remember { mutableStateOf(0) }
    val heldSet = remember(railVersion) { rail.held }
    val stickySet = remember(railVersion) { rail.sticky }
    val heldAny = heldSet.isNotEmpty()

    fun releaseHolds() {
        val msgs = rail.releaseAll()
        if (msgs.isNotEmpty()) { msgs.forEach(onSend); railVersion++ }
    }

    // Safety hooks: keyboard toggled, disconnected, or window focus lost → nothing stays held on the Mac.
    LaunchedEffect(keyboardOpen) { releaseHolds() }

    fun stopInertia() {
        inertia.stop()
        inertiaJob?.cancel()
        inertiaJob = null
    }

    fun dispatch(actions: List<TrackpadAction>, timeMs: Long = 0L) {
        for (a in actions) when (a) {
            is TrackpadAction.Move -> {
                val k = sensitivity / density.density
                onMove(a.dx * k, a.dy * k, timeMs)
            }
            is TrackpadAction.Click -> {
                onSend(Message.Click(a.button, a.count))
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            is TrackpadAction.Scroll -> {
                // A live scroll (new touch) overrides any decaying fling.
                stopInertia()
                val k = sensitivity / density.density
                val s = if (scrollInvert) -1f else 1f
                onSend(Message.Scr(a.dx * k * s, a.dy * k * s))
            }
            is TrackpadAction.ButtonDown -> {
                onSend(Message.Btn(a.button, "d"))
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            is TrackpadAction.ButtonUp -> onSend(Message.Btn(a.button, "u"))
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

    fun cancelInput() {
        stopInertia()
        dispatch(interpreter.onCancel())
        releaseHolds()
    }

    LaunchedEffect(state) {
        if (state !is ConnectionState.Connected) { cancelInput(); railOpen = false }
    }
    LaunchedEffect(holdReleaseRequests) { holdReleaseRequests.collect { cancelInput() } }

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
            activeTier = activeTier,
            keyboardOpen = keyboardOpen,
            onWake = onWake,
            onToggleKeyboard = { keyboardOpen = !keyboardOpen },
            railOpen = railOpen,
            railHeld = heldAny,
            // Closing the rail from the bar must not leave a modifier held on the Mac.
            onToggleRail = { if (railOpen) { releaseHolds(); railOpen = false } else railOpen = true },
            onOpenSettings = { cancelInput(); railOpen = false; onOpenSettings() },
        )
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .padSurface()
                .motionEventSpy { event ->
                    if (!railOpen && state is ConnectionState.Connected) {
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                            view.requestUnbufferedDispatch(event)
                        }
                        wifi.touch()
                    }
                }
                .pointerInput(state, sensitivity, scrollInvert) {
                    awaitPointerEventScope {
                        try {
                            while (true) {
                                val ev = awaitPointerEvent()
                                // Compose can report ACTION_CANCEL as consumed ups.
                                if (ev.changes.any { it.previousPressed && !it.pressed && it.isConsumed }) {
                                    stopInertia()
                                    dispatch(interpreter.onCancel())
                                    continue
                                }
                                val t = ev.changes.first().uptimeMillis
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
                                dispatch(actions, t)
                            }
                        } finally {
                            stopInertia()
                            dispatch(interpreter.onCancel())
                        }
                    }
                }
        ) {
            PadHint(Modifier.align(Alignment.BottomCenter))
            if (railOpen) {
                // Scrim: swallow every pad event while the rail is open; a tap outside closes it
                // unless a modifier is held (closing would orphan the hold).
                Box(
                    Modifier.fillMaxSize().pointerInput(heldAny) {
                        awaitPointerEventScope {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val tapUp = ev.changes.size == 1 && ev.changes[0].changedToUp()
                                ev.changes.forEach { it.consume() }
                                if (tapUp && !heldAny) railOpen = false
                            }
                        }
                    },
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = railOpen,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(8.dp),
                enter = slideInHorizontally { it } + fadeIn(),
                exit = slideOutHorizontally { it } + fadeOut(),
            ) {
                ShortcutRail(state = rail, held = heldSet, sticky = stickySet, onSend = onSend, onStateChanged = { railVersion++ })
            }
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
