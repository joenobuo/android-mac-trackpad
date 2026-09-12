import CoreGraphics

public struct KeyStroke: Equatable, Sendable {
    public let keyCode: UInt16
    public let flags: CGEventFlags
    public init(keyCode: UInt16, flags: CGEventFlags) { self.keyCode = keyCode; self.flags = flags }
}

/// Maps protocol `key` names / single characters + modifier names to ANSI (US) virtual key codes.
public enum KeyMap {
    private static let named: [String: UInt16] = [
        "enter": 36, "backspace": 51, "delete": 117, "tab": 48, "esc": 53,
        "up": 126, "down": 125, "left": 123, "right": 124, "space": 49,
    ]

    private static let chars: [Character: UInt16] = [
        "a": 0, "s": 1, "d": 2, "f": 3, "h": 4, "g": 5, "z": 6, "x": 7, "c": 8, "v": 9,
        "b": 11, "q": 12, "w": 13, "e": 14, "r": 15, "y": 16, "t": 17,
        "1": 18, "2": 19, "3": 20, "4": 21, "6": 22, "5": 23, "=": 24, "9": 25, "7": 26,
        "-": 27, "8": 28, "0": 29, "]": 30, "o": 31, "u": 32, "[": 33, "i": 34, "p": 35,
        "l": 37, "j": 38, "'": 39, "k": 40, ";": 41, "\\": 42, ",": 43, "/": 44,
        "n": 45, "m": 46, ".": 47, "`": 50,
    ]

    public static func flags(for mod: [String]) -> CGEventFlags {
        var f: CGEventFlags = []
        for m in mod {
            switch m {
            case "cmd": f.insert(.maskCommand)
            case "ctrl": f.insert(.maskControl)
            case "opt": f.insert(.maskAlternate)
            case "shift": f.insert(.maskShift)
            default: break
            }
        }
        return f
    }

    public static func resolve(k: String, mod: [String]) -> KeyStroke? {
        var f = flags(for: mod)
        if let code = named[k] { return KeyStroke(keyCode: code, flags: f) }
        guard k.count == 1, let ch = k.first else { return nil }
        if ch.isUppercase, let code = chars[Character(ch.lowercased())] {
            f.insert(.maskShift)
            return KeyStroke(keyCode: code, flags: f)
        }
        guard let code = chars[ch] else { return nil }
        return KeyStroke(keyCode: code, flags: f)
    }
}
