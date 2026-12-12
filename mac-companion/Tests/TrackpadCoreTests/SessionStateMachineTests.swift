import XCTest
@testable import TrackpadCore

final class SessionStateMachineTests: XCTestCase {
    func make() -> SessionStateMachine { SessionStateMachine(hostName: "Mac Studio", macAddr: "aa:bb") }

    func testHelloWithoutTokenStartsPairing() {
        var sm = make()
        let e = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        XCTAssertEqual(e, [.beginPairing])
        XCTAssertEqual(sm.state, .pairing(deviceId: "d", name: "n"))
        XCTAssertEqual(sm.handle(.pairingStarted), [.send(.pairPin)])
        XCTAssertEqual(sm.handle(.received(.pair(pin: "123456"))), [.verifyPin("123456")])
        XCTAssertEqual(sm.handle(.pinAccepted(token: "tok")),
                       [.send(.paired(token: "tok", macAddr: "aa:bb", hostName: "Mac Studio", ordered: true, packed: true))])
        XCTAssertEqual(sm.state, .authenticated(deviceId: "d"))
    }

    func testPairingBusyCloses() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        XCTAssertEqual(sm.handle(.pairingBusy), [.send(.err(code: "busy", msg: "another device is pairing")), .close])
        XCTAssertEqual(sm.state, .closed)
    }

    func testBadPinStaysInPairingButExpiredCloses() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        _ = sm.handle(.pairingStarted)
        XCTAssertEqual(sm.handle(.pinRejected(.badPin)), [.send(.err(code: "badPin", msg: "wrong pin"))])
        XCTAssertEqual(sm.state, .pairing(deviceId: "d", name: "n"))
        XCTAssertEqual(sm.handle(.pinRejected(.pinExpired)), [.send(.err(code: "pinExpired", msg: "pin expired")), .close])
        XCTAssertEqual(sm.state, .closed)
    }

    func testHelloWithTokenAuthenticates() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "tok"))),
                       [.authenticate(deviceId: "d", token: "tok")])
        XCTAssertEqual(sm.handle(.authSucceeded), [.send(.ready(hostName: "Mac Studio", udpSid: nil, bleId: nil, ordered: true, packed: true))])
        XCTAssertEqual(sm.state, .authenticated(deviceId: "d"))
    }

    func testReadyCarriesUdpSidWhenConfigured() {
        var sm = SessionStateMachine(hostName: "Mac Studio", macAddr: "aa:bb:cc:dd:ee:ff", udpSid: "sid1")
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "t")))
        XCTAssertEqual(sm.handle(.authSucceeded), [.send(.ready(hostName: "Mac Studio", udpSid: "sid1", bleId: nil, ordered: true, packed: true))])

        var withBle = SessionStateMachine(hostName: "Mac Studio", macAddr: "aa:bb:cc:dd:ee:ff", udpSid: "sid1", bleId: "a1b2c3d4")
        _ = withBle.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "t")))
        XCTAssertEqual(withBle.handle(.authSucceeded), [.send(.ready(hostName: "Mac Studio", udpSid: "sid1", bleId: "a1b2c3d4", ordered: true, packed: true))])
    }

    func testBadTokenCloses() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "tok")))
        XCTAssertEqual(sm.handle(.authFailed), [.send(.err(code: "badToken", msg: "unknown device or token")), .close])
    }

    func testWrongVersionCloses() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.hello(v: 2, deviceId: "d", name: "n", token: nil))),
                       [.send(.err(code: "badVersion", msg: "unsupported protocol version 2")), .close])
    }

    func testInputBeforeHelloIsProtocolError() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.mv(dx: 1, dy: 1))),
                       [.send(.err(code: "protocol", msg: "expected hello")), .close])
    }

    func testAuthenticatedForwardsInputEvents() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "tok")))
        _ = sm.handle(.authSucceeded)
        XCTAssertEqual(sm.handle(.received(.mv(dx: 1, dy: 2))), [.inject(.mv(dx: 1, dy: 2))])
        XCTAssertEqual(sm.handle(.received(.click(button: .left, count: 1))), [.inject(.click(button: .left, count: 1))])
        XCTAssertEqual(sm.handle(.received(.mod(m: "cmd", state: .down))), [.inject(.mod(m: "cmd", state: .down))])
        XCTAssertEqual(sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil))), [], "duplicate hello ignored")
    }

    func testPingAnsweredInAnyState() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.ping)), [.send(.pong)])
        XCTAssertEqual(sm.handle(.received(.pong)), [])
    }

    func testEventsDroppedWhenNotAuthenticated() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        XCTAssertEqual(sm.handle(.received(.mv(dx: 1, dy: 1))), [])
    }
}
