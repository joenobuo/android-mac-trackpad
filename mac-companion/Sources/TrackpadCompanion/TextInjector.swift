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
    var mode: TextInjectionMode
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

    init(mode: TextInjectionMode) { self.mode = mode }

    // MARK: keys

    func press(_ stroke: KeyStroke) {
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: false) else { return }
        down.flags = stroke.flags
        up.flags = stroke.flags
        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)
    }

    // MARK: text

    func inject(text: String) async {
        let segments = TextSegmenter.segments(text)
        guard !segments.isEmpty else { return }
        switch mode {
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

    private static func isAsciiLayout(_ src: TISInputSource) -> Bool {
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
        if savedSourceId == nil,
           let current = TISCopyCurrentKeyboardInputSource()?.takeRetainedValue(),
           !Self.isAsciiLayout(current),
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

    func restoreInputSourceNow() {
        restoreTask?.cancel()
        restoreTask = nil
        if let id = savedSourceId, let s = Self.findSource(id: id) { TISSelectInputSource(s) }
        savedSourceId = nil
    }

    // MARK: B. clipboard

    private func injectViaClipboard(_ segments: [TextSegment]) async {
        let pb = NSPasteboard.general
        for seg in segments {
            switch seg {
            case .newline: pressEnter()
            case .text(let t):
                let previous = pb.string(forType: .string)
                pb.clearContents()
                pb.setString(t, forType: .string)
                press(KeyStroke(keyCode: 9, flags: .maskCommand))   // Cmd+V
                try? await Task.sleep(for: .milliseconds(Self.pasteSettleMs))
                pb.clearContents()
                if let previous { pb.setString(previous, forType: .string) }
            }
        }
    }
}
