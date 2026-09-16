import XCTest
@testable import TrackpadCore

final class MessageTests: XCTestCase {
    func testDecodesEveryFixtureAndRoundTrips() throws {
        let names = try Fixtures.allNames()
        XCTAssertEqual(names.count, 21)
        for name in names {
            let data = try Fixtures.load(name)
            let msg = try Message.decode(data)
            let again = try Message.decode(try msg.encode())
            XCTAssertEqual(msg, again, name)
        }
    }

    func testHelloWithoutToken() throws {
        let msg = try Message.decode(try Fixtures.load("hello_no_token"))
        XCTAssertEqual(msg, .hello(v: 1, deviceId: "dev-123", name: "Pixel 8", token: nil))
    }

    func testMoveAndClick() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("mv")), .mv(dx: 3.5, dy: -2))
        XCTAssertEqual(try Message.decode(try Fixtures.load("click")), .click(button: .right, count: 2))
        XCTAssertEqual(try Message.decode(try Fixtures.load("btn")), .btn(button: .left, state: .down))
    }

    func testEncodeUsesTypeKey() throws {
        let data = try Message.pong.encode()
        let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        XCTAssertEqual(obj?["t"] as? String, "pong")
        XCTAssertEqual(obj?.count, 1)
    }

    func testUnknownTypeThrows() {
        XCTAssertThrowsError(try Message.decode(Data(#"{"t":"nope"}"#.utf8)))
    }

    func testReadyCarriesOptionalUdpSid() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("ready")),
                       .ready(hostName: "Mac Studio", udpSid: "0123456789abcdef0123456789abcdef", bleId: nil))
        let bare = try Message.decode(Data(#"{"t":"ready","hostName":"X"}"#.utf8))
        XCTAssertEqual(bare, .ready(hostName: "X", udpSid: nil, bleId: nil))
        let obj = try JSONSerialization.jsonObject(with: try bare.encode()) as? [String: Any]
        XCTAssertNil(obj?["udpSid"])
        XCTAssertEqual(try Message.decode(try Fixtures.load("ready_ble")),
                       .ready(hostName: "Mac Studio", udpSid: "0123456789abcdef0123456789abcdef", bleId: "a1b2c3d4"))
        let withBle = try Message.decode(Data(#"{"t":"ready","hostName":"X","bleId":"deadbeef"}"#.utf8))
        XCTAssertEqual(withBle, .ready(hostName: "X", udpSid: nil, bleId: "deadbeef"))
        let round = try JSONSerialization.jsonObject(with: try withBle.encode()) as? [String: Any]
        XCTAssertEqual(round?["bleId"] as? String, "deadbeef")
        XCTAssertNil(round?["udpSid"])
    }

    func testUdpMvFixtureDecodesIgnoringSid() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("udp_mv")), .mv(dx: 1.5, dy: -0.5))
    }

    func testModDecodes() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("mod_down")), .mod(m: "cmd", state: .down))
        XCTAssertEqual(try Message.decode(try Fixtures.load("mod_up")), .mod(m: "shift", state: .up))
    }
}
