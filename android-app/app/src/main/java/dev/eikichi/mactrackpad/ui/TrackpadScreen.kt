package dev.eikichi.mactrackpad.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.systemGestureExclusion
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
import androidx.compose.ui.input.pointer.PointerId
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
import dev.eikichi.mactrackpad.text.ShortcutRailState
import dev.eikichi.mactrackpad.wake.WakeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Edge zone that opens the rail; also the system-gesture exclusion area (≤200dp per side allowed). */
private val RailZoneWidth = 24.dp
private val RailZoneHeight = 160.dp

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
    railSide: RailSide = RailSide.RIGHT,
    holdReleaseRequests: Flow<Unit> = emptyFlow(),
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
    var railOpen by rememberSaveable { mutableStateOf(false) }
    val rail = remember { ShortcutRailState() }
    // Bumped after every rail mutation so held/sticky colors recompose (ShortcutRailState is plain).
    var railVersion by remember { mutableStateOf(0) }
    val heldAny = remember(railVersion) { rail.held.isNotEmpty() }

    fun releaseHolds() {
        val msgs = rail.releaseAll()
        if (msgs.isNotEmpty()) { msgs.forEach(onSend); railVersion++ }
    }

    // Safety hooks: keyboard toggled, disconnected, or window focus lost → nothing stays held on the Mac.
    LaunchedEffect(keyboardOpen) { releaseHolds() }
    LaunchedEffect(state) { if (state !is ConnectionState.Connected) { releaseHolds(); railOpen = false } }
    LaunchedEffect(holdReleaseRequests) { holdReleaseRequests.collect { releaseHolds() } }

    fun stopInertia() {
        inertia.stop()
        inertiaJob?.cancel()
        inertiaJob = null
    }

    fun dispatch(actions: List<TrackpadAction>) {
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
            onOpenSettings = { releaseHolds(); railOpen = false; onOpenSettings() },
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
                                dispatch(actions)
                            }
                        } finally {
                            interpreter.onCancel()
                        }
                    }
                }
                .pointerInput(railSide) {
                    // Edge-swipe to open the rail. A finger that lands in the handle zone (within
                    // `strip` of the rail edge, vertically centred, `zoneHeight` tall) is held back
                    // (consumed, buffered) until it either travels `open` inward (→ open rail) or
                    // does something else (→ replay buffered events into the interpreter and stop
                    // consuming, so the outer handler takes over seamlessly). The zone matches the
                    // systemGestureExclusion box below, so the system back gesture keeps the rest
                    // of the edge and never fires from inside the zone.
                    val strip = RailZoneWidth.toPx()
                    val zoneHalf = RailZoneHeight.toPx() / 2f
                    val open = 24.dp.toPx()
                    awaitPointerEventScope {
                        var pending: PointerId? = null
                        var startX = 0f
                        var startY = 0f
                        val buffered = mutableListOf<Triple<Float, Float, Long>>() // x, y, t (down first)
                        fun replay(id: Int) {
                            buffered.forEachIndexed { i, (x, y, t) ->
                                dispatch(if (i == 0) interpreter.onDown(id, x, y, t) else interpreter.onMove(id, x, y, t))
                            }
                            buffered.clear()
                        }
                        while (true) {
                            val ev = awaitPointerEvent()
                            val t = System.currentTimeMillis()
                            val id = pending
                            if (id == null) {
                                val c = ev.changes.singleOrNull() ?: continue
                                if (!c.changedToDown()) continue
                                val inStrip = if (railSide == RailSide.RIGHT) c.position.x >= size.width - strip else c.position.x <= strip
                                val inZone = abs(c.position.y - size.height / 2f) <= zoneHalf
                                if (!inStrip || !inZone) continue
                                // The outer handler's stopInertia() never runs for this down (we
                                // consume it), so cancel any decaying fling here instead.
                                stopInertia()
                                pending = c.id; startX = c.position.x; startY = c.position.y
                                buffered += Triple(c.position.x, c.position.y, t)
                                c.consume()
                                continue
                            }
                            val c = ev.changes.firstOrNull { it.id == id }
                            val otherFinger = ev.changes.any { it.id != id && it.pressed }
                            if (c == null || otherFinger) {
                                // Hand back: replay what we swallowed, let the outer handler see the rest.
                                // When `c == null` the pointer vanished without an up, so no up will
                                // ever arrive for the down we just replayed — synthesize one at the
                                // last buffered position, or the interpreter keeps a phantom pointer
                                // forever and treats every later drag as a two-finger scroll.
                                val last = if (c == null) buffered.lastOrNull() else null
                                replay(id.value.toInt())
                                if (last != null) dispatch(interpreter.onUp(id.value.toInt(), last.first, last.second, t))
                                pending = null; continue
                            }
                            if (c.changedToUp()) {
                                replay(id.value.toInt())
                                dispatch(interpreter.onUp(id.value.toInt(), c.position.x, c.position.y, t))
                                c.consume(); pending = null; continue
                            }
                            val inward = if (railSide == RailSide.RIGHT) startX - c.position.x else c.position.x - startX
                            val dy = abs(c.position.y - startY)
                            when {
                                inward >= open && inward > dy -> {
                                    c.consume(); buffered.clear(); pending = null
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    railOpen = true
                                }
                                dy >= open || inward <= -open -> {
                                    // Clearly a pad gesture. Replay including this move, then release.
                                    buffered += Triple(c.position.x, c.position.y, t)
                                    replay(id.value.toInt()); c.consume(); pending = null
                                }
                                else -> { buffered += Triple(c.position.x, c.position.y, t); c.consume() }
                            }
                        }
                    }
                },
        ) {
            PadHint(Modifier.align(Alignment.BottomCenter))
            // Handle zone: the only part of the edge that opens the rail. Excluded from the system
            // back gesture (Android 10+ honours up to 200dp per side); elsewhere the edge behaves
            // as before, so the OS back gesture still works there.
            Box(
                Modifier
                    .align(if (railSide == RailSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart)
                    .width(RailZoneWidth)
                    .height(RailZoneHeight)
                    .systemGestureExclusion(),
                contentAlignment = Alignment.Center,
            ) {
                RailHandle(held = heldAny)
            }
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
                    .align(if (railSide == RailSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(8.dp),
                enter = slideInHorizontally { if (railSide == RailSide.RIGHT) it else -it } + fadeIn(),
                exit = slideOutHorizontally { if (railSide == RailSide.RIGHT) it else -it } + fadeOut(),
            ) {
                ShortcutRail(state = rail, onSend = onSend, onStateChanged = { railVersion++ })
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
