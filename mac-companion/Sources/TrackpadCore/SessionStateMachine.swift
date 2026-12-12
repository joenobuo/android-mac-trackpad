import Foundation

public enum SessionState: Equatable, Sendable {
    case awaitingHello
    case pairing(deviceId: String, name: String)
    case authenticated(deviceId: String)
    case closed
}

public enum SessionInput: Equatable, Sendable {
    case received(Message)
    case pairingStarted
    case pairingBusy
    case pinAccepted(token: String)
    case pinRejected(PairingError)
    case authSucceeded
    case authFailed
}

public enum SessionEffect: Equatable, Sendable {
    case send(Message)
    case beginPairing
    case verifyPin(String)
    case authenticate(deviceId: String, token: String)
    case inject(Message)
    case close
}

public struct SessionStateMachine: Sendable {
    public static let protocolVersion = 1
    public private(set) var state: SessionState = .awaitingHello
    private let hostName: String
    private let macAddr: String
    private let udpSid: String?
    private let bleId: String?
    private var pendingAuth = false
    public private(set) var wakeProbe = false

    public init(hostName: String, macAddr: String, udpSid: String? = nil, bleId: String? = nil) {
        self.hostName = hostName
        self.macAddr = macAddr
        self.udpSid = udpSid
        self.bleId = bleId
    }

    private mutating func fail(_ code: String, _ msg: String) -> [SessionEffect] {
        state = .closed
        return [.send(.err(code: code, msg: msg)), .close]
    }

    public mutating func handle(_ input: SessionInput) -> [SessionEffect] {
        if case .received(.ping) = input { return [.send(.pong)] }
        if case .received(.pong) = input { return [] }
        if state == .closed { return [] }

        switch (state, input) {
        case (.awaitingHello, .received(.hello(let v, let deviceId, let name, let token, let probe))):
            guard v == Self.protocolVersion else { return fail("badVersion", "unsupported protocol version \(v)") }
            if let token {
                wakeProbe = probe
                state = .authenticated(deviceId: deviceId) // provisional until authSucceeded
                pendingAuth = true
                return [.authenticate(deviceId: deviceId, token: token)]
            }
            state = .pairing(deviceId: deviceId, name: name)
            return [.beginPairing]
        case (.awaitingHello, .received):
            return fail("protocol", "expected hello")

        case (.pairing, .pairingStarted):
            return [.send(.pairPin)]
        case (.pairing, .pairingBusy):
            return fail("busy", "another device is pairing")
        case (.pairing, .received(.pair(let pin))):
            return [.verifyPin(pin)]
        case (.pairing(let deviceId, _), .pinAccepted(let token)):
            state = .authenticated(deviceId: deviceId)
            return [.send(.paired(token: token, macAddr: macAddr, hostName: hostName, udpSid: udpSid, bleId: bleId, ordered: true, packed: true))]
        case (.pairing, .pinRejected(.badPin)):
            return [.send(.err(code: "badPin", msg: "wrong pin"))]
        case (.pairing, .pinRejected(.pinExpired)):
            return fail("pinExpired", "pin expired")
        case (.pairing, .pinRejected(.busy)):
            return fail("busy", "another device is pairing")

        case (.authenticated, .authSucceeded):
            pendingAuth = false
            if wakeProbe { return [.send(.ready(hostName: hostName, udpSid: nil, bleId: nil))] }
            return [.send(.ready(hostName: hostName, udpSid: udpSid, bleId: bleId, ordered: true, packed: true))]
        case (.authenticated, .authFailed):
            return fail("badToken", "unknown device or token")
        case (.authenticated, .received(let msg)) where !pendingAuth:
            if wakeProbe && msg != .wakeDisplay { return [] }
            switch msg {
            case .motion, .mv, .btn, .click, .scr, .zoom, .txt, .key, .mod, .wakeDisplay: return [.inject(msg)]
            default: return []
            }
        default:
            return []
        }
    }
}
