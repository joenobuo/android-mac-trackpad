import AppKit
import CoreGraphics
import TrackpadCore

@MainActor
final class EventInjector {
    private var math: PointerMath
    private var leftDown = false
    private var rightDown = false
    /// Locally tracked cursor position. The HID cursor lags posted events at 125 Hz, so re-reading
    /// it per `mv` drops motion; we advance our own copy instead and re-seed it whenever a gesture
    /// boundary makes a physical mouse move plausible.
    private var position: CGPoint?

    init(accelerationEnabled: Bool) { math = PointerMath(accelerationEnabled: accelerationEnabled) }

    func setAcceleration(_ on: Bool) { math.accelerationEnabled = on }

    private var cursor: CGPoint { CGEvent(source: nil)?.location ?? .zero }

    /// CG coordinate space (origin top-left of main display). Keep the cursor on some screen.
    private func clamp(_ p: CGPoint) -> CGPoint {
        let mainHeight = NSScreen.screens.first?.frame.height ?? 0
        let rects = NSScreen.screens.map { s -> CGRect in
            CGRect(x: s.frame.origin.x, y: mainHeight - s.frame.origin.y - s.frame.height,
                   width: s.frame.width, height: s.frame.height)
        }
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

    func handle(_ msg: Message) {
        switch msg {
        case let .mv(dx, dy):
            let d = math.step(dx: dx, dy: dy)
            let base = position ?? cursor
            let p = clamp(CGPoint(x: base.x + Double(d.dx), y: base.y + Double(d.dy)))
            position = p
            let delta = (x: Int(d.dx), y: Int(d.dy))
            if leftDown { post(.leftMouseDragged, at: p, button: .left, delta: delta) }
            else if rightDown { post(.rightMouseDragged, at: p, button: .right, delta: delta) }
            else { post(.mouseMoved, at: p, button: .left, delta: delta) }
        case let .click(button, count):
            position = nil
            let p = cursor
            for n in 1...min(max(count, 1), 3) {
                post(button == .left ? .leftMouseDown : .rightMouseDown, at: p, button: button == .left ? .left : .right, clickCount: n)
                post(button == .left ? .leftMouseUp : .rightMouseUp, at: p, button: button == .left ? .left : .right, clickCount: n)
            }
        case let .btn(button, state):
            position = nil
            let p = cursor
            switch (button, state) {
            case (.left, .down): leftDown = true; post(.leftMouseDown, at: p, button: .left)
            case (.left, .up): leftDown = false; post(.leftMouseUp, at: p, button: .left)
            case (.right, .down): rightDown = true; post(.rightMouseDown, at: p, button: .right)
            case (.right, .up): rightDown = false; post(.rightMouseUp, at: p, button: .right)
            }
        case let .scr(dx, dy):
            // Natural scrolling: finger-down (dy>0) should move content the Magic Trackpad way.
            // wheel1 = vertical, wheel2 = horizontal, pixel units. Sign verified on device (Task 4 manual);
            // flip here if direction feels inverted.
            // Guard finiteness and clamp before converting: Int32(Double) traps on NaN/±Inf/|v|>2^31.
            func wheel(_ v: Double) -> Int32 {
                guard v.isFinite else { return 0 }
                return Int32(max(-100_000, min(100_000, v.rounded())))
            }
            if let ev = CGEvent(scrollWheelEvent2Source: nil, units: .pixel,
                                wheelCount: 2, wheel1: wheel(-dy), wheel2: wheel(-dx), wheel3: 0) {
                ev.post(tap: .cghidEventTap)
            }
        default:
            break // zoom/txt/key/wakeDisplay arrive in later phases
        }
    }

    /// Release any held buttons (called when a session drops).
    func releaseAll() {
        if leftDown { handle(.btn(button: .left, state: .up)) }
        if rightDown { handle(.btn(button: .right, state: .up)) }
        position = nil
    }
}

private extension CGRect {
    func distance(to p: CGPoint) -> CGFloat {
        let dx = max(minX - p.x, 0, p.x - maxX), dy = max(minY - p.y, 0, p.y - maxY)
        return (dx * dx + dy * dy).squareRoot()
    }
}
