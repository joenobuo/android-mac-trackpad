import AppKit
import Carbon.HIToolbox
import CoreGraphics
import TrackpadCore

enum TextInjectionMode: String, CaseIterable, Identifiable {
    case inputSource, clipboard
    var id: String { rawValue }
    var label: String {
        switch self {
        case .inputSource: return "入力ソース切替 (ABC)"
        case .clipboard: return "クリップボード経由"
        }
    }
}

/// Injects Unicode text and key strokes. Text goes through one of two strategies:
///  A. switch the keyboard input source to ABC, post `CGEventKeyboardSetUnicodeString` chunks,
///     switch back after a short idle (so rapid live sends don't flap the input source);
///  B. put the text on the pasteboard, press Cmd+V, restore the previous string contents.
@MainActor
final class TextInjector {
    var mode: TextInjectionMode {
        didSet {
            // Leaving .inputSource must not leave the Mac stuck on ABC. Route through
            // restoreInputSourceNow() so an in-flight injection (see `injectionDepth`) defers
            // the actual switch-back until it completes instead of losing it.
            if oldValue == .inputSource && mode != .inputSource {
                restoreInputSourceNow()
            }
        }
    }
    /// Time to let the input source switch settle before posting text.
    static let switchSettleMs = 60
    /// Idle time after the last injection before the original input source is restored.
    static let restoreIdleMs = 300
    /// Time after Cmd+V before the pasteboard is restored.
    static let pasteSettleMs = 150

    /// The previous input source's id, saved so we can restore it. `TISInputSource` is not
    /// `Sendable`, so we keep only its string id and re-look it up via `TISCreateInputSourceList`
    /// on restore rather than holding the object across the (implicit) actor boundary.
    private var savedSourceId: String?
    private var restoreTask: Task<Void, Never>?
    /// Depth of `inject(text:)` calls currently suspended (e.g. awaiting `switchSettleMs`). While
    /// this is > 0 a requested restore is deferred (`pendingRestore`) rather than applied
    /// immediately, since another MainActor task (e.g. `releaseAll`, or a mode change) could run
    /// during that suspension and would otherwise race with the in-flight switch.
    private var injectionDepth = 0
    private var pendingRestore = false

    init(mode: TextInjectionMode) { self.mode = mode }

    // MARK: keys

    /// Modifiers currently held down on behalf of the phone (`mod` messages). Merged into every
    /// key stroke's flags, and released on session close via `releaseHeld()`.
    private(set) var held: CGEventFlags = []
    var hasHeld: Bool { !held.isEmpty }

    private func postFlagsChanged(virtualKey: UInt16, flags: CGEventFlags, keyDown: Bool) {
        guard let ev = CGEvent(keyboardEventSource: nil, virtualKey: virtualKey, keyDown: keyDown) else { return }
        ev.type = .flagsChanged
        ev.flags = flags
        ev.post(tap: .cghidEventTap)
    }

    /// Press (down=true) or release a modifier and keep it that way. Idempotent: a repeated
    /// down/up for the same modifier posts nothing. Unknown names are logged and ignored.
    func hold(_ name: String, down: Bool) {
        guard let m = KeyMap.modifierKey(named: name) else {
            NSLog("TextInjector: unknown modifier %@", name); return
        }
        if held.contains(m.flag) == down { return }
        if down { held.insert(m.flag) } else { held.remove(m.flag) }
        postFlagsChanged(virtualKey: m.code, flags: held, keyDown: down)
    }

    /// Release every held modifier (session closed, another device took over, …).
    func releaseHeld() {
        for m in KeyMap.modifierKeys.reversed() where held.contains(m.flag) {
            held.remove(m.flag)
            postFlagsChanged(virtualKey: m.code, flags: held, keyDown: false)
        }
    }

    func press(_ stroke: KeyStroke) {
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: false) else { return }
        let flags = stroke.flags.union(held)
        down.flags = flags
        up.flags = flags

