import AppKit
import CoreGraphics
import TrackpadCore

@MainActor
final class EventInjector {
    private var math: PointerMath
    private var leftDown = false
    private var rightDown = false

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

    private func post(_ type: CGEventType, at p: CGPoint, button: CGMouseButton, clickCount: Int = 1) {
        guard let ev = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: p, mouseButton: button) else { return }
        ev.setIntegerValueField(.mouseEventClickState, value: Int64(clickCount))
        ev.post(tap: .cghidEventTap)
    }

    func handle(_ msg: Message) {
        switch msg {
        case let .mv(dx, dy):
            let d = math.step(dx: dx, dy: dy)
            let p = clamp(CGPoint(x: cursor.x + Double(d.dx), y: cursor.y + Double(d.dy)))
            if leftDown { post(.leftMouseDragged, at: p, button: .left) }
            else if rightDown { post(.rightMouseDragged, at: p, button: .right) }
            else { post(.mouseMoved, at: p, button: .left) }
        case let .click(button, count):
            let p = cursor
            for n in 1...max(count, 1) {
                post(button == .left ? .leftMouseDown : .rightMouseDown, at: p, button: button == .left ? .left : .right, clickCount: n)
                post(button == .left ? .leftMouseUp : .rightMouseUp, at: p, button: button == .left ? .left : .right, clickCount: n)
            }
        case let .btn(button, state):
            let p = cursor
            switch (button, state) {
            case (.left, .down): leftDown = true; post(.leftMouseDown, at: p, button: .left)
            case (.left, .up): leftDown = false; post(.leftMouseUp, at: p, button: .left)
            case (.right, .down): rightDown = true; post(.rightMouseDown, at: p, button: .right)
            case (.right, .up): rightDown = false; post(.rightMouseUp, at: p, button: .right)
            }
        default:
            break // scr/zoom/txt/key/wakeDisplay arrive in later phases
        }
    }

    /// Release any held buttons (called when a session drops).
    func releaseAll() {
        if leftDown { handle(.btn(button: .left, state: .up)) }
        if rightDown { handle(.btn(button: .right, state: .up)) }
    }
}

private extension CGRect {
    func distance(to p: CGPoint) -> CGFloat {
        let dx = max(minX - p.x, 0, p.x - maxX), dy = max(minY - p.y, 0, p.y - maxY)
        return (dx * dx + dy * dy).squareRoot()
    }
}
