import Foundation

public struct PointerMath: Sendable {
    public var accelerationEnabled: Bool
    private var residualX = 0.0
    private var residualY = 0.0

    public init(accelerationEnabled: Bool = true) { self.accelerationEnabled = accelerationEnabled }

    /// gain 1.0 at rest, rising linearly to 3.0 at 40 units/tick.
    private func gain(for magnitude: Double) -> Double {
        guard accelerationEnabled else { return 1 }
        return 1 + min(magnitude / 20, 2)
    }

    public mutating func step(dx: Double, dy: Double) -> (dx: Int, dy: Int) {
        let g = gain(for: (dx * dx + dy * dy).squareRoot())
        let x = dx * g + residualX
        let y = dy * g + residualY
        let ix = x.rounded()
        let iy = y.rounded()
        residualX = x - ix
        residualY = y - iy
        return (Int(ix), Int(iy))
    }
}
