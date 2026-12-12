import Foundation

public enum MouseButton: String, Codable, Sendable, Equatable { case left = "l", right = "r" }
public enum ButtonState: String, Codable, Sendable, Equatable { case down = "d", up = "u" }

public enum Message: Equatable, Sendable {
    case hello(v: Int, deviceId: String, name: String, token: String?, probe: Bool = false)
    case pairPin
    case pair(pin: String)
    case paired(token: String, macAddr: String, hostName: String, udpSid: String? = nil, bleId: String? = nil, ordered: Bool = false, packed: Bool = false)
    case ready(hostName: String, udpSid: String?, bleId: String?, ordered: Bool = false, packed: Bool = false)
    case motion(Motion)
    case err(code: String, msg: String)
    // intervalMs is derived from motion timestamps locally. Legacy mv has no timing field.
    case mv(dx: Double, dy: Double, intervalMs: Int64? = nil)
    case btn(button: MouseButton, state: ButtonState)
    case click(button: MouseButton, count: Int)
    case scr(dx: Double, dy: Double)
    case zoom(scale: Double)
    case txt(String)
    case key(k: String, mod: [String])
    case mod(m: String, state: ButtonState)
    case wakeDisplay
    case ping
    case pong

    public struct DecodingFailure: Error, Equatable { public let type: String }

    private enum Keys: String, CodingKey {
        case t, v, deviceId, name, token, pin, macAddr, hostName, udpSid, bleId, code, msg, dx, dy, b, s, n, k, m, mod, probe, ordered, packed
    }

    public static func decode(_ data: Data) throws -> Message {
        try JSONDecoder().decode(Message.self, from: data)
    }

    public func encode() throws -> Data {
        try JSONEncoder().encode(self)
    }
}

