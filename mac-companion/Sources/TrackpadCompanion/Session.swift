import Foundation
import Network
import TrackpadCore

actor Session {
    let id = UUID().uuidString
    let udpSid = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
    private let connection: NWConnection
    private var machine: SessionStateMachine
    private let store: PairingStore
    private let injector: EventInjector
    private let state: AppState
    private let onClose: @Sendable (String) -> Void
    /// Whether another live session is still authenticated; consulted on close so this session's
    /// teardown never clobbers the shared UI/injector state that a still-live session owns.
    private let hasOtherAuthenticated: @Sendable (String) async -> Bool
    /// Notified once this session authenticates, so the server can register `udpSid` for the
    /// UDP fast path (sessionId, udpSid).
    private let onAuthenticated: @Sendable (String, String) -> Void
    private var pingTask: Task<Void, Never>?
    private var missedPongs = 0
    private var closed = false

    /// Ownership of the shared UI/injector state: `close()` only clears it when this session was
    /// the one that published it and no other session is still authenticated (see `hasOtherAuthenticated`).
    private var publishedPin = false
    private var publishedName = false
    private var authenticated = false
    /// Device this session authenticated as; used to revoke the live session on unpair.
    private(set) var authDeviceId: String?

    /// Sends still in flight; the connection is only cancelled once they drain, so a final
    /// `err` frame is not aborted by `connection.cancel()`.
    private var pendingSends = 0
    private var cancelWhenDrained = false

    init(connection: NWConnection, store: PairingStore, injector: EventInjector, state: AppState,
         hostName: String, macAddr: String, bleId: String? = nil, onClose: @escaping @Sendable (String) -> Void,
         hasOtherAuthenticated: @escaping @Sendable (String) async -> Bool = { _ in false },
         onAuthenticated: @escaping @Sendable (String, String) -> Void = { _, _ in }) {
        self.connection = connection
        self.store = store
        self.injector = injector
        self.state = state
        self.onClose = onClose
        self.hasOtherAuthenticated = hasOtherAuthenticated
        self.onAuthenticated = onAuthenticated
        self.machine = SessionStateMachine(hostName: hostName, macAddr: macAddr, udpSid: udpSid, bleId: bleId)
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] st in
            guard let self else { return }
            switch st {
            case .ready: Task { await self.receiveLoop(); await self.startPing() }
            case .failed, .cancelled: Task { await self.close() }
            default: break
            }
        }
        connection.start(queue: .global(qos: .userInteractive))
    }

    private func startPing() {
        pingTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(5))
                // `try?` swallows cancellation, so re-check before ticking.
                if Task.isCancelled { return }
                guard let self, await !self.isClosed else { return }
                await self.tickPing()
            }
        }
    }

    private func tickPing() {
        // Spec: 2 missed pongs close the connection. `missedPongs` is incremented before each
        // ping is sent and reset by any `pong`, so the counter leads the misses by one: tick 1
        // sends the first ping (0 missed so far), tick 2 sends with 1 ping unanswered, and tick 3
        // sees the counter at 3 with 2 pings unanswered — that is where we close.
        missedPongs += 1
        if missedPongs > 2 { close(); return }
        send(.ping)
    }

    private func receiveLoop() {
        connection.receiveMessage { [weak self] data, context, isComplete, error in
            guard let self else { return }
            let isClose = (context?.protocolMetadata(definition: NWProtocolWebSocket.definition)
                as? NWProtocolWebSocket.Metadata)?.opcode == .close
            let peerFinished = isClose || (isComplete && data == nil)
            Task {
                if let data, let msg = try? Message.decode(data) { await self.handle(.received(msg)) }
                if error != nil || peerFinished { await self.close(); return }
                if await !self.isClosed { await self.receiveLoop() }
            }
        }
    }

    private var isClosed: Bool { closed }

    private func send(_ msg: Message) {
        guard let data = try? msg.encode() else { return }
        let meta = NWProtocolWebSocket.Metadata(opcode: .text)
        let ctx = NWConnection.ContentContext(identifier: "text", metadata: [meta])
        pendingSends += 1
        connection.send(content: data, contentContext: ctx, isComplete: true,
                        completion: .contentProcessed { [weak self] _ in
            Task { await self?.sendCompleted() }
        })
    }

    private func sendCompleted() {
        pendingSends = max(pendingSends - 1, 0)
        if cancelWhenDrained, pendingSends == 0 {
            cancelWhenDrained = false
            connection.cancel()
        }
    }

    private func handle(_ input: SessionInput) async {
        if case .received(.pong) = input { missedPongs = 0 }
        let effects = machine.handle(input)
        for e in effects { await run(e) }
    }

    private func run(_ effect: SessionEffect) async {
        switch effect {
        case .send(let m): send(m)
        case .close: close()
        case .inject(let m): await injector.handle(m)
        case .beginPairing:
            do {
                let pin = try await store.beginPairing(sessionId: id)
                publishedPin = true
                await MainActor.run { state.pin = pin; state.status = "ペアリング待ち" }
                await handle(.pairingStarted)
            } catch {
                await handle(.pairingBusy)
            }
        case .verifyPin(let pin):
            guard case .pairing(let deviceId, let name) = machine.state else { return }
            do {
                let token = try await store.verifyPin(pin, sessionId: id, deviceId: deviceId, name: name)
                publishedPin = false
                publishedName = true
                authenticated = true
                authDeviceId = deviceId
                onAuthenticated(id, udpSid)
                await MainActor.run { state.pin = nil; state.connectedDeviceName = name; state.status = "接続中" }
                await state.refreshDevices()
                await handle(.pinAccepted(token: token))
            } catch let e as PairingError {
                await handle(.pinRejected(e))
            } catch {
                await handle(.pinRejected(.pinExpired))
            }
        case .authenticate(let deviceId, let token):
            let ok = await store.authenticate(deviceId: deviceId, token: token)
            if ok {
                let name = await store.devices().first { $0.deviceId == deviceId }?.name ?? deviceId
                publishedName = true
                authenticated = true
                authDeviceId = deviceId
                onAuthenticated(id, udpSid)
                await MainActor.run { state.connectedDeviceName = name; state.status = "接続中" }
            }
            await handle(ok ? .authSucceeded : .authFailed)
        }
    }

    /// Tell the peer its pairing is gone, then drop the connection.
    func revoke() {
        guard !closed else { return }
        send(.err(code: "badToken", msg: "device unpaired"))
        close()
    }

    func close() {
        guard !closed else { return }
        closed = true
        pingTask?.cancel()
        if pendingSends > 0 { cancelWhenDrained = true } else { connection.cancel() }
        let hadPin = publishedPin
        let hadName = publishedName
        let wasAuthenticated = authenticated
        publishedPin = false
        publishedName = false
        onClose(id)
        Task {
            await store.cancelPairing(sessionId: id)
            // Held modifiers are per-device state, so release them unconditionally on close —
            // never leave another device's `mod` hold stuck because this session's peer is
            // still authenticated.
            if wasAuthenticated { await injector.releaseHeldModifiers() }
            // If another session is still authenticated, it owns the rest of the shared
            // UI/injector state — leave that alone rather than clobbering it.
            if wasAuthenticated, await hasOtherAuthenticated(id) { return }
            if wasAuthenticated { await injector.releaseAll() }
            guard hadPin || hadName else { return }
            await MainActor.run {
                if hadPin { state.pin = nil }
                if hadName { state.connectedDeviceName = nil }
                state.status = "待受中 (ポート \(Server.port))"
            }
        }
    }
}
