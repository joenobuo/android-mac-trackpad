import XCTest
@testable import TrackpadCore

final class PairingStoreTests: XCTestCase {
    final class Clock: @unchecked Sendable { var now = Date(timeIntervalSince1970: 1_000_000) }

    func makeStore(clock: Clock = Clock(), persistence: InMemoryPersistence = InMemoryPersistence()) -> PairingStore {
        PairingStore(persistence: persistence,
                     now: { clock.now },
                     pinGenerator: { "123456" },
                     tokenGenerator: { "tok-abc" })
    }

    func testPairingHappyPathStoresHashedTokenAndAuthenticates() async throws {
        let p = InMemoryPersistence()
        let store = makeStore(persistence: p)
        let pin = try await store.beginPairing(sessionId: "s1")
        XCTAssertEqual(pin, "123456")
        let token = try await store.verifyPin("123456", sessionId: "s1", deviceId: "dev", name: "Pixel")
        XCTAssertEqual(token, "tok-abc")
        let devices = await store.devices()
        XCTAssertEqual(devices.map(\.deviceId), ["dev"])
        XCTAssertEqual(devices[0].tokenHash, PairingStore.hash("tok-abc"))
        XCTAssertNotEqual(devices[0].tokenHash, "tok-abc")
        XCTAssertEqual(try p.load().count, 1, "persisted")
        let ok = await store.authenticate(deviceId: "dev", token: "tok-abc")
        XCTAssertTrue(ok)
        let bad = await store.authenticate(deviceId: "dev", token: "wrong")
        XCTAssertFalse(bad)
    }

    func testSecondSessionIsBusyWhilePairingActive() async throws {
        let store = makeStore()
        _ = try await store.beginPairing(sessionId: "s1")
        do { _ = try await store.beginPairing(sessionId: "s2"); XCTFail() }
        catch let e as PairingError { XCTAssertEqual(e, .busy) }
        await store.cancelPairing(sessionId: "s1")
        _ = try await store.beginPairing(sessionId: "s2")
    }

    func testThreeWrongPinsExpireChallenge() async throws {
        let store = makeStore()
        _ = try await store.beginPairing(sessionId: "s1")
        for _ in 0..<2 {
            do { _ = try await store.verifyPin("000000", sessionId: "s1", deviceId: "d", name: "n"); XCTFail() }
            catch let e as PairingError { XCTAssertEqual(e, .badPin) }
        }
        do { _ = try await store.verifyPin("000000", sessionId: "s1", deviceId: "d", name: "n"); XCTFail() }
        catch let e as PairingError { XCTAssertEqual(e, .pinExpired) }
        do { _ = try await store.verifyPin("123456", sessionId: "s1", deviceId: "d", name: "n"); XCTFail() }
        catch let e as PairingError { XCTAssertEqual(e, .pinExpired) }
    }

    func testPinExpiresAfterFiveMinutes() async throws {
        let clock = Clock()
        let store = makeStore(clock: clock)
        _ = try await store.beginPairing(sessionId: "s1")
        clock.now = clock.now.addingTimeInterval(301)
        do { _ = try await store.verifyPin("123456", sessionId: "s1", deviceId: "d", name: "n"); XCTFail() }
        catch let e as PairingError { XCTAssertEqual(e, .pinExpired) }
        // expired challenge no longer blocks others
        _ = try await store.beginPairing(sessionId: "s2")
    }

    func testRepairingSameDeviceReplacesToken() async throws {
        let store = makeStore()
        _ = try await store.beginPairing(sessionId: "s1")
        _ = try await store.verifyPin("123456", sessionId: "s1", deviceId: "dev", name: "Pixel")
        _ = try await store.beginPairing(sessionId: "s2")
        _ = try await store.verifyPin("123456", sessionId: "s2", deviceId: "dev", name: "Pixel 2")
        let devices = await store.devices()
        XCTAssertEqual(devices.count, 1)
        XCTAssertEqual(devices[0].name, "Pixel 2")
    }

    func testRemoveRevokes() async throws {
        let store = makeStore()
        _ = try await store.beginPairing(sessionId: "s1")
        _ = try await store.verifyPin("123456", sessionId: "s1", deviceId: "dev", name: "Pixel")
        await store.remove(deviceId: "dev")
        let ok = await store.authenticate(deviceId: "dev", token: "tok-abc")
        XCTAssertFalse(ok)
    }

    func testFilePersistenceRoundTrip() throws {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("pairing-\(UUID().uuidString)/devices.json")
        let fp = FilePersistence(url: url)
        XCTAssertEqual(try fp.load(), [])
        let d = PairedDevice(deviceId: "a", name: "b", tokenHash: "c", pairedAt: Date(timeIntervalSince1970: 5))
        try fp.save([d])
        XCTAssertEqual(try fp.load(), [d])
    }

    func testRandomGeneratorsHaveExpectedShape() {
        XCTAssertEqual(PairingStore.randomPin().count, 6)
        XCTAssertNotNil(Int(PairingStore.randomPin()))
        XCTAssertEqual(PairingStore.randomToken().count, 64)
    }
}
