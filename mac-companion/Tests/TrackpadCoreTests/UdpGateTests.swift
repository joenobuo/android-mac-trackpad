import XCTest
@testable import TrackpadCore

final class UdpGateTests: XCTestCase {
    private let ok: (String) -> Bool = { $0 == "good" }

    func testMvWithValidSidIsInjected() {
        let d = Data(#"{"t":"mv","dx":1.5,"dy":-0.5,"sid":"good"}"#.utf8)
        XCTAssertEqual(UdpGate.classify(d, isValidSid: ok), .inject("good", .mv(dx: 1.5, dy: -0.5)))
    }

    func testScrWithValidSidIsInjected() {
        let d = Data(#"{"t":"scr","dx":-2,"dy":7.5,"sid":"good"}"#.utf8)
        XCTAssertEqual(UdpGate.classify(d, isValidSid: ok), .inject("good", .scr(dx: -2, dy: 7.5)))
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
                       .inject("0123456789abcdef0123456789abcdef", .mv(dx: 1.5, dy: -0.5)))
    }

    private func packet(_ name: String) throws -> Data {
        let url = Fixtures.directory.appendingPathComponent(name + ".hex")
        let bytes = Array(try String(contentsOf: url, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines))
        return try Data(stride(from: 0, to: bytes.count, by: 2).map { i in
            try XCTUnwrap(UInt8(String(bytes[i...i+1]), radix: 16))
        })
    }

    func testPackedAndroidSamplesAndSessionValidation() throws {
        let sid = "0123456789abcdef0123456789abcdef"
        let move = try packet("packed_motion")
        let scroll = try packet("packed_scroll")
        XCTAssertEqual(UdpGate.classify(move, isValidSid: { $0 == sid }),
                       .inject(sid, .motion(Motion(epoch: 17, seq: 8097, x: -852.9608783721924, y: 86.50345697943, ms: 5150))))
        XCTAssertEqual(UdpGate.classify(scroll, isValidSid: { $0 == sid }), .inject(sid, .scr(dx: -2, dy: 7.5)))
        for packet in [move, scroll] {
            XCTAssertEqual(UdpGate.classify(packet, isValidSid: ok), .drop)
            for size in 0..<packet.count {
                XCTAssertEqual(UdpGate.classify(packet.prefix(size), isValidSid: { _ in true }), .drop)
            }
            for offset in [1, 2, 3, packet.count - 1] {
                var bad = packet
                if offset == packet.count - 1 {
                    for i in (packet.count - 4)..<packet.count { bad[i] = 255 }
                    if packet.count == 60 {
                        for i in 52..<56 { bad[i] = 255 }
                    }
                } else {
                    bad[offset] = 255
                }
                XCTAssertEqual(UdpGate.classify(bad, isValidSid: { _ in true }), .drop)
            }
        }
    }
}
