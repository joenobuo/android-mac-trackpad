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
