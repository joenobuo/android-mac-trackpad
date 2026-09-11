# Phase 1: 疎通（Bonjour検出 → PINペアリング → カーソル移動と左クリック）実装計画

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Android から Bonjour で Mac を見つけ、PIN でペアリングし、1本指ドラッグでカーソルが動き、タップで左クリックできる最小構成を monorepo に作る。

**Architecture:** `protocol/` の JSON メッセージ定義を唯一の正とし、Mac 側は Swift Package（`TrackpadCore` ライブラリ＝純粋ロジック＋テスト、`TrackpadCompanion` 実行＝Network.framework WebSocket サーバ＋CGEvent 注入＋SwiftUI メニューバー）、Android 側は Gradle 単一モジュール（`GestureInterpreter` 等の純粋ロジック＋テスト、OkHttp WebSocket、NsdManager、Compose UI）。認証は PIN → トークン（Mac は SHA-256 ハッシュのみ保存）。

**Tech Stack:** Swift 6.3 / SwiftPM / Network.framework / CryptoKit / SwiftUI MenuBarExtra / XCTest。Kotlin 2.3.20 / AGP 9.0.1 / Gradle 9.1.0 / Jetpack Compose (BOM) / OkHttp 5 / kotlinx.serialization / DataStore / JUnit4。

**Spec:** `docs/superpowers/specs/2026-09-12-android-mac-trackpad-design.md`

## Global Constraints

