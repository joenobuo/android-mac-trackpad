import Foundation
import Network
import TrackpadCore

/// Listens on `port`/udp. Each remote endpoint gets its own NWConnection; datagrams are passed
/// through `UdpGate`, valid `mv`/`scr` messages go to `inject` (in arrival order per endpoint) and a
/// `ping` is answered with a `pong` datagram to the sender.
///
/// UDP "connections" never receive a FIN, so an idle one would otherwise never error and never
/// get cancelled — every reconnect/app-restart/NAT rebind would leak a retained `NWConnection`
/// plus its receive closure for the life of the app. Each connection therefore carries an idle
/// timer, reset on every datagram, that cancels it after 30s of silence.
final class UdpServer: @unchecked Sendable {
    private let port: UInt16
    private let isValidSid: @Sendable (String) -> Bool
    private let inject: @Sendable (String, Message) -> Void
    private var listener: NWListener?
    private let queue = DispatchQueue(label: "mactrackpad-udp", qos: .userInteractive)
    private let pong = (try? Message.pong.encode()) ?? Data()
    private let idleTimeout: TimeInterval = 30

    /// Live per-endpoint connections and their idle-reclaim timers, keyed by connection identity.
    /// Mutated only on `queue`.
    private var connections: [ObjectIdentifier: NWConnection] = [:]
    private var idleTimers: [ObjectIdentifier: DispatchWorkItem] = [:]

    init(port: UInt16, isValidSid: @escaping @Sendable (String) -> Bool, inject: @escaping @Sendable (String, Message) -> Void) {
        self.port = port
        self.isValidSid = isValidSid
        self.inject = inject
    }

    func start() {
        do {
            let l = try NWListener(using: .udp, on: NWEndpoint.Port(rawValue: port)!)
            l.newConnectionHandler = { [weak self] conn in
                guard let self else { return }
                self.queue.async {
                    self.connections[ObjectIdentifier(conn)] = conn
                    conn.start(queue: self.queue)
                    self.armIdleTimer(for: conn)
                    self.receive(on: conn)
                }
            }
            l.stateUpdateHandler = { st in
                if case .failed(let e) = st { NSLog("UdpServer: listener failed %@", "\(e)") }
            }
            l.start(queue: queue)
            listener = l
        } catch {
            NSLog("UdpServer: start failed %@", "\(error)")
        }
    }

    /// Cancels the listener and every live connection. Safe to call once when the app tears down.
    func stop() {
        queue.async { [self] in
            listener?.cancel()
            listener = nil
            for (key, item) in idleTimers { item.cancel(); idleTimers[key] = nil }
            for (_, conn) in connections { conn.cancel() }
            connections.removeAll()
        }
    }

    /// Resets the idle-reclaim timer for `conn`; must be called on `queue`.
    private func armIdleTimer(for conn: NWConnection) {
        let key = ObjectIdentifier(conn)
        idleTimers[key]?.cancel()
        let item = DispatchWorkItem { [weak self] in self?.reap(conn, key: key) }
        idleTimers[key] = item
        queue.asyncAfter(deadline: .now() + idleTimeout, execute: item)
    }

    /// Cancels an idle connection and drops its bookkeeping; must run on `queue`.
    private func reap(_ conn: NWConnection, key: ObjectIdentifier) {
        idleTimers.removeValue(forKey: key)
        connections.removeValue(forKey: key)
        conn.cancel()
    }

    /// Cancels a connection's timer and bookkeeping without cancelling the connection itself
    /// (already errored/closed); must run on `queue`.
    private func forget(_ conn: NWConnection) {
        let key = ObjectIdentifier(conn)
        idleTimers[key]?.cancel()
        idleTimers.removeValue(forKey: key)
        connections.removeValue(forKey: key)
    }

    private func receive(on conn: NWConnection) {
        conn.receiveMessage { [weak self] data, _, _, error in
            guard let self else { return }
            self.queue.async {
                // Once reaped/forgotten this connection's receive chain must not re-arm.
                guard self.connections[ObjectIdentifier(conn)] != nil else { return }
                if let data {
                    self.armIdleTimer(for: conn)
                    switch UdpGate.classify(data, isValidSid: self.isValidSid) {
                    case .inject(let sid, let m): self.inject(sid, m)
                    case .pong: conn.send(content: self.pong, completion: .contentProcessed { _ in })
                    case .drop: break
                    }
                }
                if error == nil {
                    self.receive(on: conn)
                } else {
                    self.forget(conn)
                    conn.cancel()
                }
            }
        }
    }
}
