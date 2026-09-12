import XCTest
@testable import TrackpadCore

final class UdpGateTests: XCTestCase {
    private let ok: (String) -> Bool = { $0 == "good" }

    func testMvWithValidSidIsInjected() {
        let d = Data(#"{"t":"mv","dx":1.5,"dy":-0.5,"sid":"good"}"#.utf8)
        XCTAssertEqual(UdpGate.classify(d, isValidSid: ok), .inject(.mv(dx: 1.5, dy: -0.5)))
    }

    func testScrWithValidSidIsInjected() {
        let d = Data(#"{"t":"scr","dx":-2,"dy":7.5,"sid":"good"}"#.utf8)
        XCTAssertEqual(UdpGate.classify(d, isValidSid: ok), .inject(.scr(dx: -2, dy: 7.5)))
    }

    func testPingWithValidSidIsPong() {
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"ping","sid":"good"}"#.utf8), isValidSid: ok), .pong)
    }

    func testBadOrMissingSidIsDropped() {
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"mv","dx":1,"dy":1,"sid":"bad"}"#.utf8), isValidSid: ok), .drop)
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"mv","dx":1,"dy":1}"#.utf8), isValidSid: ok), .drop)
    }

    func testOnlyMvAndPingAreAccepted() {
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"click","b":"l","n":1,"sid":"good"}"#.utf8), isValidSid: ok), .drop)
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"txt","s":"x","sid":"good"}"#.utf8), isValidSid: ok), .drop)
    }

    func testGarbageIsDropped() {
        XCTAssertEqual(UdpGate.classify(Data("not json".utf8), isValidSid: ok), .drop)
        XCTAssertEqual(UdpGate.classify(Data(#"[1,2]"#.utf8), isValidSid: ok), .drop)
    }

    func testFixtureRoundTrip() throws {
        XCTAssertEqual(UdpGate.classify(try Fixtures.load("udp_mv"), isValidSid: { $0 == "0123456789abcdef0123456789abcdef" }),
                       .inject(.mv(dx: 1.5, dy: -0.5)))
    }
}
