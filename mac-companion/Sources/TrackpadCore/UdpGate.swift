import Foundation

/// Authenticates and classifies one UDP datagram. Pure: the caller supplies the sid check.
public enum UdpGate {
    public enum Verdict: Equatable, Sendable {
        case inject(Message)
        case pong
        case drop
    }

    public static func classify(_ data: Data, isValidSid: (String) -> Bool) -> Verdict {
        guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let sid = obj["sid"] as? String, isValidSid(sid),
              let msg = try? Message.decode(data) else { return .drop }
        switch msg {
        case .ping: return .pong
        case .mv, .scr: return .inject(msg)
        default: return .drop
        }
    }
}
