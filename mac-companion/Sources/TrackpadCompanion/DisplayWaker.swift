import CoreGraphics
import IOKit.pwr_mgt

/// Turns the display back on after sleep: declare user activity to power management, then nudge
/// the cursor by one pixel and back so the window server treats it as real input.
enum DisplayWaker {
    @MainActor
    static func wake() {
        var id: IOPMAssertionID = 0
        IOPMAssertionDeclareUserActivity("MacTrackpad wakeDisplay" as CFString, kIOPMUserActiveLocal, &id)
        let p = CGEvent(source: nil)?.location ?? .zero
        for dx in [1.0, -1.0] {
            let q = CGPoint(x: p.x + dx, y: p.y)
            CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: q, mouseButton: .left)?
                .post(tap: .cghidEventTap)
        }
    }
}