- macOS 14+ をターゲット（`Package.swift` の `platforms: [.macOS(.v14)]`）。Swift tools version 6.0、strict concurrency 有効
- Mac 側バンドル ID は `dev.eikichi.mactrackpad.companion`、Bonjour サービス種別は `_mactrackpad._tcp`、待受ポートは固定 **47800**
- Android パッケージは `dev.eikichi.mactrackpad`、minSdk 26、compileSdk/targetSdk 36
- メッセージは 1 WebSocket テキストフレーム = 1 JSON オブジェクト、タイプキーは `t`。定義は `protocol/PROTOCOL.md`（§3 の表と同一）
- 認証トークンは 32 バイト乱数 hex。PIN は 6 桁、5 分または 3 回失敗で失効。同時ペアリングは 1 セッションのみ
- 感度は Android 側のみ。Mac 側は加速カーブ ON/OFF とサブピクセル残差の持ち越し
- TLS なし（LAN 前提）
- コミットメッセージ末尾に以下を付ける:
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JfyZCAejPeSyMX3NTzfJTU
  ```
- ビルド/テストコマンド: Mac は `cd mac-companion && swift test`、Android は `cd android-app && ./gradlew :app:testDebugUnitTest`

---

## File Structure（Phase 1 で作るもの）

```
protocol/PROTOCOL.md                      メッセージ定義
protocol/fixtures/*.json                  1 ファイル 1 メッセージのサンプル（両側テストで共有）
mac-companion/Package.swift
mac-companion/Sources/TrackpadCore/Message.swift          Codable enum
mac-companion/Sources/TrackpadCore/PairingStore.swift     PIN/トークン/永続化 (actor)
mac-companion/Sources/TrackpadCore/SessionStateMachine.swift  接続状態の純粋遷移
mac-companion/Sources/TrackpadCore/PointerMath.swift      加速・残差
mac-companion/Sources/TrackpadCore/MacAddress.swift       Ethernet MAC 取得
mac-companion/Sources/TrackpadCompanion/CompanionApp.swift    @main, MenuBarExtra
mac-companion/Sources/TrackpadCompanion/AppState.swift        UI 状態 (@MainActor ObservableObject)
mac-companion/Sources/TrackpadCompanion/AccessibilityGate.swift
mac-companion/Sources/TrackpadCompanion/Server.swift          NWListener + Bonjour
mac-companion/Sources/TrackpadCompanion/Session.swift         1 接続 = 1 actor、状態機械を駆動
mac-companion/Sources/TrackpadCompanion/EventInjector.swift   CGEvent 注入 (@MainActor)
mac-companion/Tests/TrackpadCoreTests/{Fixtures,Message,PairingStore,SessionStateMachine,PointerMath}Tests.swift
mac-companion/scripts/bundle-app.sh
android-app/{settings.gradle.kts,build.gradle.kts,gradle.properties,gradle/libs.versions.toml,gradlew}
android-app/app/build.gradle.kts
android-app/app/src/main/AndroidManifest.xml
android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt
android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt
android-app/app/src/main/java/dev/eikichi/mactrackpad/net/PairingRepository.kt   DataStore
android-app/app/src/main/java/dev/eikichi/mactrackpad/net/Discovery.kt           NsdManager
android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt   OkHttp WS + 状態 + 再接続 + mv 合算
android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/PairingScreen.kt
android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt
android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt
android-app/app/src/test/java/dev/eikichi/mactrackpad/{protocol/MessageTest,gesture/GestureInterpreterTest}.kt
docs/manual-testing.md
README.md
.gitignore
```

---

### Task 1: monorepo 骨格・プロトコル定義・fixtures

**Files:**
- Create: `.gitignore`, `README.md`, `protocol/PROTOCOL.md`, `protocol/fixtures/*.json`（15 ファイル）

**Interfaces:**
- Produces: fixtures のファイル名と中身（Task 2 と Task 8 のテストが読む）

- [ ] **Step 1: .gitignore と README の骨格**

```bash
cat > .gitignore <<'EOF'
# Swift
mac-companion/.build/
mac-companion/build/
mac-companion/.swiftpm/
*.xcuserstate
# Android
android-app/.gradle/
android-app/build/
android-app/app/build/
android-app/local.properties
android-app/.idea/
android-app/*.iml
android-app/app/*.iml
# OS
.DS_Store
EOF
cat > README.md <<'EOF'
# android-mac-trackpad

Android 端末を Mac Studio の無線トラックパッド兼キーボードとして使うアプリ。

- `mac-companion/` — macOS メニューバー常駐アプリ（Swift Package）
- `android-app/` — Android アプリ（Kotlin / Jetpack Compose）
- `protocol/` — 両者が共有する WebSocket メッセージ定義と fixtures
- `docs/manual-testing.md` — 実機での手動テストチェックリスト

## ビルド

### Mac
```
cd mac-companion
swift test
scripts/bundle-app.sh          # build/MacTrackpadCompanion.app を生成
open build/MacTrackpadCompanion.app
```
初回起動時に「アクセシビリティ」権限を求めるダイアログが出る。システム設定 → プライバシーとセキュリティ → アクセシビリティで MacTrackpadCompanion を ON にして再起動する。

### Android
```
cd android-app
./gradlew :app:testDebugUnitTest
./gradlew :app:installDebug     # USB or adb over Wi-Fi で接続した実機に入る
```

## セキュリティ
LAN 内利用のみを想定。TLS は使わない。初回接続は Mac 画面の 6 桁 PIN で認証し、以後はトークン。
EOF
```

- [ ] **Step 2: PROTOCOL.md**

```bash
mkdir -p protocol/fixtures
cat > protocol/PROTOCOL.md <<'EOF'
# Protocol v1

トランスポート: WebSocket (TCP)、ポート 47800。1 テキストフレーム = 1 JSON オブジェクト。`t` がタイプ。
Bonjour: `_mactrackpad._tcp`、TXT `v=1`, `id=<Mac の永続 UUID>`。

A = Android, M = Mac。

| 方向 | t | フィールド | 説明 |
|---|---|---|---|
| A→M | hello | v:int, deviceId:string, name:string, token?:string | 接続直後に送る。token 無しはペアリング要求 |
| M→A | pairPin | — | Mac 画面に PIN 表示中 |
| A→M | pair | pin:string | 6 桁 PIN |
| M→A | paired | token:string, macAddr:string, hostName:string | 永続化する |
| M→A | ready | hostName:string | 認証済み |
| M→A | err | code:string, msg:string | badVersion / badToken / badPin / pinExpired / busy / protocol |
| A→M | mv | dx:number, dy:number | 相対移動 (dp) |
| A→M | btn | b:"l"\|"r", s:"d"\|"u" | 押下/解放 |
| A→M | click | b:"l"\|"r", n:int | クリック回数 n |
| A→M | scr | dx:number, dy:number | スクロール |
| A→M | zoom | s:number | 倍率差分 |
| A→M | txt | s:string | Unicode 文字列 |
| A→M | key | k:string, mod:string[] | k: enter,backspace,delete,tab,esc,up,down,left,right,space または 1 文字。mod: cmd,ctrl,opt,shift |
| A→M | wakeDisplay | — | ディスプレイ復帰 |
| 両方 | ping / pong | — | 5 秒間隔、2 回欠落で切断 |

`err` の後、`badPin` 以外はサーバが接続を閉じる。
EOF
```

- [ ] **Step 3: fixtures（1 ファイル 1 メッセージ）**

```bash
cd protocol/fixtures
echo '{"t":"hello","v":1,"deviceId":"dev-123","name":"Pixel 8","token":"0a1b2c"}' > hello_with_token.json
echo '{"t":"hello","v":1,"deviceId":"dev-123","name":"Pixel 8"}' > hello_no_token.json
echo '{"t":"pairPin"}' > pairPin.json
echo '{"t":"pair","pin":"123456"}' > pair.json
echo '{"t":"paired","token":"deadbeef","macAddr":"9c:76:0e:38:0d:8b","hostName":"Mac Studio"}' > paired.json
echo '{"t":"ready","hostName":"Mac Studio"}' > ready.json
echo '{"t":"err","code":"badPin","msg":"wrong pin"}' > err.json
echo '{"t":"mv","dx":3.5,"dy":-2}' > mv.json
echo '{"t":"btn","b":"l","s":"d"}' > btn.json
echo '{"t":"click","b":"r","n":2}' > click.json
echo '{"t":"scr","dx":0,"dy":12.25}' > scr.json
echo '{"t":"zoom","s":1.1}' > zoom.json
echo '{"t":"txt","s":"こんにちは"}' > txt.json
echo '{"t":"key","k":"c","mod":["cmd"]}' > key.json
echo '{"t":"wakeDisplay"}' > wakeDisplay.json
echo '{"t":"ping"}' > ping.json
echo '{"t":"pong"}' > pong.json
cd ../..
```

- [ ] **Step 4: Commit**

```bash
git add .gitignore README.md protocol
git commit -m "chore: monorepo skeleton, protocol v1 definition and fixtures"
```

---

### Task 2: Swift Package と `Message` の Codable

**Files:**
- Create: `mac-companion/Package.swift`, `mac-companion/Sources/TrackpadCore/Message.swift`, `mac-companion/Sources/TrackpadCompanion/main.swift`（仮）, `mac-companion/Tests/TrackpadCoreTests/Fixtures.swift`, `mac-companion/Tests/TrackpadCoreTests/MessageTests.swift`

**Interfaces:**
- Produces: `public enum Message` と `Message.decode(_ data: Data) throws -> Message` / `func encode() throws -> Data`。`public enum MouseButton: String { case left = "l", right = "r" }`、`public enum ButtonState: String { case down = "d", up = "u" }`

- [ ] **Step 1: Package.swift と仮 main**

```bash
mkdir -p mac-companion/Sources/TrackpadCore mac-companion/Sources/TrackpadCompanion mac-companion/Tests/TrackpadCoreTests mac-companion/scripts
cat > mac-companion/Package.swift <<'EOF'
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
EOF
echo 'print("placeholder")' > mac-companion/Sources/TrackpadCompanion/main.swift
```

- [ ] **Step 2: fixtures ローダと失敗するテスト**

```swift
// mac-companion/Tests/TrackpadCoreTests/Fixtures.swift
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
```

```swift
// mac-companion/Tests/TrackpadCoreTests/MessageTests.swift
import XCTest
@testable import TrackpadCore

final class MessageTests: XCTestCase {
    func testDecodesEveryFixtureAndRoundTrips() throws {
        let names = try Fixtures.allNames()
        XCTAssertEqual(names.count, 17)
        for name in names {
            let data = try Fixtures.load(name)
            let msg = try Message.decode(data)
            let again = try Message.decode(try msg.encode())
            XCTAssertEqual(msg, again, name)
        }
    }

    func testHelloWithoutToken() throws {
        let msg = try Message.decode(try Fixtures.load("hello_no_token"))
        XCTAssertEqual(msg, .hello(v: 1, deviceId: "dev-123", name: "Pixel 8", token: nil))
    }

    func testMoveAndClick() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("mv")), .mv(dx: 3.5, dy: -2))
        XCTAssertEqual(try Message.decode(try Fixtures.load("click")), .click(button: .right, count: 2))
        XCTAssertEqual(try Message.decode(try Fixtures.load("btn")), .btn(button: .left, state: .down))
    }

    func testEncodeUsesTypeKey() throws {
        let data = try Message.pong.encode()
        let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        XCTAssertEqual(obj?["t"] as? String, "pong")
        XCTAssertEqual(obj?.count, 1)
    }

    func testUnknownTypeThrows() {
        XCTAssertThrowsError(try Message.decode(Data(#"{"t":"nope"}"#.utf8)))
    }
}
```

- [ ] **Step 3: テストが失敗することを確認**

Run: `cd mac-companion && swift test 2>&1 | tail -20`
Expected: コンパイルエラー（`Message` が未定義）

- [ ] **Step 4: Message.swift を実装**

```swift
// mac-companion/Sources/TrackpadCore/Message.swift
import Foundation

public enum MouseButton: String, Codable, Sendable, Equatable { case left = "l", right = "r" }
public enum ButtonState: String, Codable, Sendable, Equatable { case down = "d", up = "u" }

public enum Message: Equatable, Sendable {
    case hello(v: Int, deviceId: String, name: String, token: String?)
    case pairPin
    case pair(pin: String)
    case paired(token: String, macAddr: String, hostName: String)
    case ready(hostName: String)
    case err(code: String, msg: String)
    case mv(dx: Double, dy: Double)
    case btn(button: MouseButton, state: ButtonState)
    case click(button: MouseButton, count: Int)
    case scr(dx: Double, dy: Double)
    case zoom(scale: Double)
    case txt(String)
    case key(k: String, mod: [String])
    case wakeDisplay
    case ping
    case pong

    public struct DecodingFailure: Error, Equatable { public let type: String }

    private enum Keys: String, CodingKey {
        case t, v, deviceId, name, token, pin, macAddr, hostName, code, msg, dx, dy, b, s, n, k, mod
    }

    public static func decode(_ data: Data) throws -> Message {
        try JSONDecoder().decode(Message.self, from: data)
    }

    public func encode() throws -> Data {
        try JSONEncoder().encode(self)
    }
}

extension Message: Codable {
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        let t = try c.decode(String.self, forKey: .t)
        switch t {
        case "hello":
            self = .hello(v: try c.decode(Int.self, forKey: .v),
                          deviceId: try c.decode(String.self, forKey: .deviceId),
                          name: try c.decode(String.self, forKey: .name),
                          token: try c.decodeIfPresent(String.self, forKey: .token))
        case "pairPin": self = .pairPin
        case "pair": self = .pair(pin: try c.decode(String.self, forKey: .pin))
        case "paired":
            self = .paired(token: try c.decode(String.self, forKey: .token),
                           macAddr: try c.decode(String.self, forKey: .macAddr),
                           hostName: try c.decode(String.self, forKey: .hostName))
        case "ready": self = .ready(hostName: try c.decode(String.self, forKey: .hostName))
        case "err": self = .err(code: try c.decode(String.self, forKey: .code), msg: try c.decode(String.self, forKey: .msg))
        case "mv": self = .mv(dx: try c.decode(Double.self, forKey: .dx), dy: try c.decode(Double.self, forKey: .dy))
        case "btn": self = .btn(button: try c.decode(MouseButton.self, forKey: .b), state: try c.decode(ButtonState.self, forKey: .s))
        case "click": self = .click(button: try c.decode(MouseButton.self, forKey: .b), count: try c.decode(Int.self, forKey: .n))
        case "scr": self = .scr(dx: try c.decode(Double.self, forKey: .dx), dy: try c.decode(Double.self, forKey: .dy))
        case "zoom": self = .zoom(scale: try c.decode(Double.self, forKey: .s))
        case "txt": self = .txt(try c.decode(String.self, forKey: .s))
        case "key": self = .key(k: try c.decode(String.self, forKey: .k), mod: try c.decodeIfPresent([String].self, forKey: .mod) ?? [])
        case "wakeDisplay": self = .wakeDisplay
        case "ping": self = .ping
        case "pong": self = .pong
        default: throw DecodingFailure(type: t)
        }
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        switch self {
        case let .hello(v, deviceId, name, token):
            try c.encode("hello", forKey: .t); try c.encode(v, forKey: .v)
            try c.encode(deviceId, forKey: .deviceId); try c.encode(name, forKey: .name)
            try c.encodeIfPresent(token, forKey: .token)
        case .pairPin: try c.encode("pairPin", forKey: .t)
        case let .pair(pin): try c.encode("pair", forKey: .t); try c.encode(pin, forKey: .pin)
        case let .paired(token, macAddr, hostName):
            try c.encode("paired", forKey: .t); try c.encode(token, forKey: .token)
            try c.encode(macAddr, forKey: .macAddr); try c.encode(hostName, forKey: .hostName)
        case let .ready(hostName): try c.encode("ready", forKey: .t); try c.encode(hostName, forKey: .hostName)
        case let .err(code, msg): try c.encode("err", forKey: .t); try c.encode(code, forKey: .code); try c.encode(msg, forKey: .msg)
        case let .mv(dx, dy): try c.encode("mv", forKey: .t); try c.encode(dx, forKey: .dx); try c.encode(dy, forKey: .dy)
        case let .btn(b, s): try c.encode("btn", forKey: .t); try c.encode(b, forKey: .b); try c.encode(s, forKey: .s)
        case let .click(b, n): try c.encode("click", forKey: .t); try c.encode(b, forKey: .b); try c.encode(n, forKey: .n)
        case let .scr(dx, dy): try c.encode("scr", forKey: .t); try c.encode(dx, forKey: .dx); try c.encode(dy, forKey: .dy)
        case let .zoom(s): try c.encode("zoom", forKey: .t); try c.encode(s, forKey: .s)
        case let .txt(s): try c.encode("txt", forKey: .t); try c.encode(s, forKey: .s)
        case let .key(k, mod): try c.encode("key", forKey: .t); try c.encode(k, forKey: .k); try c.encode(mod, forKey: .mod)
        case .wakeDisplay: try c.encode("wakeDisplay", forKey: .t)
        case .ping: try c.encode("ping", forKey: .t)
        case .pong: try c.encode("pong", forKey: .t)
        }
    }
}
```

- [ ] **Step 5: テストが通ることを確認**

Run: `cd mac-companion && swift test 2>&1 | tail -5`
Expected: `Executed 5 tests, with 0 failures`

- [ ] **Step 6: Commit**

```bash
git add mac-companion
git commit -m "feat(mac): Swift package with Message codable verified against protocol fixtures"
```

---

### Task 3: `PairingStore`（PIN・トークン・永続化）

**Files:**
- Create: `mac-companion/Sources/TrackpadCore/PairingStore.swift`, `mac-companion/Tests/TrackpadCoreTests/PairingStoreTests.swift`

**Interfaces:**
- Produces:
  ```swift
  public struct PairedDevice: Codable, Equatable, Sendable { deviceId, name, tokenHash: String; pairedAt: Date }
  public protocol PairingPersistence: Sendable { func load() throws -> [PairedDevice]; func save(_ devices: [PairedDevice]) throws }
  public final class InMemoryPersistence: PairingPersistence
  public struct FilePersistence: PairingPersistence { init(url: URL); static var defaultURL: URL }
  public enum PairingError: Error, Equatable { case busy, badPin, pinExpired }
  public actor PairingStore {
      init(persistence:, now: @escaping @Sendable () -> Date = Date.init,
           pinGenerator: @escaping @Sendable () -> String = PairingStore.randomPin,
           tokenGenerator: @escaping @Sendable () -> String = PairingStore.randomToken)
      func beginPairing(sessionId: String) throws -> String        // returns pin
      func cancelPairing(sessionId: String)
      func verifyPin(_ pin: String, sessionId: String, deviceId: String, name: String) throws -> String // returns token
      func authenticate(deviceId: String, token: String) -> Bool
      func devices() -> [PairedDevice]
      func remove(deviceId: String)
      static func hash(_ token: String) -> String
  }
  ```

- [ ] **Step 1: 失敗するテスト**

```swift
// mac-companion/Tests/TrackpadCoreTests/PairingStoreTests.swift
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
```

- [ ] **Step 2: 失敗確認**

Run: `cd mac-companion && swift test 2>&1 | tail -5`
Expected: コンパイルエラー（`PairingStore` 未定義）

- [ ] **Step 3: 実装**

```swift
// mac-companion/Sources/TrackpadCore/PairingStore.swift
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
```

- [ ] **Step 4: テスト通過確認**

Run: `cd mac-companion && swift test 2>&1 | tail -5`
Expected: `Executed 13 tests, with 0 failures`

- [ ] **Step 5: Commit**

```bash
git add mac-companion
git commit -m "feat(mac): PairingStore with PIN challenge, hashed tokens and file persistence"
```

---

### Task 4: `SessionStateMachine`（純粋な接続状態遷移）

**Files:**
- Create: `mac-companion/Sources/TrackpadCore/SessionStateMachine.swift`, `mac-companion/Tests/TrackpadCoreTests/SessionStateMachineTests.swift`

**Interfaces:**
- Produces:
  ```swift
  public enum SessionState: Equatable, Sendable { case awaitingHello, pairing(deviceId: String, name: String), authenticated(deviceId: String), closed }
  public enum SessionInput: Equatable, Sendable {
      case received(Message)
      case pairingStarted, pairingBusy
      case pinAccepted(token: String), pinRejected(PairingError)
      case authSucceeded, authFailed
  }
  public enum SessionEffect: Equatable, Sendable {
      case send(Message), beginPairing, verifyPin(String), authenticate(deviceId: String, token: String)
      case inject(Message), close
  }
  public struct SessionStateMachine { init(hostName: String, macAddr: String); var state: SessionState; mutating func handle(_ input: SessionInput) -> [SessionEffect] }
  ```

- [ ] **Step 1: 失敗するテスト**

```swift
// mac-companion/Tests/TrackpadCoreTests/SessionStateMachineTests.swift
import XCTest
@testable import TrackpadCore

final class SessionStateMachineTests: XCTestCase {
    func make() -> SessionStateMachine { SessionStateMachine(hostName: "Mac Studio", macAddr: "aa:bb") }

    func testHelloWithoutTokenStartsPairing() {
        var sm = make()
        let e = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        XCTAssertEqual(e, [.beginPairing])
        XCTAssertEqual(sm.state, .pairing(deviceId: "d", name: "n"))
        XCTAssertEqual(sm.handle(.pairingStarted), [.send(.pairPin)])
        XCTAssertEqual(sm.handle(.received(.pair(pin: "123456"))), [.verifyPin("123456")])
        XCTAssertEqual(sm.handle(.pinAccepted(token: "tok")),
                       [.send(.paired(token: "tok", macAddr: "aa:bb", hostName: "Mac Studio"))])
        XCTAssertEqual(sm.state, .authenticated(deviceId: "d"))
    }

    func testPairingBusyCloses() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        XCTAssertEqual(sm.handle(.pairingBusy), [.send(.err(code: "busy", msg: "another device is pairing")), .close])
        XCTAssertEqual(sm.state, .closed)
    }

    func testBadPinStaysInPairingButExpiredCloses() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        _ = sm.handle(.pairingStarted)
        XCTAssertEqual(sm.handle(.pinRejected(.badPin)), [.send(.err(code: "badPin", msg: "wrong pin"))])
        XCTAssertEqual(sm.state, .pairing(deviceId: "d", name: "n"))
        XCTAssertEqual(sm.handle(.pinRejected(.pinExpired)), [.send(.err(code: "pinExpired", msg: "pin expired")), .close])
        XCTAssertEqual(sm.state, .closed)
    }

    func testHelloWithTokenAuthenticates() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "tok"))),
                       [.authenticate(deviceId: "d", token: "tok")])
        XCTAssertEqual(sm.handle(.authSucceeded), [.send(.ready(hostName: "Mac Studio"))])
        XCTAssertEqual(sm.state, .authenticated(deviceId: "d"))
    }

    func testBadTokenCloses() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "tok")))
        XCTAssertEqual(sm.handle(.authFailed), [.send(.err(code: "badToken", msg: "unknown device or token")), .close])
    }

    func testWrongVersionCloses() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.hello(v: 2, deviceId: "d", name: "n", token: nil))),
                       [.send(.err(code: "badVersion", msg: "unsupported protocol version 2")), .close])
    }

    func testInputBeforeHelloIsProtocolError() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.mv(dx: 1, dy: 1))),
                       [.send(.err(code: "protocol", msg: "expected hello")), .close])
    }

    func testAuthenticatedForwardsInputEvents() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "tok")))
        _ = sm.handle(.authSucceeded)
        XCTAssertEqual(sm.handle(.received(.mv(dx: 1, dy: 2))), [.inject(.mv(dx: 1, dy: 2))])
        XCTAssertEqual(sm.handle(.received(.click(button: .left, count: 1))), [.inject(.click(button: .left, count: 1))])
        XCTAssertEqual(sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil))), [], "duplicate hello ignored")
    }

    func testPingAnsweredInAnyState() {
        var sm = make()
        XCTAssertEqual(sm.handle(.received(.ping)), [.send(.pong)])
        XCTAssertEqual(sm.handle(.received(.pong)), [])
    }

    func testEventsDroppedWhenNotAuthenticated() {
        var sm = make()
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: nil)))
        XCTAssertEqual(sm.handle(.received(.mv(dx: 1, dy: 1))), [])
    }
}
```

- [ ] **Step 2: 失敗確認**

Run: `cd mac-companion && swift test 2>&1 | tail -5`
Expected: コンパイルエラー

- [ ] **Step 3: 実装**

```swift
// mac-companion/Sources/TrackpadCore/SessionStateMachine.swift
import Foundation

public enum SessionState: Equatable, Sendable {
    case awaitingHello
    case pairing(deviceId: String, name: String)
    case authenticated(deviceId: String)
    case closed
}

public enum SessionInput: Equatable, Sendable {
    case received(Message)
    case pairingStarted
    case pairingBusy
    case pinAccepted(token: String)
    case pinRejected(PairingError)
    case authSucceeded
    case authFailed
}

public enum SessionEffect: Equatable, Sendable {
    case send(Message)
    case beginPairing
    case verifyPin(String)
    case authenticate(deviceId: String, token: String)
    case inject(Message)
    case close
}

public struct SessionStateMachine: Sendable {
    public static let protocolVersion = 1
    public private(set) var state: SessionState = .awaitingHello
    private let hostName: String
    private let macAddr: String

    public init(hostName: String, macAddr: String) {
        self.hostName = hostName
        self.macAddr = macAddr
    }

    private mutating func fail(_ code: String, _ msg: String) -> [SessionEffect] {
        state = .closed
        return [.send(.err(code: code, msg: msg)), .close]
    }

    public mutating func handle(_ input: SessionInput) -> [SessionEffect] {
        if case .received(.ping) = input { return [.send(.pong)] }
        if case .received(.pong) = input { return [] }
        if state == .closed { return [] }

        switch (state, input) {
        case (.awaitingHello, .received(.hello(let v, let deviceId, let name, let token))):
            guard v == Self.protocolVersion else { return fail("badVersion", "unsupported protocol version \(v)") }
            if let token {
                state = .authenticated(deviceId: deviceId) // provisional until authSucceeded
                pendingAuth = true
                return [.authenticate(deviceId: deviceId, token: token)]
            }
            state = .pairing(deviceId: deviceId, name: name)
            return [.beginPairing]
        case (.awaitingHello, .received):
            return fail("protocol", "expected hello")

        case (.pairing, .pairingStarted):
            return [.send(.pairPin)]
        case (.pairing, .pairingBusy):
            return fail("busy", "another device is pairing")
        case (.pairing, .received(.pair(let pin))):
            return [.verifyPin(pin)]
        case (.pairing(let deviceId, _), .pinAccepted(let token)):
            state = .authenticated(deviceId: deviceId)
            return [.send(.paired(token: token, macAddr: macAddr, hostName: hostName))]
        case (.pairing, .pinRejected(.badPin)):
            return [.send(.err(code: "badPin", msg: "wrong pin"))]
        case (.pairing, .pinRejected(.pinExpired)):
            return fail("pinExpired", "pin expired")
        case (.pairing, .pinRejected(.busy)):
            return fail("busy", "another device is pairing")

        case (.authenticated, .authSucceeded):
            pendingAuth = false
            return [.send(.ready(hostName: hostName))]
        case (.authenticated, .authFailed):
            return fail("badToken", "unknown device or token")
        case (.authenticated, .received(let msg)) where !pendingAuth:
            switch msg {
            case .mv, .btn, .click, .scr, .zoom, .txt, .key, .wakeDisplay: return [.inject(msg)]
            default: return []
            }
        default:
            return []
        }
    }

    private var pendingAuth = false
}
```

- [ ] **Step 4: テスト通過確認**

Run: `cd mac-companion && swift test 2>&1 | tail -5`
Expected: `Executed 23 tests, with 0 failures`

- [ ] **Step 5: Commit**

```bash
git add mac-companion
git commit -m "feat(mac): pure SessionStateMachine for hello/pair/auth flow"
```

---

### Task 5: `PointerMath`（加速・残差）と `MacAddress`

**Files:**
- Create: `mac-companion/Sources/TrackpadCore/PointerMath.swift`, `mac-companion/Sources/TrackpadCore/MacAddress.swift`, `mac-companion/Tests/TrackpadCoreTests/PointerMathTests.swift`

**Interfaces:**
- Produces:
  ```swift
  public struct PointerMath { public var accelerationEnabled: Bool; init(accelerationEnabled: Bool = true); mutating func step(dx: Double, dy: Double) -> (dx: Int, dy: Int) }
  public enum MacAddress { static func primaryEthernet() -> String? }   // "9c:76:0e:38:0d:8b" 形式
  ```

- [ ] **Step 1: 失敗するテスト**

```swift
// mac-companion/Tests/TrackpadCoreTests/PointerMathTests.swift
import XCTest
@testable import TrackpadCore

final class PointerMathTests: XCTestCase {
    func testNoAccelerationPassesIntegersThrough() {
        var pm = PointerMath(accelerationEnabled: false)
        XCTAssertEqual(pm.step(dx: 3, dy: -4).dx, 3)
        XCTAssertEqual(pm.step(dx: 3, dy: -4).dy, -4)
    }

    func testSubpixelResidualIsCarriedOver() {
        var pm = PointerMath(accelerationEnabled: false)
        var total = 0
        for _ in 0..<10 { total += pm.step(dx: 0.4, dy: 0).dx }
        XCTAssertEqual(total, 4)
    }

    func testAccelerationGrowsWithSpeedButIsBounded() {
        var pm = PointerMath(accelerationEnabled: true)
        let slow = pm.step(dx: 2, dy: 0).dx
        var fast = PointerMath(accelerationEnabled: true)
        let big = fast.step(dx: 40, dy: 0).dx
        XCTAssertGreaterThanOrEqual(slow, 2)
        XCTAssertGreaterThan(big, 40)
        XCTAssertLessThanOrEqual(big, 40 * 3)
    }

    func testMacAddressFormat() {
        // Mac Studio has en0 wired; on other machines this may be nil.
        if let mac = MacAddress.primaryEthernet() {
            XCTAssertEqual(mac.split(separator: ":").count, 6)
            XCTAssertEqual(mac, mac.lowercased())
        }
    }
}
```

- [ ] **Step 2: 失敗確認**

Run: `cd mac-companion && swift test 2>&1 | tail -5`
Expected: コンパイルエラー

- [ ] **Step 3: 実装**

```swift
// mac-companion/Sources/TrackpadCore/PointerMath.swift
import Foundation

public struct PointerMath: Sendable {
    public var accelerationEnabled: Bool
    private var residualX = 0.0
    private var residualY = 0.0

    public init(accelerationEnabled: Bool = true) { self.accelerationEnabled = accelerationEnabled }

    /// gain 1.0 at rest, rising linearly to 3.0 at 40 units/tick.
    private func gain(for magnitude: Double) -> Double {
        guard accelerationEnabled else { return 1 }
        return 1 + min(magnitude / 20, 2)
    }

    public mutating func step(dx: Double, dy: Double) -> (dx: Int, dy: Int) {
        let g = gain(for: (dx * dx + dy * dy).squareRoot())
        let x = dx * g + residualX
        let y = dy * g + residualY
        let ix = x.rounded()
        let iy = y.rounded()
        residualX = x - ix
        residualY = y - iy
        return (Int(ix), Int(iy))
    }
}
```

```swift
// mac-companion/Sources/TrackpadCore/MacAddress.swift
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
```

- [ ] **Step 4: テスト通過確認**

Run: `cd mac-companion && swift test 2>&1 | tail -5`
Expected: `Executed 27 tests, with 0 failures`

- [ ] **Step 5: Commit**

```bash
git add mac-companion
git commit -m "feat(mac): PointerMath acceleration/residual and Ethernet MAC lookup"
```

---

### Task 6: Companion アプリの殻（MenuBarExtra、AccessibilityGate、bundle スクリプト）

**Files:**
- Delete: `mac-companion/Sources/TrackpadCompanion/main.swift`
- Create: `mac-companion/Sources/TrackpadCompanion/CompanionApp.swift`, `AppState.swift`, `AccessibilityGate.swift`, `mac-companion/scripts/bundle-app.sh`

**Interfaces:**
- Produces: `@MainActor final class AppState: ObservableObject` with `@Published var status: String`, `@Published var pin: String?`, `@Published var connectedDeviceName: String?`, `@Published var devices: [PairedDevice]`, `@Published var accelerationEnabled: Bool`, `let pairingStore: PairingStore`, `func refreshDevices() async`, `func unpair(_ deviceId: String) async`。Task 7 の `Server` は `AppState` を受け取り状態を書く。

- [ ] **Step 1: AppState**

```swift
// mac-companion/Sources/TrackpadCompanion/AppState.swift
import Foundation
import TrackpadCore

@MainActor
final class AppState: ObservableObject {
    @Published var status: String = "起動中"
    @Published var pin: String?
    @Published var connectedDeviceName: String?
    @Published var devices: [PairedDevice] = []
    @Published var accelerationEnabled: Bool = UserDefaults.standard.object(forKey: "accelerationEnabled") as? Bool ?? true {
        didSet { UserDefaults.standard.set(accelerationEnabled, forKey: "accelerationEnabled") }
    }

    let pairingStore = PairingStore(persistence: FilePersistence(url: FilePersistence.defaultURL))
    let hostName = Host.current().localizedName ?? "Mac"
    let macAddr = MacAddress.primaryEthernet() ?? "00:00:00:00:00:00"

    func refreshDevices() async { devices = await pairingStore.devices() }

    func unpair(_ deviceId: String) async {
        await pairingStore.remove(deviceId: deviceId)
        await refreshDevices()
    }
}
```

- [ ] **Step 2: AccessibilityGate**

```swift
// mac-companion/Sources/TrackpadCompanion/AccessibilityGate.swift
import AppKit
import ApplicationServices

enum AccessibilityGate {
    /// Prompts the system dialog on first call when not trusted. Returns current trust state.
    @MainActor
    static func ensureTrusted() -> Bool {
        let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        let trusted = AXIsProcessTrustedWithOptions(opts)
        if !trusted {
            let alert = NSAlert()
            alert.messageText = "アクセシビリティ権限が必要です"
            alert.informativeText = "システム設定 → プライバシーとセキュリティ → アクセシビリティ で MacTrackpadCompanion を ON にしてから、アプリを再起動してください。"
            alert.addButton(withTitle: "システム設定を開く")
            alert.addButton(withTitle: "あとで")
            if alert.runModal() == .alertFirstButtonReturn,
               let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
                NSWorkspace.shared.open(url)
            }
        }
        return trusted
    }
}
```

- [ ] **Step 3: CompanionApp（Server は Task 7 で足すので、まだ起動しない）**

```swift
// mac-companion/Sources/TrackpadCompanion/CompanionApp.swift
import SwiftUI
import TrackpadCore

@main
struct CompanionApp: App {
    @StateObject private var state = AppState()

    var body: some Scene {
        MenuBarExtra("MacTrackpad", systemImage: "hand.point.up.left") {
            MenuContent(state: state)
        }
    }
}

struct MenuContent: View {
    @ObservedObject var state: AppState

    var body: some View {
        Text(state.status)
        if let name = state.connectedDeviceName { Text("接続中: \(name)") }
        if let pin = state.pin { Text("ペアリング PIN: \(pin)").font(.title2.monospacedDigit()) }
        Divider()
        Toggle("カーソル加速", isOn: $state.accelerationEnabled)
        Divider()
        if state.devices.isEmpty {
            Text("ペアリング済み端末なし")
        } else {
            ForEach(state.devices, id: \.deviceId) { d in
                Button("解除: \(d.name)") { Task { await state.unpair(d.deviceId) } }
            }
        }
        Divider()
        Button("終了") { NSApplication.shared.terminate(nil) }.keyboardShortcut("q")
    }
}
```

- [ ] **Step 4: bundle-app.sh**

```bash
cat > mac-companion/scripts/bundle-app.sh <<'EOF'
#!/bin/bash
# Builds TrackpadCompanion in release and wraps it into build/MacTrackpadCompanion.app
# with a fixed bundle identifier so the Accessibility (TCC) grant sticks across rebuilds.
set -euo pipefail
cd "$(dirname "$0")/.."
swift build -c release --product TrackpadCompanion
APP=build/MacTrackpadCompanion.app
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp .build/release/TrackpadCompanion "$APP/Contents/MacOS/MacTrackpadCompanion"
cat > "$APP/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>dev.eikichi.mactrackpad.companion</string>
  <key>CFBundleName</key><string>MacTrackpadCompanion</string>
  <key>CFBundleExecutable</key><string>MacTrackpadCompanion</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>0.1.0</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>LSUIElement</key><true/>
  <key>NSPrincipalClass</key><string>NSApplication</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>NSLocalNetworkUsageDescription</key><string>Android 端末からの接続を受け付けるために使います。</string>
  <key>NSBonjourServices</key><array><string>_mactrackpad._tcp</string></array>
</dict></plist>
PLIST
codesign --force --sign - --identifier dev.eikichi.mactrackpad.companion "$APP"
echo "built $APP"
EOF
chmod +x mac-companion/scripts/bundle-app.sh
rm mac-companion/Sources/TrackpadCompanion/main.swift
```

- [ ] **Step 5: ビルドと起動確認（手動）**

Run: `cd mac-companion && swift build 2>&1 | tail -3 && scripts/bundle-app.sh && open build/MacTrackpadCompanion.app`
Expected: ビルド成功。メニューバーに手のアイコンが出て、開くと「起動中」「カーソル加速」「ペアリング済み端末なし」「終了」が見える。`swift test` も引き続き通る。

- [ ] **Step 6: Commit**

```bash
git add mac-companion
git commit -m "feat(mac): menu bar app shell, accessibility prompt and .app bundling script"
```

---

### Task 7: `Server` / `Session` / `EventInjector`（WebSocket + Bonjour + CGEvent）

**Files:**
- Create: `mac-companion/Sources/TrackpadCompanion/Server.swift`, `Session.swift`, `EventInjector.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/CompanionApp.swift`（起動時に Accessibility チェックと Server 開始）

**Interfaces:**
- Consumes: `Message`, `PairingStore`, `SessionStateMachine`, `PointerMath`, `AppState`
- Produces: `final class Server` with `init(state: AppState)`, `func start()`。`@MainActor final class EventInjector` with `func handle(_ msg: Message)`

- [ ] **Step 1: EventInjector**

```swift
// mac-companion/Sources/TrackpadCompanion/EventInjector.swift
import AppKit
import CoreGraphics
import TrackpadCore

@MainActor
final class EventInjector {
    private var math: PointerMath
    private var leftDown = false
    private var rightDown = false

    init(accelerationEnabled: Bool) { math = PointerMath(accelerationEnabled: accelerationEnabled) }

    func setAcceleration(_ on: Bool) { math.accelerationEnabled = on }

    private var cursor: CGPoint { CGEvent(source: nil)?.location ?? .zero }

    /// CG coordinate space (origin top-left of main display). Keep the cursor on some screen.
    private func clamp(_ p: CGPoint) -> CGPoint {
        let mainHeight = NSScreen.screens.first?.frame.height ?? 0
        let rects = NSScreen.screens.map { s -> CGRect in
            CGRect(x: s.frame.origin.x, y: mainHeight - s.frame.origin.y - s.frame.height,
                   width: s.frame.width, height: s.frame.height)
        }
        if rects.contains(where: { $0.contains(p) }) { return p }
        // fall back: clamp into the nearest rect
        let r = rects.min(by: { $0.distance(to: p) < $1.distance(to: p) }) ?? .zero
        return CGPoint(x: min(max(p.x, r.minX), r.maxX - 1), y: min(max(p.y, r.minY), r.maxY - 1))
    }

    private func post(_ type: CGEventType, at p: CGPoint, button: CGMouseButton, clickCount: Int = 1) {
        guard let ev = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: p, mouseButton: button) else { return }
        ev.setIntegerValueField(.mouseEventClickState, value: Int64(clickCount))
        ev.post(tap: .cghidEventTap)
    }

    func handle(_ msg: Message) {
        switch msg {
        case let .mv(dx, dy):
            let d = math.step(dx: dx, dy: dy)
            let p = clamp(CGPoint(x: cursor.x + Double(d.dx), y: cursor.y + Double(d.dy)))
            if leftDown { post(.leftMouseDragged, at: p, button: .left) }
            else if rightDown { post(.rightMouseDragged, at: p, button: .right) }
            else { post(.mouseMoved, at: p, button: .left) }
        case let .click(button, count):
            let p = cursor
            for n in 1...max(count, 1) {
                post(button == .left ? .leftMouseDown : .rightMouseDown, at: p, button: button == .left ? .left : .right, clickCount: n)
                post(button == .left ? .leftMouseUp : .rightMouseUp, at: p, button: button == .left ? .left : .right, clickCount: n)
            }
        case let .btn(button, state):
            let p = cursor
            switch (button, state) {
            case (.left, .down): leftDown = true; post(.leftMouseDown, at: p, button: .left)
            case (.left, .up): leftDown = false; post(.leftMouseUp, at: p, button: .left)
            case (.right, .down): rightDown = true; post(.rightMouseDown, at: p, button: .right)
            case (.right, .up): rightDown = false; post(.rightMouseUp, at: p, button: .right)
            }
        default:
            break // scr/zoom/txt/key/wakeDisplay arrive in later phases
        }
    }

    /// Release any held buttons (called when a session drops).
    func releaseAll() {
        if leftDown { handle(.btn(button: .left, state: .up)) }
        if rightDown { handle(.btn(button: .right, state: .up)) }
    }
}

private extension CGRect {
    func distance(to p: CGPoint) -> CGFloat {
        let dx = max(minX - p.x, 0, p.x - maxX), dy = max(minY - p.y, 0, p.y - maxY)
        return (dx * dx + dy * dy).squareRoot()
    }
}
```

- [ ] **Step 2: Session**

```swift
// mac-companion/Sources/TrackpadCompanion/Session.swift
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

    init(connection: NWConnection, store: PairingStore, injector: EventInjector, state: AppState) {
        self.connection = connection
        self.store = store
        self.injector = injector
        self.state = state
        self.machine = SessionStateMachine(hostName: state.hostName, macAddr: state.macAddr)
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
                state.status = "待受中 (ポート 47800)"
            }
        }
    }
}
```

- [ ] **Step 3: Server**

```swift
// mac-companion/Sources/TrackpadCompanion/Server.swift
import Foundation
import Network
import TrackpadCore

final class Server: @unchecked Sendable {
    static let port: UInt16 = 47800
    static let serviceType = "_mactrackpad._tcp"

    private let state: AppState
    private let injector: EventInjector
    private var listener: NWListener?
    private var sessions: [String: Session] = [:]
    private let lock = NSLock()

    @MainActor
    init(state: AppState) {
        self.state = state
        self.injector = EventInjector(accelerationEnabled: state.accelerationEnabled)
    }

    @MainActor
    func start() {
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        let ws = NWProtocolWebSocket.Options()
        ws.autoReplyPing = true
        params.defaultProtocolStack.applicationProtocols.insert(ws, at: 0)
        do {
            let l = try NWListener(using: params, on: NWEndpoint.Port(rawValue: Self.port)!)
            let id = UserDefaults.standard.string(forKey: "serverId") ?? {
                let v = UUID().uuidString; UserDefaults.standard.set(v, forKey: "serverId"); return v
            }()
            l.service = NWListener.Service(name: state.hostName, type: Self.serviceType,
                                           txtRecord: NWTXTRecord(["v": "1", "id": id]))
            l.stateUpdateHandler = { [weak self] st in
                Task { @MainActor in
                    switch st {
                    case .ready: self?.state.status = "待受中 (ポート \(Self.port))"
                    case .failed(let e): self?.state.status = "エラー: \(e)"
                    default: break
                    }
                }
            }
            l.newConnectionHandler = { [weak self] conn in
                guard let self else { return }
                let session = Session(connection: conn, store: self.state.pairingStore, injector: self.injector, state: self.state)
                self.lock.withLock { self.sessions[session.id] = session }
                Task { await session.start() }
            }
            l.start(queue: .global(qos: .userInteractive))
            listener = l
        } catch {
            state.status = "起動失敗: \(error)"
        }
    }

    @MainActor
    func setAcceleration(_ on: Bool) { injector.setAcceleration(on) }
}
```

- [ ] **Step 4: CompanionApp に AppDelegate を足して起動**

`CompanionApp.swift` の `CompanionApp` を以下に置き換える（`MenuContent` はそのまま）。`MenuBarExtra` の `onAppear` はメニューを最初に開いたときにしか呼ばれないので、Server の起動は `applicationDidFinishLaunching` で行い、`AppState` は `AppDelegate` が保持する:

```swift
@main
struct CompanionApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        MenuBarExtra("MacTrackpad", systemImage: "hand.point.up.left") {
            MenuContent(state: delegate.state)
                .onChange(of: delegate.state.accelerationEnabled) { _, on in delegate.server?.setAcceleration(on) }
        }
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate, ObservableObject {
    let state = AppState()
    private(set) var server: Server?

    func applicationDidFinishLaunching(_ notification: Notification) {
        _ = AccessibilityGate.ensureTrusted()
        let s = Server(state: state)
        s.start()
        server = s
        Task { await state.refreshDevices() }
    }
}
```



- [ ] **Step 5: ビルド・Bonjour 広告の確認（手動）**

Run:
```bash
cd mac-companion && swift build 2>&1 | grep -E "error|warning: .*concurrency" ; scripts/bundle-app.sh && open build/MacTrackpadCompanion.app
sleep 2; timeout 3 dns-sd -B _mactrackpad._tcp local. || true
```
Expected: ビルドにエラーなし。アクセシビリティのダイアログが出る（許可後に再起動）。`dns-sd -B` の出力に Mac のホスト名で `_mactrackpad._tcp` が 1 行出る。メニューに「待受中 (ポート 47800)」。

- [ ] **Step 6: Commit**

```bash
git add mac-companion
git commit -m "feat(mac): WebSocket server with Bonjour, per-connection Session, CGEvent injector"
```

---

### Task 8: Android プロジェクト骨格と `Message` シリアライズ

**Files:**
- Create: `android-app/settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradlew` (wrapper), `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/{strings,themes}.xml`, `app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt`, `app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt`

**Interfaces:**
- Produces: `sealed class Message` (`Hello, PairPin, Pair, Paired, Ready, Err, Mv, Btn, Click, Scr, Zoom, Txt, Key, WakeDisplay, Ping, Pong`) と `object Wire { val json: Json; fun encode(m: Message): String; fun decode(s: String): Message }`

- [ ] **Step 1: Gradle wrapper と設定**

```bash
mkdir -p android-app/app/src/main/java/dev/eikichi/mactrackpad android-app/app/src/test/java/dev/eikichi/mactrackpad android-app/gradle
cd android-app
GRADLE_BIN=$(ls -d ~/.gradle/wrapper/dists/gradle-9.1.0-all/*/gradle-9.1.0/bin/gradle | head -1)
cat > settings.gradle.kts <<'EOF'
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "MacTrackpad"
include(":app")
EOF
cat > build.gradle.kts <<'EOF'
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
EOF
cat > gradle.properties <<'EOF'
org.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
EOF
cat > gradle/libs.versions.toml <<'EOF'
[versions]
agp = "9.0.1"
kotlin = "2.3.20"
composeBom = "2026.02.00"
activityCompose = "1.12.0"
lifecycle = "2.9.4"
coroutines = "1.10.2"
serialization = "1.9.0"
okhttp = "5.1.0"
datastore = "1.1.7"
junit = "4.13.2"

