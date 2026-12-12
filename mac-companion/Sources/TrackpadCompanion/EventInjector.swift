import AppKit
import CoreGraphics
import TrackpadCore

@MainActor
final class EventInjector {
    private var math: PointerMath
    private var scroll = PointerMath(accelerationEnabled: false)
    private let text: TextInjector
    private var leftDown = false
    private var rightDown = false
    /// Locally tracked cursor position. The HID cursor lags posted events at 125 Hz, so re-reading
    /// it per `mv` drops motion; we advance our own copy instead and re-seed it whenever a gesture
    /// boundary makes a physical mouse move plausible.
    private var position: CGPoint?
    private var zoom = ZoomStepper()

    init(accelerationEnabled: Bool, textMode: TextInjectionMode) {
        math = PointerMath(accelerationEnabled: accelerationEnabled)
        text = TextInjector(mode: textMode)
        refreshScreens()
    }

    func setAcceleration(_ on: Bool) { math.accelerationEnabled = on }
    func setTextInjectionMode(_ m: TextInjectionMode) { text.mode = m }

    private var cursor: CGPoint { CGEvent(source: nil)?.location ?? .zero }

    private var rects: [CGRect] = []

    /// CG coordinate space (origin top-left of main display). Keep the cursor on some screen.
    func refreshScreens() {
        let screens = NSScreen.screens
        let mainHeight = screens.first?.frame.height ?? 0
        rects = screens.map { s -> CGRect in
            CGRect(x: s.frame.origin.x, y: mainHeight - s.frame.origin.y - s.frame.height,
                   width: s.frame.width, height: s.frame.height)
        }
        position = nil
    }

    private func clamp(_ p: CGPoint) -> CGPoint {
        if rects.isEmpty { return p }
        if rects.contains(where: { $0.contains(p) }) { return p }
        // fall back: clamp into the nearest rect
        let r = rects.min(by: { $0.distance(to: p) < $1.distance(to: p) }) ?? .zero
        return CGPoint(x: min(max(p.x, r.minX), r.maxX - 1), y: min(max(p.y, r.minY), r.maxY - 1))
    }

