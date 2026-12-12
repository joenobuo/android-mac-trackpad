import XCTest
@testable import TrackpadCore

final class SessionInputsTests: XCTestCase {
    func testNewPairingAdvertisesFastPaths() throws {
        var machine = SessionStateMachine(hostName: "Mac", macAddr: "aa:bb", udpSid: "abc", bleId: "12345678")
        _ = machine.handle(.received(.hello(v: 1, deviceId: "phone", name: "Phone", token: nil)))
        _ = machine.handle(.pairingStarted)
        _ = machine.handle(.received(.pair(pin: "123456")))
        let paired = try Message.decode(Fixtures.load("paired_fast"))
        XCTAssertEqual(machine.handle(.pinAccepted(token: "tok")), [.send(paired)])
        let down = try Message.decode(Fixtures.load("motion_down"))
        XCTAssertEqual(machine.handle(.received(down)), [.inject(down)])
    }

    func testProbeOnlyWakesAndReceivesNoFastPath() throws {
        var machine = SessionStateMachine(hostName: "Mac", macAddr: "aa:bb", udpSid: "abc", bleId: "12345678")
        let hello = try Message.decode(Fixtures.load("hello_probe"))
        XCTAssertEqual(machine.handle(.received(hello)), [.authenticate(deviceId: "phone", token: "tok")])
        XCTAssertTrue(machine.wakeProbe)
        XCTAssertEqual(machine.handle(.received(.wakeDisplay)), [])
        XCTAssertEqual(machine.handle(.authSucceeded), [.send(.ready(hostName: "Mac", udpSid: nil, bleId: nil))])
        XCTAssertEqual(machine.handle(.received(.wakeDisplay)), [.inject(.wakeDisplay)])
        XCTAssertEqual(machine.handle(.received(.mod(m: "cmd", state: .down))), [])
        XCTAssertEqual(machine.handle(.received(.mv(dx: 1, dy: 0))), [])
    }

    func testDatagramCannotOperateButtons() throws {
        let data = try Fixtures.load("motion")
        XCTAssertEqual(UdpGate.classify(data, isValidSid: { $0 == "abc" }),
                       .inject("abc", .motion(Motion(epoch: 0, seq: 1, x: 2.5, y: -1))))
        XCTAssertEqual(UdpGate.classify(data, isValidSid: { _ in false }), .drop)
        for extra in [#""b":"l","s":"d""#, #""b":"r","n":1"#] {
            let data = Data("{\"t\":\"motion\",\"sid\":\"abc\",\"epoch\":0,\"seq\":1,\"x\":1,\"y\":0,\(extra)}".utf8)
            XCTAssertNoThrow(try Message.decode(data))
            XCTAssertEqual(UdpGate.classify(data, isValidSid: { _ in true }), .drop)
        }
    }

    func testOvertakingDragWaitsForDownAndFlushesBeforeUp() throws {
        var inputs = SessionInputs()
        let before = try Message.decode(Fixtures.load("motion"))
        let down = try Message.decode(Fixtures.load("motion_down"))
        let drag = Message.motion(Motion(epoch: 1, seq: 2, x: 6, y: 0))
        let up = Message.motion(Motion(epoch: 1, seq: 3, x: 7, y: 0, b: .left, s: .up))
        XCTAssertEqual(inputs.receive(before, from: "a"), [.mv(dx: 2.5, dy: -1)])
        XCTAssertEqual(inputs.receive(drag, from: "a"), [])
        XCTAssertEqual(inputs.receive(down, from: "a"),
                       [.mv(dx: 1, dy: 0), .btn(button: .left, state: .down), .mv(dx: 6, dy: 0)])
        XCTAssertEqual(inputs.receive(before, from: "a"), [])
        XCTAssertEqual(inputs.receive(up, from: "a"), [.mv(dx: 1, dy: 0), .btn(button: .left, state: .up)])
        XCTAssertEqual(inputs.receive(drag, from: "a"), [])
        XCTAssertEqual(inputs.receive(up, from: "a"), [])
    }

    func testLostMoveIsRecoveredOnceAndSessionsAreIndependent() {
        var inputs = SessionInputs()
        let move = Message.motion(Motion(epoch: 0, seq: 2, x: 2, y: 0))
        let click = Message.motion(Motion(epoch: 0, seq: 4, x: 8, y: 0, b: .right, n: 1))
        XCTAssertEqual(inputs.receive(move, from: "a"), [.mv(dx: 2, dy: 0)])
        XCTAssertEqual(inputs.receive(.motion(Motion(epoch: 0, seq: 1, x: 1, y: 0)), from: "a"), [])
        XCTAssertEqual(inputs.receive(click, from: "a"), [.mv(dx: 6, dy: 0), .click(button: .right, count: 1)])
        XCTAssertEqual(inputs.receive(move, from: "b"), [.mv(dx: 2, dy: 0)])
        XCTAssertEqual(inputs.close("a"), [])
        XCTAssertEqual(inputs.receive(move, from: "a"), [.mv(dx: 2, dy: 0)])
    }

    func testClosingProbeOrOtherOwnerPreservesHolds() {
        var inputs = SessionInputs()
        let cmd = Message.mod(m: "cmd", state: .down)
        let left = Message.btn(button: .left, state: .down)
        XCTAssertEqual(inputs.receive(cmd, from: "a"), [cmd])
        XCTAssertEqual(inputs.receive(left, from: "a"), [left])
        XCTAssertEqual(inputs.receive(cmd, from: "b"), [])
        XCTAssertEqual(inputs.receive(.wakeDisplay, from: "probe"), [.wakeDisplay])
        XCTAssertEqual(inputs.close("probe"), [])
        XCTAssertEqual(inputs.close("a"), [.btn(button: .left, state: .up)])
        XCTAssertEqual(inputs.close("b"), [.mod(m: "cmd", state: .up)])
        XCTAssertEqual(inputs.close("b"), [])
    }

    func testMirroredSamplesDeduplicateAndUseTouchTimeAcrossLoss() {
        var inputs = SessionInputs()
        func move(_ seq: Int64, _ ms: Int64, _ x: Double) -> Message {
            .motion(Motion(epoch: 0, seq: seq, x: x, y: 0, ms: ms))
        }
        let first = move(1, 100, 1)
        let third = move(3, 108, 5)
        XCTAssertEqual(inputs.receive(first, from: "a"), [.mv(dx: 1, dy: 0)])
        XCTAssertEqual(inputs.receive(first, from: "a"), [])
        XCTAssertEqual(inputs.receive(third, from: "a"), [.mv(dx: 4, dy: 0, intervalMs: 8)])
        XCTAssertEqual(inputs.receive(move(2, 104, 3), from: "a"), [])
        XCTAssertEqual(inputs.receive(third, from: "a"), [])
        XCTAssertEqual(inputs.receive(move(4, 112, 7), from: "a"), [.mv(dx: 2, dy: 0, intervalMs: 4)])
    }
}