[libraries]
compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
compose-ui = { group = "androidx.compose.ui", name = "ui" }
compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
compose-material3 = { group = "androidx.compose.material3", name = "material3" }
compose-material-icons = { group = "androidx.compose.material", name = "material-icons-extended" }
activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycle" }
lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycle" }
coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "coroutines" }
coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }
serialization-json = { group = "org.jetbrains.kotlinx", name = "kotlinx-serialization-json", version.ref = "serialization" }
okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
datastore-preferences = { group = "androidx.datastore", name = "datastore-preferences", version.ref = "datastore" }
junit = { group = "junit", name = "junit", version.ref = "junit" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
EOF
cat > app/build.gradle.kts <<'EOF'
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.eikichi.mactrackpad"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.eikichi.mactrackpad"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.datastore.preferences)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
EOF
mkdir -p app/src/main/res/values
cat > app/src/main/res/values/strings.xml <<'EOF'
<resources>
    <string name="app_name">MacTrackpad</string>
</resources>
EOF
cat > app/src/main/res/values/themes.xml <<'EOF'
<resources>
    <style name="Theme.MacTrackpad" parent="android:Theme.Material.NoActionBar" />
</resources>
EOF
cat > app/src/main/AndroidManifest.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
    <uses-permission android:name="android.permission.CHANGE_WIFI_MULTICAST_STATE" />
    <uses-permission android:name="android.permission.VIBRATE" />

    <application
        android:allowBackup="false"
        android:label="@string/app_name"
        android:icon="@android:drawable/ic_menu_compass"
        android:theme="@style/Theme.MacTrackpad"
        android:usesCleartextTraffic="true">
        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:launchMode="singleTask"
            android:configChanges="orientation|screenSize|keyboardHidden"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