    private func post(_ type: CGEventType, at p: CGPoint, button: CGMouseButton,
                      clickCount: Int = 1, delta: (x: Int, y: Int)? = nil) {
        guard let ev = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: p, mouseButton: button) else { return }
        ev.setIntegerValueField(.mouseEventClickState, value: Int64(clickCount))
        if let delta {
            ev.setIntegerValueField(.mouseEventDeltaX, value: Int64(delta.x))
            ev.setIntegerValueField(.mouseEventDeltaY, value: Int64(delta.y))
        }
        ev.post(tap: .cghidEventTap)
    }

    // Keep a menu-bar app responsive while receiving input. End the activity after
    // a short pause, without preventing idle sleep or creating a timer per sample.
    private var activity: NSObjectProtocol?
    private var lastInput: TimeInterval = 0

    private func noteInput() {
        lastInput = ProcessInfo.processInfo.systemUptime
        guard activity == nil else { return }
        activity = ProcessInfo.processInfo.beginActivity(
            options: .userInitiatedAllowingIdleSystemSleep, reason: "Remote trackpad input")
        checkIdleLater()
    }

    private func checkIdleLater() {
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in
            guard let self, let activity = self.activity else { return }
            if ProcessInfo.processInfo.systemUptime - self.lastInput < 2 {
                self.checkIdleLater()
            } else {
                ProcessInfo.processInfo.endActivity(activity)
                self.activity = nil
            }
        }
    }

    private var inputs = SessionInputs()
    private var lastMove = -Double.infinity

    func handle(_ input: Message, from sid: String) async {
        // Apply a correction, the button and any overtaking motion in one MainActor turn.
        for msg in inputs.receive(input, from: sid) {
            switch msg {
            case .mv, .btn, .click, .scr:
                handleMouse(msg)
                noteInput()
            case .mod(let m, let state): text.hold(m, down: state == .down)
            default: await handleOther(msg)
            }
        }
    }

    private func handleOther(_ msg: Message) async {
        switch msg {
        case let .txt(s):
            await text.inject(text: s)
        case let .key(k, mod):
            // A bare single character (no modifier, nothing held) is injected as text so it lands
            // regardless of the Mac's IME state. With a held modifier (⌘ held → "@") it must be a
            // real key stroke so the shortcut fires.
            if mod.isEmpty, k.count == 1, !text.hasHeld {
                await text.inject(text: k)
            } else if let stroke = KeyMap.resolve(k: k, mod: mod) {
                text.press(stroke)
            } else if k.count == 1, let ch = k.first, let (code, shift) = TextInjector.keyCode(for: ch) {
                // Not on the ANSI table (e.g. "@" on JIS) — resolve against the active layout so
                // ⌘@ reaches the key macOS binds "Move focus to next window" to.
                var f = KeyMap.flags(for: mod)
                if shift { f.insert(.maskShift) }
                text.press(KeyStroke(keyCode: code, flags: f))
            } else if k.count == 1 {
                // A non-ASCII single character sent alongside a modifier (e.g. Android's key chip
                // routing "あ" through `key {k, mod:["cmd"]}`) has no key on the layout — fall back
                // to text injection rather than silently dropping the character. The modifier is
                // lost, but at least the character lands.
                await text.inject(text: k)
            } else {
                NSLog("EventInjector: unresolvable key %@ mod %@", k, mod.joined(separator: ","))
            }
        case let .zoom(s):
            let n = zoom.feed(scale: s, at: Date().timeIntervalSinceReferenceDate)
            guard n != 0 else { break }
            // Menus define Zoom In as ⌘+ (Shift+= on US layouts); some apps only match the exact
            // equivalent, so send ⌘⇧= rather than bare ⌘=. Resolve the actual key codes from the
            // active keyboard layout (falling back to ANSI 24/27) so non-US layouts still work.
            let stroke: KeyStroke
            if n > 0 {
                let (code, shift) = TextInjector.keyCode(for: "+") ?? (24, true)
                stroke = KeyStroke(keyCode: code, flags: shift ? [.maskCommand, .maskShift] : .maskCommand)
            } else {
                let (code, shift) = TextInjector.keyCode(for: "-") ?? (27, false)
                stroke = KeyStroke(keyCode: code, flags: shift ? [.maskCommand, .maskShift] : .maskCommand)
            }
            for _ in 0..<abs(n) {
                text.press(stroke)
            }
        case .wakeDisplay:
            DisplayWaker.wake(nudge: !leftDown && !rightDown)
        default: break
        }
    }

    // HID can lag the just-posted final move. After idle, re-read a physical mouse.
    private func buttonPosition() -> CGPoint {
        let p = ProcessInfo.processInfo.systemUptime - lastMove < 0.1 ? position ?? cursor : cursor
        position = p
        return p
    }

    /// Mouse/scroll injection (synchronous; also used by `releaseAll`).
    private func handleMouse(_ msg: Message) {
        switch msg {
        case let .mv(dx, dy, interval):
            guard dx.isFinite, dy.isFinite, abs(dx) <= 2e12, abs(dy) <= 2e12 else { return }
            let d = math.step(dx: dx, dy: dy, intervalMs: interval)
            guard d.dx != 0 || d.dy != 0 else { return }
            let base = position ?? cursor
            let p = clamp(CGPoint(x: base.x + Double(d.dx), y: base.y + Double(d.dy)))
            position = p
            lastMove = ProcessInfo.processInfo.systemUptime
            let delta = (x: Int(d.dx), y: Int(d.dy))
            if leftDown { post(.leftMouseDragged, at: p, button: .left, delta: delta) }
            else if rightDown { post(.rightMouseDragged, at: p, button: .right, delta: delta) }
            else { post(.mouseMoved, at: p, button: .left, delta: delta) }
        case let .click(button, count):
            let p = buttonPosition()
            for n in 1...min(max(count, 1), 3) {
                post(button == .left ? .leftMouseDown : .rightMouseDown, at: p, button: button == .left ? .left : .right, clickCount: n)
                post(button == .left ? .leftMouseUp : .rightMouseUp, at: p, button: button == .left ? .left : .right, clickCount: n)
            }
        case let .btn(button, state):
            let p = buttonPosition()
            switch (button, state) {
            case (.left, .down): leftDown = true; post(.leftMouseDown, at: p, button: .left)
            case (.left, .up): leftDown = false; post(.leftMouseUp, at: p, button: .left)
            case (.right, .down): rightDown = true; post(.rightMouseDown, at: p, button: .right)
            case (.right, .up): rightDown = false; post(.rightMouseUp, at: p, button: .right)
            }
        case let .scr(dx, dy):
            // Scroll direction: verified on device to feel right with the finger-following (same-sign)
            // mapping. wheel1 = vertical, wheel2 = horizontal, pixel units.
            // High-rate input can move less than half a pixel in every sample.
            // Retain fractional movement so precision scrolling still works.
            guard dx.isFinite, dy.isFinite else { return }
            let d = scroll.step(dx: max(-100_000, min(100_000, dx)), dy: max(-100_000, min(100_000, dy)))
            guard d.dx != 0 || d.dy != 0 else { return }
            if let ev = CGEvent(scrollWheelEvent2Source: nil, units: .pixel,
                                wheelCount: 2, wheel1: Int32(d.dy), wheel2: Int32(d.dx), wheel3: 0) {
                ev.post(tap: .cghidEventTap)
            }
        default:
            break // nothing else reaches here
        }
    }

    /// Release all physical input when the companion quits.
    func releaseAll() {
        if leftDown { handleMouse(.btn(button: .left, state: .up)) }
        if rightDown { handleMouse(.btn(button: .right, state: .up)) }
        text.releaseHeld()
        position = nil
        text.restoreInputSourceNow()
    }

    func closeSession(_ sid: String) {
        for msg in inputs.close(sid) {
            if case .mod(let m, _) = msg { text.hold(m, down: false) }
            else { handleMouse(msg) }
        }
    }

    func restoreAfterDisconnect() {
        position = nil
        scroll = PointerMath(accelerationEnabled: false)
        text.restoreInputSourceNow()
    }
}

private extension CGRect {
    func distance(to p: CGPoint) -> CGFloat {
        let dx = max(minX - p.x, 0, p.x - maxX), dy = max(minY - p.y, 0, p.y - maxY)
        return (dx * dx + dy * dy).squareRoot()
    }
}
