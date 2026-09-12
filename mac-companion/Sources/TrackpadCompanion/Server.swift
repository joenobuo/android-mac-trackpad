import Foundation
import Network
import TrackpadCore

final class Server: @unchecked Sendable {
    static let port: UInt16 = 47800
    static let serviceType = "_mactrackpad._tcp"

    private let state: AppState
    private let injector: EventInjector
    private let store: PairingStore
    private let hostName: String
    private let macAddr: String
    private var listener: NWListener?
    private var sessions: [String: Session] = [:]
    private let lock = NSLock()

    @MainActor
    init(state: AppState) {
        self.state = state
        self.injector = EventInjector(accelerationEnabled: state.accelerationEnabled, textMode: state.textInjectionMode)
        self.store = state.pairingStore
        self.hostName = state.hostName
        self.macAddr = state.macAddr
    }

    @MainActor
    func start() {
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        let ws = NWProtocolWebSocket.Options()
        ws.autoReplyPing = true
        params.defaultProtocolStack.applicationProtocols.insert(ws, at: 0)
        do {
            let l = try NWListener(using: params, on: NWEndpoint.Port(rawValue: Self.port)!)
            let id = UserDefaults.standard.string(forKey: "serverId") ?? {
                let v = UUID().uuidString; UserDefaults.standard.set(v, forKey: "serverId"); return v
            }()
            l.service = NWListener.Service(name: hostName, type: Self.serviceType,
                                           txtRecord: NWTXTRecord(["v": "1", "id": id]))
            l.stateUpdateHandler = { [weak self] st in
                Task { @MainActor in
                    switch st {
                    case .ready: self?.state.status = "待受中 (ポート \(Self.port))"
                    case .failed(let e): self?.state.status = "エラー: \(e)"
                    default: break
                    }
                }
            }
            l.newConnectionHandler = { [weak self] conn in
                guard let self else { return }
                let session = Session(connection: conn, store: self.store, injector: self.injector,
                                      state: self.state, hostName: self.hostName, macAddr: self.macAddr,
                                      onClose: { [weak self] id in self?.remove(id: id) },
                                      hasOtherAuthenticated: { [weak self] id in
                                          ((await self?.otherAuthenticatedSessions(excluding: id)) ?? 0) > 0
                                      })
                self.lock.withLock { self.sessions[session.id] = session }
                Task { await session.start() }
            }
            l.start(queue: .global(qos: .userInteractive))
            listener = l
        } catch {
            state.status = "起動失敗: \(error)"
        }
    }

    /// Revoke every live session authenticated as `deviceId` (called after an unpair).
    func closeSessions(deviceId: String) async {
        let snapshot = lock.withLock { Array(sessions.values) }
        for session in snapshot {
            if await session.authDeviceId == deviceId { await session.revoke() }
        }
    }

    /// Count of live sessions (other than `id`) that are authenticated, so a closing session
    /// can tell whether it still owns the shared UI/injector state.
    func otherAuthenticatedSessions(excluding id: String) async -> Int {
        let snapshot = lock.withLock { Array(sessions.values) }
        var count = 0
        for session in snapshot where session.id != id {
            if await session.authDeviceId != nil { count += 1 }
        }
        return count
    }

    /// Called by a `Session` when it closes, so finished sessions do not accumulate.
    func remove(id: String) { lock.withLock { _ = sessions.removeValue(forKey: id) } }

    @MainActor
    func setAcceleration(_ on: Bool) { injector.setAcceleration(on) }

    @MainActor
    func setTextInjectionMode(_ m: TextInjectionMode) { injector.setTextInjectionMode(m) }
}