extension Message: Codable {
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        let t = try c.decode(String.self, forKey: .t)
        switch t {
        case "hello":
            self = .hello(v: try c.decode(Int.self, forKey: .v),
                          deviceId: try c.decode(String.self, forKey: .deviceId),
                          name: try c.decode(String.self, forKey: .name),
                          token: try c.decodeIfPresent(String.self, forKey: .token),
                          probe: try c.decodeIfPresent(Bool.self, forKey: .probe) ?? false)
        case "pairPin": self = .pairPin
        case "pair": self = .pair(pin: try c.decode(String.self, forKey: .pin))
        case "paired":
            self = .paired(token: try c.decode(String.self, forKey: .token),
                           macAddr: try c.decode(String.self, forKey: .macAddr),
                           hostName: try c.decode(String.self, forKey: .hostName),
                           udpSid: try c.decodeIfPresent(String.self, forKey: .udpSid),
                           bleId: try c.decodeIfPresent(String.self, forKey: .bleId),
                           ordered: try c.decodeIfPresent(Bool.self, forKey: .ordered) ?? false,
                           packed: try c.decodeIfPresent(Bool.self, forKey: .packed) ?? false)
        case "ready": self = .ready(hostName: try c.decode(String.self, forKey: .hostName),
                                     udpSid: try c.decodeIfPresent(String.self, forKey: .udpSid),
                                     bleId: try c.decodeIfPresent(String.self, forKey: .bleId),
                                     ordered: try c.decodeIfPresent(Bool.self, forKey: .ordered) ?? false,
                                     packed: try c.decodeIfPresent(Bool.self, forKey: .packed) ?? false)
        case "motion": self = .motion(try Motion(from: decoder))
        case "err": self = .err(code: try c.decode(String.self, forKey: .code), msg: try c.decode(String.self, forKey: .msg))
        case "mv": self = .mv(dx: try c.decode(Double.self, forKey: .dx), dy: try c.decode(Double.self, forKey: .dy))
        case "btn": self = .btn(button: try c.decode(MouseButton.self, forKey: .b), state: try c.decode(ButtonState.self, forKey: .s))
        case "click": self = .click(button: try c.decode(MouseButton.self, forKey: .b), count: try c.decode(Int.self, forKey: .n))
        case "scr": self = .scr(dx: try c.decode(Double.self, forKey: .dx), dy: try c.decode(Double.self, forKey: .dy))
        case "zoom": self = .zoom(scale: try c.decode(Double.self, forKey: .s))
        case "txt": self = .txt(try c.decode(String.self, forKey: .s))
        case "key": self = .key(k: try c.decode(String.self, forKey: .k), mod: try c.decodeIfPresent([String].self, forKey: .mod) ?? [])
        case "mod": self = .mod(m: try c.decode(String.self, forKey: .m), state: try c.decode(ButtonState.self, forKey: .s))
        case "wakeDisplay": self = .wakeDisplay
        case "ping": self = .ping
        case "pong": self = .pong
        default: throw DecodingFailure(type: t)
        }
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        switch self {
        case let .hello(v, deviceId, name, token, probe):
            if probe { try c.encode(true, forKey: .probe) }
            try c.encode("hello", forKey: .t); try c.encode(v, forKey: .v)
            try c.encode(deviceId, forKey: .deviceId); try c.encode(name, forKey: .name)
            try c.encodeIfPresent(token, forKey: .token)
        case .pairPin: try c.encode("pairPin", forKey: .t)
        case let .pair(pin): try c.encode("pair", forKey: .t); try c.encode(pin, forKey: .pin)
        case let .paired(token, macAddr, hostName, udpSid, bleId, ordered, packed):
            if packed { try c.encode(true, forKey: .packed) }
            try c.encodeIfPresent(udpSid, forKey: .udpSid)
            try c.encodeIfPresent(bleId, forKey: .bleId)
            if ordered { try c.encode(true, forKey: .ordered) }
            try c.encode("paired", forKey: .t); try c.encode(token, forKey: .token)
            try c.encode(macAddr, forKey: .macAddr); try c.encode(hostName, forKey: .hostName)
        case let .motion(motion):
            try c.encode("motion", forKey: .t)
            try motion.encode(to: encoder)
        case let .ready(hostName, udpSid, bleId, ordered, packed):
            if packed { try c.encode(true, forKey: .packed) }
            if ordered { try c.encode(true, forKey: .ordered) }
            try c.encode("ready", forKey: .t); try c.encode(hostName, forKey: .hostName)
            try c.encodeIfPresent(udpSid, forKey: .udpSid)
            try c.encodeIfPresent(bleId, forKey: .bleId)
        case let .err(code, msg): try c.encode("err", forKey: .t); try c.encode(code, forKey: .code); try c.encode(msg, forKey: .msg)
        case let .mv(dx, dy, _): try c.encode("mv", forKey: .t); try c.encode(dx, forKey: .dx); try c.encode(dy, forKey: .dy)
        case let .btn(b, s): try c.encode("btn", forKey: .t); try c.encode(b, forKey: .b); try c.encode(s, forKey: .s)
        case let .click(b, n): try c.encode("click", forKey: .t); try c.encode(b, forKey: .b); try c.encode(n, forKey: .n)
        case let .scr(dx, dy): try c.encode("scr", forKey: .t); try c.encode(dx, forKey: .dx); try c.encode(dy, forKey: .dy)
        case let .zoom(s): try c.encode("zoom", forKey: .t); try c.encode(s, forKey: .s)
        case let .txt(s): try c.encode("txt", forKey: .t); try c.encode(s, forKey: .s)
        case let .key(k, mod): try c.encode("key", forKey: .t); try c.encode(k, forKey: .k); try c.encode(mod, forKey: .mod)
        case let .mod(m, s): try c.encode("mod", forKey: .t); try c.encode(m, forKey: .m); try c.encode(s, forKey: .s)
        case .wakeDisplay: try c.encode("wakeDisplay", forKey: .t)
        case .ping: try c.encode("ping", forKey: .t)
        case .pong: try c.encode("pong", forKey: .t)
        }
    }
}
