import Foundation

public struct PointerMath: Sendable {
    public var accelerationEnabled: Bool
    private var residualX = 0.0
    private var residualY = 0.0

    public init(accelerationEnabled: Bool = true) { self.accelerationEnabled = accelerationEnabled }

    /// Gain 1.0 at rest, rising linearly to 3.0 at 40 units per 8 ms.
    private func gain(for magnitude: Double) -> Double {
        guard accelerationEnabled else { return 1 }
        return 1 + min(magnitude / 20, 2)
    }

    public mutating func step(dx: Double, dy: Double, intervalMs: Int64? = nil) -> (dx: Int, dy: Int) {
        // Preserve the old 125 Hz curve on faster panels and across missed snapshots.
        // The first sample after a pause has no meaningful speed estimate.
        let dt = intervalMs.flatMap { (1...64).contains($0) ? max(2, $0) : nil } ?? 8
        let g = gain(for: (dx * dx + dy * dy).squareRoot() * 8 / Double(dt))
        let x = dx * g + residualX
        let y = dy * g + residualY
        let ix = x.rounded()
        let iy = y.rounded()
        residualX = x - ix
        residualY = y - iy
        return (Int(ix), Int(iy))
    }
}
