import XCTest
@testable import TrackpadCore

final class PointerMathTests: XCTestCase {
    func testNoAccelerationPassesIntegersThrough() {
        var pm = PointerMath(accelerationEnabled: false)
        XCTAssertEqual(pm.step(dx: 3, dy: -4).dx, 3)
        XCTAssertEqual(pm.step(dx: 3, dy: -4).dy, -4)
    }

    func testSubpixelResidualIsCarriedOver() {
        var pm = PointerMath(accelerationEnabled: false)
        var total = 0
        for _ in 0..<10 { total += pm.step(dx: 0.4, dy: 0).dx }
        XCTAssertEqual(total, 4)
    }

    func testAccelerationGrowsWithSpeedButIsBounded() {
        var pm = PointerMath(accelerationEnabled: true)
        let slow = pm.step(dx: 2, dy: 0).dx
        var fast = PointerMath(accelerationEnabled: true)
        let big = fast.step(dx: 40, dy: 0).dx
        XCTAssertGreaterThanOrEqual(slow, 2)
        XCTAssertGreaterThan(big, 40)
        XCTAssertLessThanOrEqual(big, 40 * 3)
    }

    func testMacAddressFormat() {
        // Mac Studio has en0 wired; on other machines this may be nil.
        if let mac = MacAddress.primaryEthernet() {
            XCTAssertEqual(mac.split(separator: ":").count, 6)
            XCTAssertEqual(mac, mac.lowercased())
        }
    }

    func testSameSpeedAtDifferentReportRatesHasSameGain() {
        func travel(_ ms: Int64) -> Int {
            var math = PointerMath()
            return (0..<(160 / ms)).reduce(0) { total, _ in
                total + math.step(dx: Double(ms), dy: 0, intervalMs: ms).dx
            }
        }
        XCTAssertEqual(travel(4), travel(8))
        XCTAssertEqual(travel(16), travel(8))
        var math = PointerMath()
        XCTAssertEqual(math.step(dx: 10, dy: 0, intervalMs: 1000).dx, 15)
    }
}
