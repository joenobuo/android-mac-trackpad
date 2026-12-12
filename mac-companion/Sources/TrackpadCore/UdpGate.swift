import Foundation

/// Authenticates and classifies one UDP datagram. Pure: the caller supplies the sid check.
public enum UdpGate {
    public enum Verdict: Equatable, Sendable {
        case inject(String, Message)
        case pong
        case drop
    }

    public static func classify(_ data: Data, isValidSid: (String) -> Bool) -> Verdict {
        if data.first == 0x4d { return packed(data, isValidSid: isValidSid) }
        guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let sid = obj["sid"] as? String, isValidSid(sid),
              let msg = try? Message.decode(data) else { return .drop }
        switch msg {
        case .ping: return .pong
        case .mv, .scr: return .inject(sid, msg)
        case .motion(let m) where m.isMove: return .inject(sid, msg)
        default: return .drop
        }
    }

    private static let hex = Array("0123456789abcdef".utf8)

    /// MT v1 has two fixed lengths. Validate framing before any unaligned loads.
    private static func packed(_ data: Data, isValidSid: (String) -> Bool) -> Verdict {
        guard data.count == 60 || data.count == 28 else { return .drop }
        return data.withUnsafeBytes { (buf: UnsafeRawBufferPointer) -> Verdict in
            guard buf[1] == 0x54, buf[2] == 1,
                  (buf[3] == 1 && buf.count == 60) || (buf[3] == 2 && buf.count == 28) else { return .drop }
            let sid = String(unsafeUninitializedCapacity: 32) { dst in
                for i in 0..<16 {
                    let b = Int(buf[i + 4])
                    dst[i * 2] = hex[b >> 4]
                    dst[i * 2 + 1] = hex[b & 15]
                }
                return 32
            }
            guard isValidSid(sid) else { return .drop }
            if buf[3] == 2 {
                func value(_ offset: Int) -> Double {
                    Double(Float(bitPattern: buf.loadUnaligned(fromByteOffset: offset, as: UInt32.self).bigEndian))
                }
                let dx = value(20), dy = value(24)
                guard dx.isFinite, dy.isFinite else { return .drop }
                return .inject(sid, .scr(dx: dx, dy: dy))
            }
            func word(_ offset: Int) -> Int64 {
                buf.loadUnaligned(fromByteOffset: offset, as: Int64.self).bigEndian
            }
            let epoch = word(20), seq = word(28), ms = word(36)
            let x = Double(bitPattern: UInt64(bitPattern: word(44)))
            let y = Double(bitPattern: UInt64(bitPattern: word(52)))
            guard epoch >= 0, seq > 0, ms >= 0, abs(x) <= 1e12, abs(y) <= 1e12 else { return .drop }
            return .inject(sid, .motion(Motion(epoch: epoch, seq: seq, x: x, y: y, ms: ms == 0 ? nil : ms)))
        }
    }
}
