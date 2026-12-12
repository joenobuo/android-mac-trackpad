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
    private var activeSids: [String: String] = [:]      // sessionId → udpSid, under `lock`
    private var udp: UdpServer?
    /// Ordered UDP `mv` injection pipe: datagrams are authenticated by udpSid on the UDP queue
    /// and fed through this stream to a single MainActor consumer, so they never interleave out
    /// of arrival order.
    private let udpPipe = AsyncStream<(String, Message)>.makeStream(bufferingPolicy: .bufferingNewest(64))
    /// Per-launch identity the phone uses to pick our BLE advertisement out of the neighbourhood.
    let bleId: String = String((0..<8).map { _ in "0123456789abcdef".randomElement()! })
    private var ble: BleServer?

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
        guard listener == nil else { return }
        // Nagle off: `mv` frames are tiny and latency-bound; coalescing them on the Mac side only
        // adds delay when the phone is already on the slow WebSocket path.
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let params = NWParameters(tls: nil, tcp: tcp)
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
                                      bleId: self.bleId,
                                      onClose: { [weak self] id in self?.remove(id: id) },
                                      hasOtherAuthenticated: { [weak self] id in
                                          ((await self?.otherAuthenticatedSessions(excluding: id)) ?? 0) > 0
                                      },
                                      onAuthenticated: { [weak self] id, sid in self?.registerSid(id, sid) })
                self.lock.withLock { self.sessions[session.id] = session }
                Task { await session.start() }
            }
            l.start(queue: .global(qos: .userInteractive))
            listener = l

            // UDP fast path for `mv`/`scr`: datagrams are authenticated by udpSid and injected in order
            // through a single MainActor consumer so they never interleave out of sequence.
            let injector = self.injector
            let stream = udpPipe.stream
            Task { @MainActor [weak self] in
                for await (sid, m) in stream {
                    guard self?.isValidSid(sid) == true else { continue }
                    await injector.handle(m, from: sid)
                }
            }
            let u = UdpServer(port: Self.port,
                              isValidSid: { [weak self] in self?.isValidSid($0) ?? false },
                              inject: { [weak self] sid, m in self?.udpPipe.continuation.yield((sid, m)) })
            u.start()
            udp = u

            // BLE fast path: same datagrams, same sid check, same ordered injection pipe.
            let b = BleServer(localName: "MT-\(bleId)",
                              bleId: bleId,
                              isValidSid: { [weak self] in self?.isValidSid($0) ?? false },
                              inject: { [weak self] sid, m in self?.udpPipe.continuation.yield((sid, m)) })
            b.start()
            ble = b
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
            if await session.authenticated { count += 1 }
        }
        return count
    }

    /// Called by a `Session` when it closes, so finished sessions do not accumulate.
    func remove(id: String) {
        lock.withLock {
            _ = sessions.removeValue(forKey: id)
            _ = activeSids.removeValue(forKey: id)
        }
    }

    /// Whether `sid` is a currently-registered udpSid for some live, authenticated session.
    func isValidSid(_ sid: String) -> Bool { lock.withLock { activeSids.values.contains(sid) } }

    /// Registers `sid` as the UDP identity for session `id` once it authenticates.
    private func registerSid(_ id: String, _ sid: String) { lock.withLock { activeSids[id] = sid } }

    @MainActor
    func refreshScreens() { injector.refreshScreens() }

    @MainActor
    func setAcceleration(_ on: Bool) { injector.setAcceleration(on) }

    @MainActor
    func setTextInjectionMode(_ m: TextInjectionMode) { injector.setTextInjectionMode(m) }

    /// Release everything physically held on the Mac (modifiers from `mod`, mouse buttons).
    /// Called synchronously from `applicationWillTerminate` so nothing stays stuck after quit.
    @MainActor
    func releaseInjector() { injector.releaseAll() }
}
