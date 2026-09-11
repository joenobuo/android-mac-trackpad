import Foundation
import Network
import TrackpadCore

actor Session {
    let id = UUID().uuidString
    private let connection: NWConnection
    private var machine: SessionStateMachine
    private let store: PairingStore
    private let injector: EventInjector
    private let state: AppState
    private var pingTask: Task<Void, Never>?
    private var missedPongs = 0
    private var closed = false

    init(connection: NWConnection, store: PairingStore, injector: EventInjector, state: AppState, hostName: String, macAddr: String) {
        self.connection = connection
        self.store = store
        self.injector = injector
        self.state = state
        self.machine = SessionStateMachine(hostName: hostName, macAddr: macAddr)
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
                guard let self else { return }
                await self.tickPing()
            }
        }
    }

    private func tickPing() {
        missedPongs += 1
        if missedPongs > 2 { close(); return }
        send(.ping)
    }

    private func receiveLoop() {
        connection.receiveMessage { [weak self] data, _, _, error in
            guard let self else { return }
            Task {
                if let data, let msg = try? Message.decode(data) { await self.handle(.received(msg)) }
                if error == nil, await !self.isClosed { await self.receiveLoop() }
            }
        }
    }

    private var isClosed: Bool { closed }

    private func send(_ msg: Message) {
        guard let data = try? msg.encode() else { return }
        let meta = NWProtocolWebSocket.Metadata(opcode: .text)
        let ctx = NWConnection.ContentContext(identifier: "text", metadata: [meta])
        connection.send(content: data, contentContext: ctx, isComplete: true, completion: .contentProcessed { _ in })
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
                await MainActor.run { state.pin = pin; state.status = "ペアリング待ち" }
                await handle(.pairingStarted)
            } catch {
                await handle(.pairingBusy)
            }
        case .verifyPin(let pin):
            guard case .pairing(let deviceId, let name) = machine.state else { return }
            do {
                let token = try await store.verifyPin(pin, sessionId: id, deviceId: deviceId, name: name)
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
                await MainActor.run { state.connectedDeviceName = name; state.status = "接続中" }
            }
            await handle(ok ? .authSucceeded : .authFailed)
        }
    }

    func close() {
        guard !closed else { return }
        closed = true
        pingTask?.cancel()
        connection.cancel()
        Task {
            await store.cancelPairing(sessionId: id)
            await injector.releaseAll()
            await MainActor.run {
                state.pin = nil
                state.connectedDeviceName = nil
                state.status = "待受中 (ポート \(Server.port))"
            }
        }
    }
}