EOF
"$GRADLE_BIN" wrapper --gradle-version 9.1.0 --distribution-type all
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties
./gradlew :app:help --offline 2>&1 | tail -3 || ./gradlew :app:help 2>&1 | tail -3
cd ..
```

Expected: `BUILD SUCCESSFUL`。バージョン解決に失敗した場合（Compose BOM や activity-compose の該当バージョンが無い等）は、エラーに出た artifact について `https://developer.android.com/develop/ui/compose/bom/bom-mapping` または Maven Central で最新安定版を確認して `libs.versions.toml` を修正する。AGP 9 は Kotlin が組み込みなので `org.jetbrains.kotlin.android` プラグインは適用しない。

- [ ] **Step 2: 失敗するテスト**

```kotlin
// android-app/app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt
package dev.eikichi.mactrackpad.protocol

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MessageTest {
    private val fixtures = File("../../protocol/fixtures").takeIf { it.isDirectory } ?: File("../protocol/fixtures")

    @Test
    fun everyFixtureDecodesAndRoundTrips() {
        val files = fixtures.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertEquals(17, files.size)
        for (f in files) {
            val msg = Wire.decode(f.readText())
            val again = Wire.decode(Wire.encode(msg))
            assertEquals(f.name, msg, again)
        }
    }

    @Test
    fun helloOmitsNullTokenAndUsesTypeKey() {
        val json = Wire.encode(Message.Hello(deviceId = "d", name = "n"))
        val obj = Wire.json.parseToJsonElement(json) as JsonObject
        assertEquals("hello", obj["t"]!!.toString().trim('"'))
        assertEquals(setOf("t", "v", "deviceId", "name"), obj.keys)
    }

    @Test
    fun decodesSpecificMessages() {
        assertEquals(Message.Mv(3.5f, -2f), Wire.decode(File(fixtures, "mv.json").readText()))
        assertEquals(Message.Click("r", 2), Wire.decode(File(fixtures, "click.json").readText()))
        assertEquals(Message.Paired("deadbeef", "9c:76:0e:38:0d:8b", "Mac Studio"),
            Wire.decode(File(fixtures, "paired.json").readText()))
        assertTrue(Wire.decode("""{"t":"pong"}""") is Message.Pong)
    }

    @Test
    fun objectsEncodeAsBareType() {
        assertEquals("""{"t":"ping"}""", Wire.encode(Message.Ping))
    }
}
```

