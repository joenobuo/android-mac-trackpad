import Foundation
import CryptoKit

public struct PairedDevice: Codable, Equatable, Sendable {
    public var deviceId: String
    public var name: String
    public var tokenHash: String
    public var pairedAt: Date
    public init(deviceId: String, name: String, tokenHash: String, pairedAt: Date) {
        self.deviceId = deviceId; self.name = name; self.tokenHash = tokenHash; self.pairedAt = pairedAt
    }
}

public protocol PairingPersistence: Sendable {
    func load() throws -> [PairedDevice]
    func save(_ devices: [PairedDevice]) throws
}

public final class InMemoryPersistence: PairingPersistence, @unchecked Sendable {
    private var devices: [PairedDevice] = []
    private let lock = NSLock()
    public init() {}
    public func load() throws -> [PairedDevice] { lock.withLock { devices } }
    public func save(_ devices: [PairedDevice]) throws { lock.withLock { self.devices = devices } }
}

public struct FilePersistence: PairingPersistence {
    public let url: URL
    public init(url: URL) { self.url = url }

    public static var defaultURL: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("MacTrackpadCompanion/devices.json")
    }

    public func load() throws -> [PairedDevice] {
        guard FileManager.default.fileExists(atPath: url.path) else { return [] }
        let decoder = JSONDecoder(); decoder.dateDecodingStrategy = .iso8601
        return try decoder.decode([PairedDevice].self, from: Data(contentsOf: url))
    }

    public func save(_ devices: [PairedDevice]) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let encoder = JSONEncoder(); encoder.dateEncodingStrategy = .iso8601; encoder.outputFormatting = .prettyPrinted
        try encoder.encode(devices).write(to: url, options: .atomic)
    }
}

public enum PairingError: Error, Equatable { case busy, badPin, pinExpired }

public actor PairingStore {
    public static let pinLifetime: TimeInterval = 300
    public static let maxAttempts = 3

    private struct Challenge { let pin: String; let sessionId: String; let createdAt: Date; var attempts = 0 }

    private let persistence: PairingPersistence
    private let now: @Sendable () -> Date
    private let pinGenerator: @Sendable () -> String
    private let tokenGenerator: @Sendable () -> String
    private var devicesCache: [PairedDevice]
    private var challenge: Challenge?

    public init(persistence: PairingPersistence,
                now: @escaping @Sendable () -> Date = Date.init,
                pinGenerator: @escaping @Sendable () -> String = PairingStore.randomPin,
                tokenGenerator: @escaping @Sendable () -> String = PairingStore.randomToken) {
        self.persistence = persistence
        self.now = now
        self.pinGenerator = pinGenerator
        self.tokenGenerator = tokenGenerator
        self.devicesCache = (try? persistence.load()) ?? []
    }

    public static func randomPin() -> String { String(format: "%06d", Int.random(in: 0...999_999)) }

    public static func randomToken() -> String {
        (0..<32).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
    }

    public static func hash(_ token: String) -> String {
        SHA256.hash(data: Data(token.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private func isExpired(_ c: Challenge) -> Bool {
        now().timeIntervalSince(c.createdAt) > Self.pinLifetime || c.attempts >= Self.maxAttempts
    }

    public func beginPairing(sessionId: String) throws -> String {
        if let c = challenge, !isExpired(c), c.sessionId != sessionId { throw PairingError.busy }
        let c = Challenge(pin: pinGenerator(), sessionId: sessionId, createdAt: now())
        challenge = c
        return c.pin
    }

    public func cancelPairing(sessionId: String) {
        if challenge?.sessionId == sessionId { challenge = nil }
    }

    public func verifyPin(_ pin: String, sessionId: String, deviceId: String, name: String) throws -> String {
        guard var c = challenge, c.sessionId == sessionId else { throw PairingError.pinExpired }
        if isExpired(c) { challenge = nil; throw PairingError.pinExpired }
        guard c.pin == pin else {
            c.attempts += 1
            if c.attempts >= Self.maxAttempts { challenge = nil; throw PairingError.pinExpired }
            challenge = c
            throw PairingError.badPin
        }
        challenge = nil
        let token = tokenGenerator()
        devicesCache.removeAll { $0.deviceId == deviceId }
        devicesCache.append(PairedDevice(deviceId: deviceId, name: name, tokenHash: Self.hash(token), pairedAt: now()))
        try persistence.save(devicesCache)
        return token
    }

    public func authenticate(deviceId: String, token: String) -> Bool {
        devicesCache.contains { $0.deviceId == deviceId && $0.tokenHash == Self.hash(token) }
    }

    public func devices() -> [PairedDevice] { devicesCache }

    public func remove(deviceId: String) {
        devicesCache.removeAll { $0.deviceId == deviceId }
        try? persistence.save(devicesCache)
    }
}
