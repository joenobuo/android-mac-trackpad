import Foundation

/// A cursor snapshot since the preceding button event. A button closes that epoch on
/// WebSocket, carrying its final displacement even if a fast-path packet went missing.
public struct Motion: Codable, Sendable, Equatable {
    public let epoch, seq: Int64
    public let x, y: Double
    public let ms: Int64?
    public let b: MouseButton?
    public let s: ButtonState?
    public let n: Int?

    public init(epoch: Int64, seq: Int64, x: Double, y: Double,
                b: MouseButton? = nil, s: ButtonState? = nil, n: Int? = nil, ms: Int64? = nil) {
        self.epoch = epoch; self.seq = seq; self.x = x; self.y = y
        self.ms = ms
        self.b = b; self.s = s; self.n = n
    }

    public var isMove: Bool { b == nil && s == nil && n == nil }
}

private struct PointerStream {
    var epoch: Int64 = 0
    var seq: Int64 = 0
    var x = 0.0, y = 0.0
    var lastMs: Int64?
    // Keep only the latest cumulative sample if a later gesture overtakes a WS button.
    var future: Motion?

    mutating func consume(_ m: Motion) -> [Message] {
        guard m.epoch >= epoch, m.epoch < Int64.max, m.seq > 0,
              abs(m.x) <= 1e12, abs(m.y) <= 1e12 else { return [] }
        if m.epoch > epoch {
            if m.isMove, future.map({ ($0.epoch, $0.seq) < (m.epoch, m.seq) }) ?? true {
                future = m
            }
            return []
        }
        guard m.seq > seq else { return [] }
        let button: Message?
        switch (m.b, m.s, m.n) {
        case (nil, nil, nil): button = nil
        case (let b?, let s?, nil): button = .btn(button: b, state: s)
        case (let b?, nil, let n?): button = .click(button: b, count: n)
        default: return []
        }
        var events: [Message] = []
        // Use the sender's sample clock, never the jittery packet arrival interval.
        let ms = m.ms.flatMap { $0 > 0 ? $0 : nil }
        if x != m.x || y != m.y {
            var interval: Int64?
            if let ms, let lastMs, ms > lastMs { interval = ms - lastMs }
            events.append(.mv(dx: m.x - x, dy: m.y - y, intervalMs: interval))
        }
        lastMs = ms
        x = m.x; y = m.y; seq = m.seq
        if let button {
            events.append(button)
            epoch += 1; seq = 0; x = 0; y = 0; lastMs = nil
            if let next = future, next.epoch == epoch {
                future = nil
                events += consume(next)
            }
        }
        return events
    }
}

/// Shared physical input is pressed on the first owner's down and released on the
/// last owner's up. A probe or reconnect cannot release another session's holds.
public struct SessionInputs {
    private enum Hold: Hashable {
        case button(MouseButton)
        case modifier(String)
        var up: Message {
            switch self {
            case .button(let b): return .btn(button: b, state: .up)
            case .modifier(let m): return .mod(m: m, state: .up)
            }
        }
    }
    private var streams: [String: PointerStream] = [:]
    private var owners: [Hold: Set<String>] = [:]

    public init() {}

    public mutating func receive(_ input: Message, from sid: String) -> [Message] {
        if case .motion(let sample) = input {
            let events = streams[sid, default: PointerStream()].consume(sample)
            return events.filter { shouldPost($0, from: sid) }
        }
        return shouldPost(input, from: sid) ? [input] : []
    }

    private mutating func shouldPost(_ input: Message, from sid: String) -> Bool {
        let hold: Hold, state: ButtonState
        switch input {
        case .btn(let button, let s): hold = .button(button); state = s
        case .mod(let name, let s):
            guard KeyMap.modifierKey(named: name) != nil else { return false }
            hold = .modifier(name); state = s
        default: return true
        }
        if state == .down {
            let first = owners[hold] == nil
            owners[hold, default: []].insert(sid)
            return first
        }
        guard owners[hold]?.remove(sid) != nil, owners[hold]?.isEmpty == true else { return false }
        owners[hold] = nil
        return true
    }

    public mutating func close(_ sid: String) -> [Message] {
        streams[sid] = nil
        return owners.keys.map(\.up).filter { shouldPost($0, from: sid) }
    }
}
