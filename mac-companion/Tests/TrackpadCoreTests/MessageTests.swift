import XCTest
@testable import TrackpadCore

final class MessageTests: XCTestCase {
    func testDecodesEveryFixtureAndRoundTrips() throws {
        let names = try Fixtures.allNames()
        XCTAssertEqual(names.count, 17)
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
}