- [ ] **Step 3: 失敗確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -8`
Expected: コンパイルエラー（`Message`/`Wire` 未定義）

- [ ] **Step 4: Message.kt**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt
package dev.eikichi.mactrackpad.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
sealed class Message {
    @Serializable @SerialName("hello")
    data class Hello(val v: Int = 1, val deviceId: String, val name: String, val token: String? = null) : Message()

    @Serializable @SerialName("pairPin") data object PairPin : Message()

    @Serializable @SerialName("pair") data class Pair(val pin: String) : Message()

    @Serializable @SerialName("paired")
    data class Paired(val token: String, val macAddr: String, val hostName: String) : Message()

    @Serializable @SerialName("ready") data class Ready(val hostName: String) : Message()

    @Serializable @SerialName("err") data class Err(val code: String, val msg: String) : Message()

    @Serializable @SerialName("mv") data class Mv(val dx: Float, val dy: Float) : Message()

    /** b: "l" | "r", s: "d" | "u" */
    @Serializable @SerialName("btn") data class Btn(val b: String, val s: String) : Message()

    @Serializable @SerialName("click") data class Click(val b: String, val n: Int = 1) : Message()

    @Serializable @SerialName("scr") data class Scr(val dx: Float, val dy: Float) : Message()

    @Serializable @SerialName("zoom") data class Zoom(val s: Float) : Message()

    @Serializable @SerialName("txt") data class Txt(val s: String) : Message()

    @Serializable @SerialName("key") data class Key(val k: String, val mod: List<String> = emptyList()) : Message()

    @Serializable @SerialName("wakeDisplay") data object WakeDisplay : Message()

    @Serializable @SerialName("ping") data object Ping : Message()

    @Serializable @SerialName("pong") data object Pong : Message()
}

object Wire {
    val json = Json {
        classDiscriminator = "t"
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(m: Message): String = json.encodeToString(Message.serializer(), m)
    fun decode(s: String): Message = json.decodeFromString(Message.serializer(), s)
}
```

