import XCTest
@testable import TrackpadCore

final class ZoomStepperTests: XCTestCase {
    func testAccumulatesUntilStepRatio() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 1.1, at: 0.00), 0)
        XCTAssertEqual(z.feed(scale: 1.1, at: 0.05), 0)   // 1.21 < 1.25
        XCTAssertEqual(z.feed(scale: 1.1, at: 0.10), 1)   // 1.331 ≥ 1.25 → one step, remainder kept
        XCTAssertEqual(z.feed(scale: 1.2, at: 0.15), 1)   // remainder 1.0648 × 1.2 = 1.278 ≥ 1.25
    }

    func testZoomOutIsNegative() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 0.5, at: 0), -3)     // ln(0.5)/ln(1.25) = -3.1 → -3
    }

    func testBigJumpYieldsMultipleSteps() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 2.0, at: 0), 3)      // ln2/ln1.25 = 3.1 → 3
    }

    func testIdleGapResetsAccumulator() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 1.2, at: 0), 0)
        XCTAssertEqual(z.feed(scale: 1.1, at: 1.0), 0)    // 1s gap: 1.2 forgotten, 1.1 alone < 1.25
    }

    func testScaleOneOrInvalidIsNoop() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 1.0, at: 0), 0)
        XCTAssertEqual(z.feed(scale: 0, at: 0.1), 0)
        XCTAssertEqual(z.feed(scale: .nan, at: 0.2), 0)
    }
}
