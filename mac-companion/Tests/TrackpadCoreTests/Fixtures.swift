import Foundation

enum Fixtures {
    static var directory: URL {
        // .../mac-companion/Tests/TrackpadCoreTests/Fixtures.swift → repo root
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent() // TrackpadCoreTests
            .deletingLastPathComponent() // Tests
            .deletingLastPathComponent() // mac-companion
            .deletingLastPathComponent() // repo root
            .appendingPathComponent("protocol/fixtures")
    }

    static func load(_ name: String) throws -> Data {
        try Data(contentsOf: directory.appendingPathComponent("\(name).json"))
    }

    static func allNames() throws -> [String] {
        try FileManager.default.contentsOfDirectory(atPath: directory.path)
            .filter { $0.hasSuffix(".json") }
            .map { String($0.dropLast(5)) }
            .sorted()
    }
}