- [ ] **Step 5: テスト通過確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -8`
Expected: `BUILD SUCCESSFUL`、4 tests passed（`app/build/reports/tests/testDebugUnitTest/index.html` で確認可）

- [ ] **Step 6: Commit**

```bash
git add android-app
git commit -m "feat(android): Gradle project skeleton and Message serialization verified against fixtures"
```

---

### Task 9: `GestureInterpreter`（Phase 1: 1本指の移動とタップのみ）

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt`, `android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  sealed interface TrackpadAction { data class Move(val dx: Float, val dy: Float); data class Click(val button: String /* "l"|"r" */, val count: Int = 1) }
  class GestureInterpreter(val tapTimeoutMs: Long = 200, val tapSlopPx: Float) {
      fun onDown(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction>
      fun onMove(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction>
      fun onUp(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction>
      fun onCancel(): List<TrackpadAction>
  }
  ```
  Phase 2 でこのクラスに 2 本指・ダブルタップドラッグを足す。

- [ ] **Step 1: 失敗するテスト**

```kotlin
// android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt
package dev.eikichi.mactrackpad.gesture

import org.junit.Assert.assertEquals
import org.junit.Test

class GestureInterpreterTest {
    private fun gi() = GestureInterpreter(tapTimeoutMs = 200, tapSlopPx = 10f)

    @Test
    fun dragEmitsRelativeMoves() {
        val g = gi()
        assertEquals(emptyList<TrackpadAction>(), g.onDown(0, 100f, 100f, 0))
        assertEquals(listOf(TrackpadAction.Move(5f, -3f)), g.onMove(0, 105f, 97f, 16))
        assertEquals(listOf(TrackpadAction.Move(10f, 0f)), g.onMove(0, 115f, 97f, 32))
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 115f, 97f, 300))
    }

    @Test
    fun quickStillTapIsLeftClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onMove(0, 103f, 101f, 50)
        assertEquals(listOf(TrackpadAction.Click("l", 1)), g.onUp(0, 103f, 101f, 120))
    }

    @Test
    fun slowTouchIsNotClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 100f, 100f, 250))
    }

    @Test
    fun movedTouchIsNotClickEvenIfQuick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onMove(0, 120f, 100f, 50)
        g.onMove(0, 100f, 100f, 80) // back to start; slop is measured as max excursion
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 100f, 100f, 100))
    }

    @Test
    fun smallJitterWithinSlopStillEmitsMovesButClicksOnUp() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(listOf(TrackpadAction.Move(2f, 2f)), g.onMove(0, 2f, 2f, 10))
        assertEquals(listOf(TrackpadAction.Click("l", 1)), g.onUp(0, 2f, 2f, 50))
    }

    @Test
    fun secondPointerIsIgnoredInPhase1() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onDown(1, 50f, 50f, 5))
        assertEquals(emptyList<TrackpadAction>(), g.onMove(1, 60f, 50f, 10))
        assertEquals(listOf(TrackpadAction.Move(1f, 0f)), g.onMove(0, 1f, 0f, 12))
    }

    @Test
    fun cancelResetsWithoutClick() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onCancel())
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 0f, 0f, 10))
    }
}
```

- [ ] **Step 2: 失敗確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -8`
Expected: コンパイルエラー

- [ ] **Step 3: 実装**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt
package dev.eikichi.mactrackpad.gesture

import kotlin.math.hypot
import kotlin.math.max

sealed interface TrackpadAction {
    data class Move(val dx: Float, val dy: Float) : TrackpadAction
    data class Click(val button: String, val count: Int = 1) : TrackpadAction
}

/**
 * Pure touch → trackpad action state machine. Coordinates are pixels; the caller converts
 * emitted deltas to dp/sensitivity before sending. Phase 1 handles one pointer only.
 */
class GestureInterpreter(
    val tapTimeoutMs: Long = 200,
    val tapSlopPx: Float,
) {
    private var activeId: Int? = null
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var maxExcursion = 0f

    fun onDown(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (activeId != null) return emptyList()
        activeId = pointerId
        downTime = timeMs
        downX = x; downY = y
        lastX = x; lastY = y
        maxExcursion = 0f
        return emptyList()
    }

    fun onMove(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (pointerId != activeId) return emptyList()
        val dx = x - lastX
        val dy = y - lastY
        lastX = x; lastY = y
        maxExcursion = max(maxExcursion, hypot(x - downX, y - downY))
        if (dx == 0f && dy == 0f) return emptyList()
        return listOf(TrackpadAction.Move(dx, dy))
    }

    fun onUp(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        if (pointerId != activeId) return emptyList()
        activeId = null
        val isTap = timeMs - downTime < tapTimeoutMs && maxExcursion <= tapSlopPx
        return if (isTap) listOf(TrackpadAction.Click("l", 1)) else emptyList()
    }

    fun onCancel(): List<TrackpadAction> {
        activeId = null
        return emptyList()
    }
}
```

- [ ] **Step 4: テスト通過確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -8`
Expected: `BUILD SUCCESSFUL`、11 tests passed

- [ ] **Step 5: Commit**

```bash
git add android-app
git commit -m "feat(android): GestureInterpreter for single-finger move and tap-to-click"
```

---

### Task 10: `PairingRepository` / `Discovery` / `ConnectionManager`

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/PairingRepository.kt`, `Discovery.kt`, `ConnectionManager.kt`, `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/MoveCoalescerTest.kt`

**Interfaces:**
- Consumes: `Message`, `Wire`
- Produces:
  ```kotlin
  data class Pairing(val host: String, val port: Int, val token: String, val macAddr: String, val hostName: String)
  class PairingRepository(context) { val pairing: Flow<Pairing?>; suspend fun save(p: Pairing); suspend fun clear(); val deviceId: Flow<String> }
  data class DiscoveredMac(val name: String, val host: String, val port: Int)
  class Discovery(context) { val services: StateFlow<List<DiscoveredMac>>; fun start(); fun stop() }
  sealed interface ConnectionState { Disconnected(reason: String?); Connecting(host); Pairing(host); Connected(hostName) }
  class MoveCoalescer { fun add(dx, dy); fun drain(): Pair<Float,Float>? }
  class ConnectionManager(scope, repo, deviceName) {
      val state: StateFlow<ConnectionState>
      fun connect(host: String, port: Int, token: String?)
      fun submitPin(pin: String)
      fun move(dx: Float, dy: Float)      // coalesced 8ms
      fun send(m: Message)
      fun disconnect()
  }
  ```

