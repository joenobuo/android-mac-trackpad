import Foundation

public enum MacAddress {
    /// Returns the MAC of `en0` if it has a link-layer address, else the first `en*` interface that does.
    public static func primaryEthernet() -> String? {
        var addrs: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&addrs) == 0, let first = addrs else { return nil }
        defer { freeifaddrs(addrs) }
        var found: [String: String] = [:]
        var p: UnsafeMutablePointer<ifaddrs>? = first
        while let ifa = p {
            defer { p = ifa.pointee.ifa_next }
            guard let sa = ifa.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_LINK) else { continue }
            let name = String(cString: ifa.pointee.ifa_name)
            guard name.hasPrefix("en") else { continue }
            let mac = sa.withMemoryRebound(to: sockaddr_dl.self, capacity: 1) { dl -> String? in
                let nlen = Int(dl.pointee.sdl_nlen), alen = Int(dl.pointee.sdl_alen)
                guard alen == 6 else { return nil }
                return withUnsafeBytes(of: dl.pointee.sdl_data) { raw in
                    (0..<6).map { String(format: "%02x", raw[nlen + $0]) }.joined(separator: ":")
                }
            }
            if let mac, mac != "00:00:00:00:00:00" { found[name] = mac }
        }
        if let en0 = found["en0"] { return en0 }
        return found.keys.sorted().first.flatMap { found[$0] }
    }
}