        // Modifiers present in `stroke.flags` are also asserted via flagsChanged events, since a
        // keyDown/keyUp's `.flags` field alone doesn't update the system's persistent modifier
        // state — without this, a modifier used for a shortcut can appear "stuck" for subsequent
        // unrelated clicks/keys until a real physical modifier press/release resyncs it.
        // Modifiers already held via `hold()` are left alone so they stay down after the stroke.
        let transient = KeyMap.modifierKeys.filter { stroke.flags.contains($0.flag) && !held.contains($0.flag) }
        var accumulated = held
        for m in transient {
            accumulated.insert(m.flag)
            postFlagsChanged(virtualKey: m.code, flags: accumulated, keyDown: true)
        }

        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)

        for m in transient.reversed() {
            accumulated.remove(m.flag)
            postFlagsChanged(virtualKey: m.code, flags: accumulated, keyDown: false)
        }
    }

    /// Cache of resolved key codes, keyed by (layout id, character), since `UCKeyTranslate`
    /// scanning is relatively expensive and the layout rarely changes mid-session.
    private static var keyCodeCache: [String: (UInt16, needsShift: Bool)] = [:]

    /// Virtual key that types `ch` on the current keyboard layout, and whether Shift is needed.
    /// `nil` if no key on the layout produces `ch`. Resolves against the *active* layout so
    /// non-ANSI layouts (JIS, etc.) still work, rather than hard-coding ANSI virtual key codes.
    static func keyCode(for ch: Character) -> (UInt16, needsShift: Bool)? {
        guard let src = TISCopyCurrentKeyboardLayoutInputSource()?.takeRetainedValue(),
              let layoutId = sourceId(src) else { return nil }
        let cacheKey = "\(layoutId)|\(ch)"
        if let cached = keyCodeCache[cacheKey] { return cached }
        guard let dataPtr = TISGetInputSourceProperty(src, kTISPropertyUnicodeKeyLayoutData) else { return nil }
        let data = Unmanaged<CFData>.fromOpaque(dataPtr).takeUnretainedValue()
        let target = String(ch)
        var result: (UInt16, Bool)?
        let kbdType = UInt32(LMGetKbdType())
        let byteCount = CFDataGetLength(data)
        withUnsafeTemporaryAllocation(byteCount: byteCount, alignment: MemoryLayout<UCKeyboardLayout>.alignment) { buf in
            CFDataGetBytes(data, CFRange(location: 0, length: byteCount), buf.baseAddress!.assumingMemoryBound(to: UInt8.self))
            guard let layoutPtr = buf.baseAddress?.assumingMemoryBound(to: UCKeyboardLayout.self) else { return }
            for shift in [false, true] {
                if result != nil { break }
                for virtualKey in UInt16(0)..<128 {
                    var deadKeyState: UInt32 = 0
                    var output = [UniChar](repeating: 0, count: 4)
                    var actualLength = 0
                    let modifierKeyState: UInt32 = shift ? (UInt32(shiftKey) >> 8) & 0xFF : 0
                    let status = UCKeyTranslate(
                        layoutPtr, virtualKey, UInt16(kUCKeyActionDown), modifierKeyState,
                        kbdType, OptionBits(kUCKeyTranslateNoDeadKeysBit),
                        &deadKeyState, output.count, &actualLength, &output)
                    if status == noErr, actualLength > 0,
                       String(utf16CodeUnits: output, count: actualLength) == target {
                        result = (virtualKey, shift)
                        break
                    }
                }
            }
        }
        if let result { keyCodeCache[cacheKey] = result }
        return result
    }

    // MARK: text

    func inject(text: String) async {
        let segments = TextSegmenter.segments(text)
        guard !segments.isEmpty else { return }
        let activeMode = mode
        injectionDepth += 1
        defer {
            injectionDepth -= 1
            if injectionDepth == 0 && pendingRestore {
                performRestoreNow()
            }
        }
        switch activeMode {
        case .inputSource: await injectViaInputSource(segments)
        case .clipboard: await injectViaClipboard(segments)
        }
    }

    private func postUnicode(_ chunk: String) {
        let units = Array(chunk.utf16)
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: 0, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: 0, keyDown: false) else { return }
        units.withUnsafeBufferPointer { buf in
            down.keyboardSetUnicodeString(stringLength: buf.count, unicodeString: buf.baseAddress)
            up.keyboardSetUnicodeString(stringLength: buf.count, unicodeString: buf.baseAddress)
        }
        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)
    }

    private func pressEnter() { press(KeyStroke(keyCode: 36, flags: [])) }

    // MARK: A. input source switch

    private static func findSource(id: String) -> TISInputSource? {
        let props: [CFString: Any] = [kTISPropertyInputSourceID: id]
        if let list = TISCreateInputSourceList(props as CFDictionary, false)?.takeRetainedValue() as? [TISInputSource],
           let src = list.first { return src }
        return nil
    }

    private static func abcSource() -> TISInputSource? {
        for id in ["com.apple.keylayout.ABC", "com.apple.keylayout.US"] {
            if let src = findSource(id: id) { return src }
        }
        return nil
    }

    /// `kTISPropertyInputSourceIsASCIICapable` alone is not enough: it's a property of the input
    /// *source*, not the active input *mode*. Japanese Kotoeri owns a Roman sub-mode and reports
    /// ASCII-capable true even while the user is in かな mode, so relying on this alone would skip
    /// the ABC switch in exactly the case it exists for. We only skip switching when the current
    /// source is also a plain keyboard layout (`kTISTypeKeyboardLayout`) — an IME's composite
    /// source (e.g. Kotoeri) is a different input source type and always requires switching away.
    private static func isASCIICapable(_ src: TISInputSource) -> Bool {
        guard let ptr = TISGetInputSourceProperty(src, kTISPropertyInputSourceIsASCIICapable) else { return false }
        return CFBooleanGetValue(Unmanaged<CFBoolean>.fromOpaque(ptr).takeUnretainedValue())
    }

    /// True only for a plain keyboard layout (not an IME/input method's composite input source).
    /// Combined with `isASCIICapable`, this correctly distinguishes "ABC/US layout" (skip switch)
    /// from "Kotoeri in Roman mode" (still switch), since the latter is ASCII-capable but is not a
    /// `kTISTypeKeyboardLayout` source.
    private static func isKeyboardLayout(_ src: TISInputSource) -> Bool {
        guard let ptr = TISGetInputSourceProperty(src, kTISPropertyInputSourceType) else { return false }
        let type = Unmanaged<CFString>.fromOpaque(ptr).takeUnretainedValue() as String
        return type == (kTISTypeKeyboardLayout as String)
    }

    private static func sourceId(_ src: TISInputSource) -> String? {
        guard let ptr = TISGetInputSourceProperty(src, kTISPropertyInputSourceID) else { return nil }
        return Unmanaged<CFString>.fromOpaque(ptr).takeUnretainedValue() as String
    }

    private func injectViaInputSource(_ segments: [TextSegment]) async {
        restoreTask?.cancel()
        restoreTask = nil
        // Don't start a fresh switch-away while a restore is pending (e.g. the mode was just
        // changed away from .inputSource by an injection still in flight) — let that restore win.
        if savedSourceId == nil, !pendingRestore,
           let current = TISCopyCurrentKeyboardInputSource()?.takeRetainedValue(),
           !(Self.isKeyboardLayout(current) && Self.isASCIICapable(current)),
           let abc = Self.abcSource() {
            savedSourceId = Self.sourceId(current)
            TISSelectInputSource(abc)
            try? await Task.sleep(for: .milliseconds(Self.switchSettleMs))
        }
        for seg in segments {
            switch seg {
            case .text(let t): postUnicode(t)
            case .newline: pressEnter()
            }
        }
        scheduleRestore()
    }

    private func scheduleRestore() {
        guard savedSourceId != nil else { return }
        restoreTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(Self.restoreIdleMs))
            if Task.isCancelled { return }
            self?.restoreInputSourceNow()
        }
    }

    /// Requests an immediate restore of the saved input source. If an `inject(text:)` call is
    /// currently suspended (e.g. inside `switchSettleMs`), the restore is deferred until it
    /// finishes instead of racing with it — see `injectionDepth`/`pendingRestore` in `inject`.
    func restoreInputSourceNow() {
        guard injectionDepth == 0 else {
            pendingRestore = true
            return
        }
        performRestoreNow()
    }

    private func performRestoreNow() {
        restoreTask?.cancel()
        restoreTask = nil
        pendingRestore = false
        if let id = savedSourceId, let s = Self.findSource(id: id) { TISSelectInputSource(s) }
        savedSourceId = nil
    }

    // MARK: B. clipboard

    private func injectViaClipboard(_ segments: [TextSegment]) async {
        let pb = NSPasteboard.general
        // The 20-UTF-16-unit chunking in TextSegmenter exists for
        // CGEventKeyboardSetUnicodeString's per-event limit, which doesn't apply to the
        // pasteboard. Coalesce consecutive `.text` segments into one paste so we don't do a
        // pasteboard save/restore + Cmd+V + 150ms wait per 20-char chunk; only `.newline` still
        // breaks a paste (it's sent as a real Enter keystroke).
        var pending = ""
        func flushPending() async {
            guard !pending.isEmpty else { return }
            let t = pending
            pending = ""
            let previous = pb.string(forType: .string)
            pb.clearContents()
            pb.setString(t, forType: .string)
            press(KeyStroke(keyCode: 9, flags: .maskCommand))   // Cmd+V
            try? await Task.sleep(for: .milliseconds(Self.pasteSettleMs))
            pb.clearContents()
            if let previous { pb.setString(previous, forType: .string) }
        }
        for seg in segments {
            switch seg {
            case .newline:
                await flushPending()
                pressEnter()
            case .text(let t):
                pending += t
            }
        }
        await flushPending()
    }
}