- [ ] **Step 1: MoveCoalescer のテスト（純粋ロジック部分）**

```kotlin
// android-app/app/src/test/java/dev/eikichi/mactrackpad/net/MoveCoalescerTest.kt
package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveCoalescerTest {
    @Test
    fun sumsAndDrains() {
        val c = MoveCoalescer()
        assertNull(c.drain())
        c.add(1f, 2f); c.add(0.5f, -1f)
        assertEquals(1.5f to 1f, c.drain())
        assertNull(c.drain())
    }
}
```

- [ ] **Step 2: 失敗確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -8`
Expected: コンパイルエラー

- [ ] **Step 3: 実装（4 ファイル）**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/net/PairingRepository.kt
package dev.eikichi.mactrackpad.net

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("pairing")

data class Pairing(val host: String, val port: Int, val token: String, val macAddr: String, val hostName: String)

class PairingRepository(private val context: Context) {
    private object K {
        val host = stringPreferencesKey("host")
        val port = intPreferencesKey("port")
        val token = stringPreferencesKey("token")
        val macAddr = stringPreferencesKey("macAddr")
        val hostName = stringPreferencesKey("hostName")
        val deviceId = stringPreferencesKey("deviceId")
    }

    val pairing: Flow<Pairing?> = context.dataStore.data.map { p ->
        val host = p[K.host] ?: return@map null
        val token = p[K.token] ?: return@map null
        Pairing(host, p[K.port] ?: 47800, token, p[K.macAddr] ?: "", p[K.hostName] ?: host)
    }

    suspend fun deviceId(): String {
        val existing = context.dataStore.data.first()[K.deviceId]
        if (existing != null) return existing
        val id = UUID.randomUUID().toString()
        context.dataStore.edit { it[K.deviceId] = id }
        return id
    }

    suspend fun save(p: Pairing) = context.dataStore.edit {
        it[K.host] = p.host; it[K.port] = p.port; it[K.token] = p.token
        it[K.macAddr] = p.macAddr; it[K.hostName] = p.hostName
    }

    suspend fun updateHost(host: String, port: Int) = context.dataStore.edit {
        it[K.host] = host; it[K.port] = port
    }

    suspend fun clear() = context.dataStore.edit {
        it.remove(K.host); it.remove(K.port); it.remove(K.token); it.remove(K.macAddr); it.remove(K.hostName)
    }
}
```

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/net/Discovery.kt
package dev.eikichi.mactrackpad.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class DiscoveredMac(val name: String, val host: String, val port: Int)

/** Browses `_mactrackpad._tcp` via NsdManager and resolves each service to host:port. */
class Discovery(context: Context) {
    companion object { const val SERVICE_TYPE = "_mactrackpad._tcp."; private const val TAG = "Discovery" }

    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _services = MutableStateFlow<List<DiscoveredMac>>(emptyList())
    val services: StateFlow<List<DiscoveredMac>> = _services
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "start failed $code"); listener = null }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, code: Int) { Log.w(TAG, "resolve failed $code") }
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = i.host?.hostAddress ?: return
                        val entry = DiscoveredMac(i.serviceName, host, i.port)
                        _services.update { list -> (list.filter { it.name != entry.name } + entry).sortedBy { it.name } }
                    }
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                _services.update { list -> list.filter { it.name != info.serviceName } }
            }
        }
        listener = l
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        _services.value = emptyList()
    }
}
```

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt
package dev.eikichi.mactrackpad.net

import android.util.Log
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.math.min

sealed interface ConnectionState {
    data class Disconnected(val reason: String? = null) : ConnectionState
    data class Connecting(val host: String) : ConnectionState
    data class Pairing(val host: String) : ConnectionState
    data class Connected(val hostName: String) : ConnectionState
}

/** Accumulates cursor deltas between flushes so the wire sees at most one `mv` per tick. */
class MoveCoalescer {
    private var dx = 0f
    private var dy = 0f
    private var dirty = false

    @Synchronized fun add(x: Float, y: Float) { dx += x; dy += y; dirty = true }

    @Synchronized fun drain(): Pair<Float, Float>? {
        if (!dirty) return null
        val r = dx to dy
        dx = 0f; dy = 0f; dirty = false
        return r
    }
}

class ConnectionManager(
    private val scope: CoroutineScope,
    private val repo: PairingRepository,
    private val deviceName: String,
) {
    companion object { private const val TAG = "Conn"; const val FLUSH_MS = 8L; const val PING_MS = 5000L }

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected())
    val state: StateFlow<ConnectionState> = _state

    private var socket: WebSocket? = null
    private var target: Triple<String, Int, String?>? = null   // host, port, token
    private var reconnectJob: Job? = null
    private var flushJob: Job? = null
    private var pingJob: Job? = null
    private var missedPongs = 0
    private var backoffMs = 1000L
    private var userDisconnected = false
    private val coalescer = MoveCoalescer()

    fun connect(host: String, port: Int, token: String?) {
        userDisconnected = false
        target = Triple(host, port, token)
        reconnectJob?.cancel()
        open()
    }

    private fun open() {
        val (host, port, token) = target ?: return
        socket?.cancel()
        _state.value = ConnectionState.Connecting(host)
        val req = Request.Builder().url("ws://$host:$port/").build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                scope.launch {
                    val id = repo.deviceId()
                    ws.send(Wire.encode(Message.Hello(deviceId = id, name = deviceName, token = token)))
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val msg = runCatching { Wire.decode(text) }.getOrElse { Log.w(TAG, "bad msg $text"); return }
                scope.launch { handle(msg, host, port) }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "failure", t)
                onClosed("接続失敗: ${t.message}")
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) { ws.close(1000, null) }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) { onClosed(reason.ifEmpty { null }) }
        })
    }

    private suspend fun handle(msg: Message, host: String, port: Int) {
        when (msg) {
            is Message.PairPin -> _state.value = ConnectionState.Pairing(host)
            is Message.Paired -> {
                repo.save(Pairing(host, port, msg.token, msg.macAddr, msg.hostName))
                target = Triple(host, port, msg.token)
                onReady(msg.hostName)
            }
            is Message.Ready -> onReady(msg.hostName)
            is Message.Err -> {
                if (msg.code == "badToken") { repo.clear(); target = null }
                _state.value = ConnectionState.Disconnected("${msg.code}: ${msg.msg}")
                if (msg.code != "badPin") { userDisconnected = msg.code == "badToken"; socket?.close(1000, null) }
                else _state.value = ConnectionState.Pairing(host)
            }
            is Message.Ping -> socket?.send(Wire.encode(Message.Pong))
            is Message.Pong -> missedPongs = 0
            else -> {}
        }
    }

    private fun onReady(hostName: String) {
        backoffMs = 1000
        missedPongs = 0
        _state.value = ConnectionState.Connected(hostName)
        flushJob?.cancel()
        flushJob = scope.launch {
            while (isActive) {
                delay(FLUSH_MS)
                coalescer.drain()?.let { (dx, dy) -> socket?.send(Wire.encode(Message.Mv(dx, dy))) }
            }
        }
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) {
                delay(PING_MS)
                if (++missedPongs > 2) { socket?.cancel(); return@launch }
                socket?.send(Wire.encode(Message.Ping))
            }
        }
    }

    private fun onClosed(reason: String?) {
        flushJob?.cancel(); pingJob?.cancel()
        socket = null
        if (_state.value !is ConnectionState.Disconnected) _state.value = ConnectionState.Disconnected(reason)
        if (!userDisconnected && target?.third != null) scheduleReconnect()
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(backoffMs)
            backoffMs = min(backoffMs * 2, 10_000)
            if (!userDisconnected) open()
        }
    }

    fun submitPin(pin: String) { socket?.send(Wire.encode(Message.Pair(pin))) }

    fun move(dx: Float, dy: Float) { if (_state.value is ConnectionState.Connected) coalescer.add(dx, dy) }

    fun send(m: Message) { if (_state.value is ConnectionState.Connected) socket?.send(Wire.encode(m)) }

    fun disconnect() {
        userDisconnected = true
        reconnectJob?.cancel()
        socket?.close(1000, "bye")
        onClosed(null)
    }
}
```

- [ ] **Step 4: テスト通過とコンパイル確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -8`
Expected: `BUILD SUCCESSFUL`、12 tests passed

- [ ] **Step 5: Commit**

```bash
git add android-app
git commit -m "feat(android): pairing repository, NSD discovery and WebSocket ConnectionManager"
```

---

### Task 11: UI（PairingScreen / TrackpadScreen / MainActivity）と実機での疎通

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/PairingScreen.kt`, `ui/TrackpadScreen.kt`, `MainActivity.kt`, `AppViewModel.kt`

**Interfaces:**
- Consumes: `ConnectionManager`, `Discovery`, `PairingRepository`, `GestureInterpreter`, `Message`

