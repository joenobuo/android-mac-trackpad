import Foundation
import Network
import TrackpadCore

/// Listens on `port`/udp. Each remote endpoint gets its own NWConnection; datagrams are passed
/// through `UdpGate`, valid `mv` messages go to `inject` (in arrival order per endpoint) and a
/// `ping` is answered with a `pong` datagram to the sender.
final class UdpServer: @unchecked Sendable {
    private let port: UInt16
    private let isValidSid: @Sendable (String) -> Bool
    private let inject: @Sendable (Message) -> Void
    private var listener: NWListener?
    private let queue = DispatchQueue(label: "mactrackpad-udp", qos: .userInteractive)
    private let pong = (try? Message.pong.encode()) ?? Data()

    init(port: UInt16, isValidSid: @escaping @Sendable (String) -> Bool, inject: @escaping @Sendable (Message) -> Void) {
        self.port = port
        self.isValidSid = isValidSid
        self.inject = inject
    }

    func start() {
        do {
            let l = try NWListener(using: .udp, on: NWEndpoint.Port(rawValue: port)!)
            l.newConnectionHandler = { [weak self] conn in
                guard let self else { return }
                conn.start(queue: self.queue)
                self.receive(on: conn)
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

    private func receive(on conn: NWConnection) {
        conn.receiveMessage { [weak self] data, _, _, error in
            guard let self else { return }
            if let data {
                switch UdpGate.classify(data, isValidSid: self.isValidSid) {
                case .inject(let m): self.inject(m)
                case .pong: conn.send(content: self.pong, completion: .contentProcessed { _ in })
                case .drop: break
                }
            }
            if error == nil { self.receive(on: conn) } else { conn.cancel() }
        }
    }
}
