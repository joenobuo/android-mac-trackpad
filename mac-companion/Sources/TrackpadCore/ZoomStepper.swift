import Foundation

/// Converts a stream of multiplicative pinch scale factors into discrete zoom steps: every
/// `stepRatio`× of accumulated scale yields one step. Idle gaps reset the accumulator so a new
/// pinch starts clean.
public struct ZoomStepper: Sendable {
    private let stepLog: Double
    private let resetAfter: TimeInterval
    private var acc: Double = 0
    private var last: TimeInterval?

    public init(stepRatio: Double = 1.25, resetAfter: TimeInterval = 0.5) {
        stepLog = log(stepRatio)
        self.resetAfter = resetAfter
    }

    public mutating func feed(scale: Double, at time: TimeInterval) -> Int {
        guard scale.isFinite, scale > 0 else { return 0 }
        if let last, time - last > resetAfter { acc = 0 }
        last = time
        acc += log(scale)
        let steps = Int((acc / stepLog).rounded(.towardZero))
        acc -= Double(steps) * stepLog
        return steps
    }
}