- [ ] **Step 1: AppViewModel**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt
package dev.eikichi.mactrackpad

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.eikichi.mactrackpad.net.ConnectionManager
import dev.eikichi.mactrackpad.net.Discovery
import dev.eikichi.mactrackpad.net.Pairing
import dev.eikichi.mactrackpad.net.PairingRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = PairingRepository(app)
    val discovery = Discovery(app)
    val connection = ConnectionManager(viewModelScope, repo, "${Build.MANUFACTURER} ${Build.MODEL}")
    val pairing = repo.pairing.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Reconnect to the saved Mac if we have one. */
    fun autoConnect() {
        viewModelScope.launch {
            val p: Pairing = pairing.value ?: return@launch
            connection.connect(p.host, p.port, p.token)
        }
    }

    fun unpair() {
        viewModelScope.launch { connection.disconnect(); repo.clear() }
    }

    override fun onCleared() { discovery.stop() }
}
```

- [ ] **Step 2: PairingScreen**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/PairingScreen.kt
package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.net.DiscoveredMac

@Composable
fun PairingScreen(
    services: List<DiscoveredMac>,
    state: ConnectionState,
    onStartDiscovery: () -> Unit,
    onConnect: (host: String, port: Int) -> Unit,
    onSubmitPin: (String) -> Unit,
) {
    var manualHost by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { onStartDiscovery() }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Mac に接続", style = MaterialTheme.typography.headlineSmall)
        Text(
            when (state) {
                is ConnectionState.Disconnected -> state.reason ?: "未接続"
                is ConnectionState.Connecting -> "接続中: ${state.host}"
                is ConnectionState.Pairing -> "Mac のメニューバーに表示された PIN を入力"
                is ConnectionState.Connected -> "接続済み"
            }
        )
        if (state is ConnectionState.Pairing) {
            OutlinedTextField(
                value = pin, onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pin = it },
                label = { Text("6 桁 PIN") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            Button(onClick = { onSubmitPin(pin) }, enabled = pin.length == 6) { Text("ペアリング") }
        } else {
            Text("検出された Mac", style = MaterialTheme.typography.titleMedium)
            if (services.isEmpty()) Text("検索中… 同じ Wi-Fi に接続し、Mac 側アプリが起動しているか確認してください")
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(services) { s ->
                    ListItem(
                        headlineContent = { Text(s.name) },
                        supportingContent = { Text("${s.host}:${s.port}") },
                        trailingContent = { Button(onClick = { onConnect(s.host, s.port) }) { Text("接続") } },
                    )
                }
            }
            HorizontalDivider()
            OutlinedTextField(value = manualHost, onValueChange = { manualHost = it },
                label = { Text("手動: IP アドレス") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = { onConnect(manualHost.trim(), 47800) }, enabled = manualHost.isNotBlank()) { Text("IP で接続") }
        }
    }
}
```

- [ ] **Step 3: TrackpadScreen**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt
package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.gesture.GestureInterpreter
import dev.eikichi.mactrackpad.gesture.TrackpadAction
import dev.eikichi.mactrackpad.net.ConnectionState
import dev.eikichi.mactrackpad.protocol.Message

@Composable
fun TrackpadScreen(
    state: ConnectionState,
    hostName: String,
    sensitivity: Float,
    onMove: (dx: Float, dy: Float) -> Unit,
    onSend: (Message) -> Unit,
    onUnpair: () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val interpreter = remember { GestureInterpreter(tapSlopPx = with(density) { 10.dp.toPx() }) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                when (state) {
                    is ConnectionState.Connected -> "● $hostName"
                    is ConnectionState.Connecting -> "○ 接続中…"
                    else -> "○ 未接続（再接続中）"
                },
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onUnpair) { Text("ペアリング解除") }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.large)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val t = System.currentTimeMillis()
                            val actions = mutableListOf<TrackpadAction>()
                            for (c in ev.changes) {
                                val id = c.id.value.toInt()
                                val p = c.position
                                when {
                                    ev.type == PointerEventType.Press && c.pressed -> actions += interpreter.onDown(id, p.x, p.y, t)
                                    ev.type == PointerEventType.Release && !c.pressed -> actions += interpreter.onUp(id, p.x, p.y, t)
                                    ev.type == PointerEventType.Move -> actions += interpreter.onMove(id, p.x, p.y, t)
                                }
                                c.consume()
                            }
                            for (a in actions) when (a) {
                                is TrackpadAction.Move -> {
                                    val k = sensitivity / density.density
                                    onMove(a.dx * k, a.dy * k)
                                }
                                is TrackpadAction.Click -> {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSend(Message.Click(a.button, a.count))
                                }
                            }
                        }
                    }
                },
        )
    }
}
```

- [ ] **Step 4: MainActivity**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt
package dev.eikichi.mactrackpad

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eikichi.mactrackpad.ui.PairingScreen
import dev.eikichi.mactrackpad.ui.TrackpadScreen

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme {
                Surface {
                    val pairing by vm.pairing.collectAsStateWithLifecycle()
                    val state by vm.connection.state.collectAsStateWithLifecycle()
                    val services by vm.discovery.services.collectAsStateWithLifecycle()
                    if (pairing == null) {
                        PairingScreen(
                            services = services,
                            state = state,
                            onStartDiscovery = { vm.discovery.start() },
                            onConnect = { host, port -> vm.connection.connect(host, port, null) },
                            onSubmitPin = { vm.connection.submitPin(it) },
                        )
                    } else {
                        TrackpadScreen(
                            state = state,
                            hostName = pairing!!.hostName,
                            sensitivity = 1.0f,
                            onMove = vm.connection::move,
                            onSend = vm.connection::send,
                            onUnpair = vm::unpair,
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.autoConnect()
    }

    override fun onStop() {
        super.onStop()
        vm.discovery.stop()
    }
}
```

- [ ] **Step 5: ビルドしてインストール**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest :app:installDebug 2>&1 | tail -5`
Expected: `BUILD SUCCESSFUL`。実機が `adb devices` に見えていること（見えていなければ USB 接続または `adb connect <ip>:5555`）。

- [ ] **Step 6: 実機で疎通確認（手動）**

1. Mac: `open mac-companion/build/MacTrackpadCompanion.app`、アクセシビリティ許可済みであること
2. Android: アプリを開く → 検出一覧に Mac 名が出る → 「接続」
3. Mac のメニューバーアイコンを開くと「ペアリング PIN: 123456」のような 6 桁が出る
4. Android に PIN を入力 → 「ペアリング」 → トラックパッド画面に切り替わり「● <Mac名>」
5. 指でなぞるとカーソルが動く。タップで左クリック（Finder のアイコンが選択される）
6. アプリを閉じて再度開く → PIN なしで自動接続される（`ready`）
7. Mac のメニューで「解除: <端末名>」→ Android 側で「ペアリング解除」→ 再度 PIN ペアリングできる

うまくいかない場合: `adb logcat -s Conn Discovery` で Android 側ログ、Mac 側は `log stream --predicate 'process == "MacTrackpadCompanion"'`。

- [ ] **Step 7: Commit**

```bash
git add android-app
git commit -m "feat(android): pairing and trackpad screens, end-to-end cursor move and tap"
```

---

### Task 12: 手動テストチェックリストと README 更新

**Files:**
- Create: `docs/manual-testing.md`
- Modify: `README.md`（Wake-on-LAN 前提条件の節を追加）

- [ ] **Step 1: manual-testing.md**

```bash
cat > docs/manual-testing.md <<'EOF'
# 手動テストチェックリスト

各フェーズ完了時に実機で確認する。Mac 側: `cd mac-companion && scripts/bundle-app.sh && open build/MacTrackpadCompanion.app`。Android 側: `cd android-app && ./gradlew :app:installDebug`。

## Phase 1: 疎通

- [ ] Mac アプリ初回起動でアクセシビリティ権限のダイアログが出る。許可して再起動するとダイアログが出ない
- [ ] `dns-sd -B _mactrackpad._tcp local.` に Mac が 1 件出る
- [ ] メニューバーに「待受中 (ポート 47800)」
- [ ] Android の検出一覧に Mac 名と IP が出る（Wi-Fi 同一セグメント）
- [ ] 「接続」→ Mac メニューに 6 桁 PIN が出る → Android で入力 → トラックパッド画面へ
- [ ] 間違った PIN を 1 回入れると「badPin: wrong pin」が出て再入力できる。3 回で切断される
- [ ] 1 本指でなぞるとカーソルが滑らかに動く（極端な遅延・飛びがない）
- [ ] タップで左クリックが入る（Finder のアイコン選択）。タップ時に軽い振動
- [ ] 画面端まで動かしてもカーソルが画面外に消えない
- [ ] アプリを再起動すると PIN なしで自動接続される
- [ ] Mac アプリを終了 → Android が「未接続（再接続中）」→ Mac アプリ起動で自動復帰
- [ ] Mac メニューで端末を「解除」→ Android が badToken で切断され、ペアリング画面に戻る
- [ ] 手動 IP 入力でも接続できる
- [ ] 操作中に Android の画面が消灯しない
EOF
```

- [ ] **Step 2: README に Wake-on-LAN 前提と現状フェーズを追記**

`README.md` の末尾に追加:

```markdown
## Wake-on-LAN の前提（Phase 4 で使用）
- システム設定 → エネルギー → 「ネットワークアクセスによるスリープ解除」を ON
- Mac Studio は有線 Ethernet で接続する（Wi-Fi 経由の WoL は Apple Silicon で不安定）
- Mac の IP はルータの DHCP 予約などで固定することを推奨

## 進捗
- [x] Phase 1: Bonjour 検出 → PIN ペアリング → カーソル移動と左クリック
- [ ] Phase 2: ジェスチャ一式 + ボリュームボタンクリック
- [ ] Phase 3: キーボード（システム IME 経由 + 特殊キー）
- [ ] Phase 4: Wake-on-LAN + ディスプレイ復帰
- [ ] Phase 5: 設定画面、再接続の堅牢化、ログイン項目
- [ ] Phase 6: UDP、自前フリック、ピンチズーム
```

- [ ] **Step 3: Commit**

```bash
git add docs/manual-testing.md README.md
git commit -m "docs: phase 1 manual test checklist and WoL prerequisites"
```

---

## Self-Review（作成時に実施済み）

- **Spec coverage（Phase 1 範囲）**: monorepo 構成 ✔ Task 1/2/8、プロトコル定義と fixtures ✔ Task 1、Message 両側 ✔ Task 2/8、PairingStore/PIN/トークン ✔ Task 3、SessionStateMachine ✔ Task 4、PointerMath/MacAddress ✔ Task 5、MenuBarExtra/AccessibilityGate/bundle ✔ Task 6、Server/Session/EventInjector/Bonjour/ping ✔ Task 7、GestureInterpreter（移動・タップ）✔ Task 9、Discovery/ConnectionManager/再接続/mv 合算 ✔ Task 10、UI/KEEP_SCREEN_ON/ハプティクス ✔ Task 11、manual-testing ✔ Task 12。ログイン項目・設定画面・ペアリング解除以外のメニュー機能は Phase 5。
- **Type consistency**: `Message.click(button:count:)` / `Message.Click(b, n)`、`PairingError` の 3 ケース、`SessionInput.pinRejected(PairingError)`、`ConnectionManager.connect(host, port, token)` を各 Task で統一。
- **既知の要調整点**: Task 8 のライブラリバージョンは解決失敗時に修正する手順を記載。Task 7 の `Session.receiveLoop` は `NWConnection.receiveMessage` の 1 メッセージ = 1 フレーム前提（WebSocket プロトコルスタックがフレーム境界を保証）。
