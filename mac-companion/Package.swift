// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "MacTrackpadCompanion",
    platforms: [.macOS(.v14)],
    targets: [
        .target(name: "TrackpadCore"),
        .executableTarget(
            name: "TrackpadCompanion",
            dependencies: ["TrackpadCore"]
        ),
        .testTarget(name: "TrackpadCoreTests", dependencies: ["TrackpadCore"]),
    ]
)
