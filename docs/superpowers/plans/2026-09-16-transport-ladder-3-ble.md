# Transport Ladder 3/3: BLE 段の追加 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Wi-Fi と独立した第二の経路として BLE 段を追加する。Mac が BLE ペリフェラルになり、Android がセントラルとして繋ぎ、UDP と同じデータグラム(`mv` / `scr` / `ping`、sid 付き JSON)を BLE で運ぶ。ラダーが `UDP > BLE > WS` で自動的に切り替える。

**Architecture:** Mac 側は `CBPeripheralManager` で 1 サービス(`inbox` = Write Without Response、`outbox` = Notify)を常時アドバタイズし、受けたバイト列を既存の `UdpGate.classify` に通して UDP と同じ注入パイプに流す。`ready` に `bleId` を載せて Android に「どの Mac を探すか」を伝える。Android 側は `BleChannel`(`MoveTransport` 実装)がスキャン → 接続 → MTU 247 → 通知購読を行い、`ConnectionManager` が UDP と同じハートビート/ラダー報告で BLE 段を管理する。ラダーは段ごとの `forget(tier)` を持ち、UDP のトグルが BLE の状態を消さないようにする。設定に「Bluetooth を使う」トグル(既定 OFF)を追加し、ON にした時点で実行時権限を要求する。

**Tech Stack:** Swift / CoreBluetooth(Mac、macOS 14+)、Kotlin / Android BLE(`BluetoothLeScanner`, `BluetoothGatt`、minSdk 26 / targetSdk 36)、Coroutines、JUnit4 / XCTest。

**Spec:** `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §5(BLE 段)、§4(ラダー)、§8(テスト)。

## Global Constraints

- BLE のデータグラムは UDP と同じバイト列(`UdpCodec` の出力、`sid` 付き JSON)。Mac 側は `UdpGate.classify` を共用し、BLE 専用の解釈コードを書かない(spec §5.1)。
- `sid` は 128 bit の乱数(`UUID` の hex 32 桁、`Session.swift:7`)。spec §5.3 の「64 bit 以上」を満たすので変更しない。
- BLE のボンディング(OS のペアリング画面)は使わない。認証は sid のみ(spec §5.3)。
- Mac は `bleId`(起動ごとにランダムな 8 桁 hex)を生成し、アドバタイズのローカル名 `MT-<bleId>` と `ready.bleId` の両方に載せる。Android は WS 認証後に、その名前とサービス UUID の両方に一致する端末だけに繋ぐ(spec §5.2)。
- UUID(PROTOCOL.md に記載、両側で同じ定数):
  - service `7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a`
  - inbox `7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a`(Write Without Response、Android → Mac)
  - outbox `7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a`(Notify、Mac → Android、`{"t":"pong"}` のみ)
  - CCCD `00002902-0000-1000-8000-00805f9b34fb`
- 接続パラメータ(spec §5.4): 接続後に MTU 247 を要求。待機中 `CONNECTION_PRIORITY_LOW_POWER`、BLE が現役段になったら `CONNECTION_PRIORITY_HIGH`、外れたら `LOW_POWER`。
- ライフサイクル(spec §5.5): WS セッション確立後、設定 ON かつ権限ありで開始。WS セッション終了で BLE も切る。BLE が切れたら段を `Down` にし、設定 ON の間は 1s→10s の指数バックオフで再接続。
- 設定文言は **「ONにするとWi-Fiの電波が弱い時でもスムーズに操作できることがあります」**(spec §5.6、ユーザー指定。技術用語を出さない)。既定 OFF。ON にした時点で権限要求、拒否 / Bluetooth OFF / BLE 非対応なら OFF に戻して理由を表示。
- 権限: API 31+ は `BLUETOOTH_SCAN`(`neverForLocation`)と `BLUETOOTH_CONNECT` の実行時権限。API 26〜30 は `BLUETOOTH` / `BLUETOOTH_ADMIN`(通常権限)+ スキャンに `ACCESS_FINE_LOCATION`(実行時権限)。
- Mac の `Info.plist` に `NSBluetoothAlwaysUsageDescription` を追加(`scripts/bundle-app.sh` が生成)。
- ブランチ 2 の最終レビューが挙げた前提事項をこのブランチで解消する: (1) `ladder.reset()` を UDP 専用のリセットに使わない(段ごとの `forget`)、(2) 段の鮮度: teardown 時に `forget`、(3) `activeTransport()` の `Tier.BLE`、flush 間隔は現役の段が UDP/BLE なら 8 ms、(4) 段ごとの `TransportHealth`、(5) `kick()` の早期 probe は全段に。
- `ConnectionManager` の可変状態はすべて `conn` に閉じ込める。BLE のコールバック(Binder スレッド)は必ず `scope.launch(conn)` で乗り換えてから状態に触る。
- ヘッダー表示は既存の `Tier.BLE → Bluetooth マーク(色付き)` のまま。文字ラベルは出さない。
- コミットメッセージ末尾に必ず付ける(空行のあと、別々の行に、モデル名を差し替えない):
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_012twCTFgeKaxgxAdXH47Dr9
  ```
- テスト: Android `cd android-app && ./gradlew :app:testDebugUnitTest`、Mac `cd mac-companion && swift test`。worktree では `android-app/local.properties` を main からコピーする。
- **エミュレータは BLE を使えない。** BLE の動作確認は実機(XIG04)+ Mac Studio でのみ行う。

---

### Task 1: プロトコル — `ready.bleId` と BLE セクション

**Files:**
- Modify: `mac-companion/Sources/TrackpadCore/Message.swift:11`, `:28`, `:56-57`, `:86-88`
- Modify: `mac-companion/Sources/TrackpadCore/SessionStateMachine.swift:34-41`, `:84`
- Modify: `mac-companion/Tests/TrackpadCoreTests/MessageTests.swift:39-45`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt:19`
- Modify: `android-app/app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt:46-50`
- Create: `protocol/fixtures/ready_ble.json`
- Modify: `protocol/PROTOCOL.md:14`, 末尾に BLE セクション追加

**Interfaces:**
- Produces: Swift `Message.ready(hostName: String, udpSid: String?, bleId: String?)`、`SessionStateMachine(hostName:macAddr:udpSid:bleId:)`; Kotlin `Message.Ready(hostName, udpSid: String? = null, bleId: String? = null)`

- [ ] **Step 1: fixture**

`protocol/fixtures/ready_ble.json`:
```json
{"t":"ready","hostName":"Mac Studio","udpSid":"0123456789abcdef0123456789abcdef","bleId":"a1b2c3d4"}
```

- [ ] **Step 2: Mac の失敗するテスト**

`MessageTests.swift` の `ready` テストの末尾(`XCTAssertNil(obj?["udpSid"])` の後)に追加:

```swift
        XCTAssertEqual(try Message.decode(try Fixtures.load("ready_ble")),
                       .ready(hostName: "Mac Studio", udpSid: "0123456789abcdef0123456789abcdef", bleId: "a1b2c3d4"))
        let withBle = try Message.decode(Data(#"{"t":"ready","hostName":"X","bleId":"deadbeef"}"#.utf8))
        XCTAssertEqual(withBle, .ready(hostName: "X", udpSid: nil, bleId: "deadbeef"))
        let round = try JSONSerialization.jsonObject(with: try withBle.encode()) as? [String: Any]
        XCTAssertEqual(round?["bleId"] as? String, "deadbeef")
        XCTAssertNil(round?["udpSid"])
```
既存の `.ready(hostName: "Mac Studio", udpSid: "...")` / `.ready(hostName: "X", udpSid: nil)` は `bleId: nil` を足す。

Run: `cd mac-companion && swift test --filter MessageTests`
Expected: コンパイルエラー(`bleId` ラベル無し)

- [ ] **Step 3: Mac の実装**

`Message.swift`:
- `case ready(hostName: String, udpSid: String?)` → `case ready(hostName: String, udpSid: String?, bleId: String?)`
- `CodingKeys` に `bleId` を追加(`udpSid` の隣)
- decode: `case "ready": self = .ready(hostName: try c.decode(String.self, forKey: .hostName), udpSid: try c.decodeIfPresent(String.self, forKey: .udpSid), bleId: try c.decodeIfPresent(String.self, forKey: .bleId))`
- encode: `case let .ready(hostName, udpSid, bleId): try c.encode("ready", forKey: .t); try c.encode(hostName, forKey: .hostName); try c.encodeIfPresent(udpSid, forKey: .udpSid); try c.encodeIfPresent(bleId, forKey: .bleId)`

`SessionStateMachine.swift`:
```swift
    private let udpSid: String?
    private let bleId: String?
    private var pendingAuth = false

    public init(hostName: String, macAddr: String, udpSid: String? = nil, bleId: String? = nil) {
        self.hostName = hostName
        self.macAddr = macAddr
        self.udpSid = udpSid
        self.bleId = bleId
    }
```
`return [.send(.ready(hostName: hostName, udpSid: udpSid))]` → `return [.send(.ready(hostName: hostName, udpSid: udpSid, bleId: bleId))]`。

`SessionStateMachineTests.swift:40` と `:47` の `.send(.ready(hostName: "Mac Studio", udpSid: …))` に `bleId: nil` を足す。さらに `bleId` が通ることのテストを 47 行目の直後に追加:

```swift
        var withBle = SessionStateMachine(hostName: "Mac Studio", macAddr: "aa:bb:cc:dd:ee:ff", udpSid: "sid1", bleId: "a1b2c3d4")
        _ = withBle.handle(.received(.hello(deviceId: "d", name: "n", token: "t")))
        XCTAssertEqual(withBle.handle(.authSucceeded), [.send(.ready(hostName: "Mac Studio", udpSid: "sid1", bleId: "a1b2c3d4"))])
```
(`hello` の構築子と `macAddr` の値は同ファイルの既存テストに合わせる。)

Run: `cd mac-companion && swift test`
Expected: 全 PASS

- [ ] **Step 4: Android の失敗するテスト**

`MessageTest.kt` の `readyCarriesOptionalUdpSid` の直後に追加:

```kotlin
    @Test
    fun readyCarriesOptionalBleId() {
        assertEquals(Message.Ready("Mac Studio", "0123456789abcdef0123456789abcdef", "a1b2c3d4"),
            Wire.decode(File(fixtures, "ready_ble.json").readText()))
        assertEquals(Message.Ready("X", bleId = "deadbeef"), Wire.decode("""{"t":"ready","hostName":"X","bleId":"deadbeef"}"""))
        assertEquals("""{"t":"ready","hostName":"X"}""", Wire.encode(Message.Ready("X")))
    }
```

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.protocol.MessageTest'`
Expected: コンパイルエラー(`bleId` 無し)

- [ ] **Step 5: Android の実装**

`Message.kt:19`: `data class Ready(val hostName: String, val udpSid: String? = null) : Message()` → `data class Ready(val hostName: String, val udpSid: String? = null, val bleId: String? = null) : Message()`

`Wire` の JSON 設定が `explicitNulls = false` / `encodeDefaults = false` 相当で `null` を省くことは既存の `udpSid` テストが保証している(同じ仕組みに乗る)。

Run: 上のテスト → PASS。`MessageTest` 全体には「全 fixture が decode できる」テストがあるので `ready_ble.json` もそこで読まれる。

- [ ] **Step 6: PROTOCOL.md**

14 行目: `| M→A | ready | hostName:string, udpSid?:string | 認証済み。udpSid があれば UDP チャネルが使える |` → `| M→A | ready | hostName:string, udpSid?:string, bleId?:string | 認証済み。udpSid があれば UDP チャネル、bleId があれば BLE チャネルが使える |`

末尾に追加:

```
## BLE チャネル（省略可、v1 互換拡張）

Mac は起動中、BLE ペリフェラルとして次のサービスを常時アドバタイズする。ローカル名は `MT-<bleId>`（`bleId` は起動ごとのランダム 8 桁 hex で、`ready.bleId` と同じ値）。

| UUID | 役割 |
|---|---|
| `7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | サービス |
| `7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | inbox: Write Without Response。Android → Mac。中身は UDP チャネルと同じデータグラム（`sid` 付き `ping` / `mv` / `scr` の JSON、1 書き込み = 1 データグラム） |
| `7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | outbox: Notify。Mac → Android。`ping` への応答 `{"t":"pong"}` のみ |

- Android は WebSocket 認証で `ready.bleId` を受け取ってから、サービス UUID とローカル名の両方が一致する端末だけをスキャンして繋ぐ。ボンディングはしない
- 認証は UDP と同じ `sid`。`sid` が無効なデータグラムは黙って破棄する
- Android は接続後に MTU 247 を要求する。データグラムは 100 バイト未満なので分割しない
- ハートビートは UDP と同じ（2 秒ごとの `ping`、3 回無応答で Down）。段の切替は `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §4 のラダーに従う
```

- [ ] **Step 7: Commit**

```bash
git add protocol mac-companion/Sources/TrackpadCore/Message.swift mac-companion/Sources/TrackpadCore/SessionStateMachine.swift mac-companion/Tests android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt
git commit -m "feat(protocol): ready.bleId and the BLE channel definition"
```

---

### Task 2: `TransportLadder.forget(tier)` と `MoveTransport.onActiveChanged`

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportLadder.kt`
- Modify: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportLadderTest.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/MoveTransport.kt`

**Interfaces:**
- Produces: `TransportLadder.forget(tier: Tier): Tier`(段の記録をすべて消し、現役ならその段を外して次の Healthy な段に落とす。戻り値は新しい `active`)、`MoveTransport.onActiveChanged(active: Boolean)`(既定は no-op)

- [ ] **Step 1: 失敗するテスト**

`TransportLadderTest` に追加:

```kotlin
    @Test
    fun forgetDropsAnActiveTierToTheNextHealthyOne() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.BLE, l.forget(Tier.UDP))
        assertEquals(Tier.BLE, l.active)
    }

    @Test
    fun forgetOfAnInactiveTierLeavesActiveAlone() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.UDP, l.forget(Tier.BLE))
    }

    @Test
    fun forgetClearsTheTiersHoldDownSoItAdoptsInstantlyAgain() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)   // demoted
        l.forget(Tier.UDP)
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 2_000))
    }

    @Test
    fun forgottenTierIsNotAFallbackTarget() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        l.forget(Tier.BLE)                                    // BLE torn down
        assertEquals(Tier.WS, l.report(Tier.UDP, X, 1_000))   // not BLE
    }

    @Test
    fun forgetWebSocketIsIgnored() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.UDP, l.forget(Tier.WS))
    }
```

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.TransportLadderTest'`
Expected: コンパイルエラー(`forget` 無し)

- [ ] **Step 2: 実装**

`TransportLadder` に追加(`reset()` の前):

```kotlin
    /**
     * A tier has been torn down (channel closed, setting turned off, session ended for that
     * tier only). Its health history is gone with it, so it neither stays active nor counts as
     * a fallback target, and when it comes back it is adopted like a brand-new tier.
     */
    fun forget(tier: Tier): Tier {
        if (tier == Tier.WS) return active
        known.remove(tier); healthyStreak.remove(tier); demotedAt.remove(tier)
        if (tier == active) active = bestHealthyBelow(tier)
        return active
    }
```

KDoc の class コメントに一文追加: 「`forget(tier)` は段の teardown 用。`reset()` はセッション全体の終了用。」

`MoveTransport.kt`:
```kotlin
interface MoveTransport : Closeable {
    fun sendMv(dx: Float, dy: Float)
    fun sendScr(dx: Float, dy: Float)
    fun sendPing()
    /** The ladder made this tier active (true) or moved traffic off it (false). Default: no-op. */
    fun onActiveChanged(active: Boolean) {}
}
```
KDoc の「`start()`/`stop()` は 2 つ目の実装と一緒に」の文は削除し、「lifecycle is owned by ConnectionManager per tier; `onActiveChanged` lets a tier tune itself (BLE raises its connection priority)」に置き換える。

Run: テスト → 22 tests PASS。全体スイートも PASS。

- [ ] **Step 3: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportLadder.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportLadderTest.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/MoveTransport.kt
git commit -m "feat(android): TransportLadder.forget(tier); MoveTransport.onActiveChanged"
```

---

### Task 3: `ConnectionManager` を段ごとの管理に整理する(UDP のみ、挙動不変)

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt`

**Interfaces:**
- Consumes: `TransportLadder.forget`, `MoveTransport.onActiveChanged`(Task 2)
- Produces(Task 6 が使う): `private var ble: MoveTransport?`, `private val bleHealth = TransportHealth()`, `private fun startHeartbeat(tier: Tier, health: TransportHealth, transport: () -> MoveTransport?): Job`, `private fun setTier(tier: Tier)`(ラダーの結果を `_activeTier` に反映し、変化があれば `onActiveChanged` を呼ぶ)

- [ ] **Step 1: フィールド**

```kotlin
    private val udpHealth = TransportHealth()
    private val ladder = TransportLadder()
```
→
```kotlin
    private val udpHealth = TransportHealth()
    private val bleHealth = TransportHealth()
    private val ladder = TransportLadder()
    /** BLE tier channel; null until a BleChannel is adopted (Task 6). */
    @Volatile private var ble: MoveTransport? = null
```

- [ ] **Step 2: `activeTransport()` と `publish()`**

```kotlin
    private fun activeTransport(): MoveTransport? = when (ladder.active) {
        Tier.UDP -> udp
        Tier.BLE -> ble
        Tier.WS -> null
    }

    /** Runs on [conn]: feeds one tier's health into the ladder and publishes the verdict. */
    private fun publish(tier: Tier, health: TransportHealth, nowMs: Long) =
        setTier(ladder.report(tier, health.state, nowMs))

    /**
     * Runs on [conn]: makes [tier] the published active tier. Tiers that gain or lose the
     * traffic are told, so BLE can raise/lower its connection interval.
     */
    private fun setTier(tier: Tier) {
        val before = _activeTier.value
        if (before == tier) return
        transportFor(before)?.onActiveChanged(false)
        _activeTier.value = tier
        transportFor(tier)?.onActiveChanged(true)
    }

    private fun transportFor(tier: Tier): MoveTransport? = when (tier) {
        Tier.UDP -> udp
        Tier.BLE -> ble
        Tier.WS -> null
    }
```
`activeTransport()` は `transportFor(ladder.active)` に書き換えてもよい。

- [ ] **Step 3: ハートビートを共通化**

`startUdp()` 内のハートビート `udpHeartbeat = scope.launch(conn) { while … }` を次の共通関数の呼び出しに置き換える:

```kotlin
    /**
     * Runs on [conn]. Drives one tier's [TransportHealth]: pings on its schedule and reports the
     * not-DOWN→DOWN edge to the ladder (pongs are reported where they arrive). [transport] is
     * re-read every tick so a torn-down channel is never pinged.
     */
    private fun startHeartbeat(tier: Tier, health: TransportHealth, transport: () -> MoveTransport?): Job =
        scope.launch(conn) {
            while (isActive && !shuttingDown) {
                val now = clock()
                val wasDown = health.state == HealthState.DOWN
                if (health.onTick(now)) transport()?.sendPing()
                if (!wasDown && health.state == HealthState.DOWN) publish(tier, health, now)
                delay(500)
            }
        }
```
呼び出し: `udpHeartbeat = startHeartbeat(Tier.UDP, udpHealth) { udp }`。

- [ ] **Step 4: UDP の teardown は `forget(Tier.UDP)`**

`startUdp()` 冒頭:
```kotlin
        udpHealth.reset()
        ladder.reset()
        _activeTier.value = Tier.WS
```
→
```kotlin
        udpHealth.reset()
        setTier(ladder.forget(Tier.UDP))
```
`setUdpEnabled(false)` 内の `udpHealth.reset(); ladder.reset(); _activeTier.value = Tier.WS` → `udpHealth.reset(); setTier(ladder.forget(Tier.UDP))`。
`closed()` はセッション全体の終了なので `ladder.reset()` のまま。ただし `_activeTier.value = Tier.WS` の直接代入は `setTier(Tier.WS)` に変える(BLE が現役なら `onActiveChanged(false)` を受ける)。`closed()` には Task 6 で BLE の teardown も足す。

`kick()` の `udp?.sendPing()` → `udp?.sendPing(); ble?.sendPing()`。

- [ ] **Step 5: ビルドと全テスト、エミュレータでリグレッション確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest`
Expected: PASS、警告なし。エミュレータで: 接続 → ⚡ 色付き、UDP OFF → ⚡ 薄灰、ON → ⚡ 色付き(`content-desc="transport UDP|WS"`)。

- [ ] **Step 6: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt
git commit -m "refactor(android): per-tier heartbeat and forget(); ConnectionManager ready for a second tier"
```

---

### Task 4: Mac — `BleServer`(CoreBluetooth ペリフェラル)と `bleId`

**Files:**
- Create: `mac-companion/Sources/TrackpadCompanion/BleServer.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/Server.swift`(`bleId` 生成、`Session` へ渡す、`BleServer` 起動/停止)
- Modify: `mac-companion/Sources/TrackpadCompanion/Session.swift`(`bleId` を受けて `SessionStateMachine` に渡す)
- Modify: `mac-companion/scripts/bundle-app.sh`(`NSBluetoothAlwaysUsageDescription`)

**Interfaces:**
- Consumes: `UdpGate.classify(data, isValidSid:)`、`Server.isValidSid`、`Server.udpPipe`
- Produces: `final class BleServer { init(localName: String, isValidSid: @escaping @Sendable (String) -> Bool, inject: @escaping @Sendable (Message) -> Void); func start(); func stop() }`、`Server.bleId: String`

- [ ] **Step 1: `Session` に `bleId` を通す**

`Session.init` のパラメータに `bleId: String?` を追加(`macAddr: String` の後)、`self.machine = SessionStateMachine(hostName: hostName, macAddr: macAddr, udpSid: udpSid, bleId: bleId)`。`Server.swift` の `Session(...)` 呼び出しに `bleId: self.bleId,` を足す。

- [ ] **Step 2: `Server` に `bleId` と `BleServer`**

`Server` のフィールド:
```swift
    /// Per-launch identity the phone uses to pick our BLE advertisement out of the neighbourhood.
    let bleId: String = String((0..<8).map { _ in "0123456789abcdef".randomElement()! })
    private var ble: BleServer?
```
`start()` の UDP 起動の直後:
```swift
            // BLE fast path: same datagrams, same sid check, same ordered injection pipe.
            let b = BleServer(localName: "MT-\(bleId)",
                              isValidSid: { [weak self] in self?.isValidSid($0) ?? false },
                              inject: { [weak self] m in self?.udpPipe.continuation.yield(m) })
            b.start()
            ble = b
```
`Server` には `stop()` が無く、`UdpServer.stop()` も誰も呼んでいない(プロセス終了で片付く)。BLE も同じ扱いにし、`BleServer.stop()` は用意するだけで配線しない。

- [ ] **Step 3: `BleServer.swift`**

```swift
import CoreBluetooth
import Foundation
import TrackpadCore

/// BLE peripheral for the `mv`/`scr` fast path. Advertises one service whose `inbox`
/// characteristic takes the same sid-authenticated datagrams as the UDP channel (one write = one
/// datagram) and whose `outbox` notifies `pong`. Everything goes through `UdpGate`, so BLE has no
/// protocol logic of its own. Advertising runs for the life of the app; a central that goes away
/// simply reconnects later.
final class BleServer: NSObject, @unchecked Sendable {
    static let service = CBUUID(string: "7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    static let inbox = CBUUID(string: "7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    static let outbox = CBUUID(string: "7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a")

    private let localName: String
    private let isValidSid: @Sendable (String) -> Bool
    private let inject: @Sendable (Message) -> Void
    private let queue = DispatchQueue(label: "mactrackpad-ble", qos: .userInteractive)
    private var manager: CBPeripheralManager?
    private var outboxChar: CBMutableCharacteristic?
    private let pong = (try? Message.pong.encode()) ?? Data()

    init(localName: String, isValidSid: @escaping @Sendable (String) -> Bool, inject: @escaping @Sendable (Message) -> Void) {
        self.localName = localName
        self.isValidSid = isValidSid
        self.inject = inject
    }

    func start() {
        queue.async { [self] in
            manager = CBPeripheralManager(delegate: self, queue: queue)
        }
    }

    func stop() {
        queue.async { [self] in
            manager?.stopAdvertising()
            manager?.removeAllServices()
            manager = nil
        }
    }

    private func publishService(_ m: CBPeripheralManager) {
        let inbox = CBMutableCharacteristic(type: Self.inbox, properties: [.writeWithoutResponse], value: nil, permissions: [.writeable])
        let outbox = CBMutableCharacteristic(type: Self.outbox, properties: [.notify], value: nil, permissions: [.readable])
        outboxChar = outbox
        let service = CBMutableService(type: Self.service, primary: true)
        service.characteristics = [inbox, outbox]
        m.removeAllServices()
        m.add(service)
    }
}

extension BleServer: CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ m: CBPeripheralManager) {
        switch m.state {
        case .poweredOn: publishService(m)
        case .unauthorized: NSLog("BleServer: Bluetooth permission denied; BLE tier unavailable")
        default: break
        }
    }

    func peripheralManager(_ m: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error { NSLog("BleServer: add service failed %@", "\(error)"); return }
        m.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [Self.service],
                            CBAdvertisementDataLocalNameKey: localName])
    }

    func peripheralManagerDidStartAdvertising(_ m: CBPeripheralManager, error: Error?) {
        if let error { NSLog("BleServer: advertising failed %@", "\(error)") }
    }

    func peripheralManager(_ m: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        for r in requests where r.characteristic.uuid == Self.inbox {
            guard let data = r.value else { continue }
            switch UdpGate.classify(data, isValidSid: isValidSid) {
            case .inject(let msg): inject(msg)
            case .pong:
                if let out = outboxChar { m.updateValue(pong, for: out, onSubscribedCentrals: [r.central]) }
            case .drop: break
            }
        }
        // Write Without Response: no respond(to:) needed; responding would be a protocol error.
    }

    func peripheralManager(_ m: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        NSLog("BleServer: central subscribed (mtu %d)", central.maximumUpdateValueLength)
    }
}
```

注意: `updateValue` が `false` を返す(送信キュー満杯)場合、`peripheralManagerIsReady(toUpdateSubscribers:)` で再送できるが、`pong` は 2 秒ごとなので取りこぼしても次で回復する。再送は実装しない。

- [ ] **Step 4: Info.plist**

`bundle-app.sh` の `NSLocalNetworkUsageDescription` の行の直後に:
```
  <key>NSBluetoothAlwaysUsageDescription</key><string>Android 端末と Bluetooth で直接つなぐために使います。</string>
```

- [ ] **Step 5: ビルド・テスト・起動確認**

Run: `cd mac-companion && swift test && scripts/bundle-app.sh`
Expected: PASS、bundle 成功。`open build/MacTrackpadCompanion.app`(既存プロセスは `kill -9` してから)で初回に Bluetooth 許可ダイアログが出る → 許可。`system_profiler SPBluetoothDataType` では自アドバタイズは見えないので、確認は Android 側(Task 5 以降)か、iPhone/Android の nRF Connect 等で `MT-xxxxxxxx` が見えること。

- [ ] **Step 6: Commit**

```bash
git add mac-companion/Sources/TrackpadCompanion/BleServer.swift mac-companion/Sources/TrackpadCompanion/Server.swift mac-companion/Sources/TrackpadCompanion/Session.swift mac-companion/scripts/bundle-app.sh
git commit -m "feat(mac): BLE peripheral carrying the UDP datagrams; ready.bleId"
```

---

### Task 5: Android — `BleChannel`(GATT クライアント)

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BleUuids.kt`
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BleChannel.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/BleUuidsTest.kt`

**Interfaces:**
- Consumes: `MoveTransport`(Task 2)、`UdpCodec`
- Produces:
  ```kotlin
  object BleUuids { val SERVICE: UUID; val INBOX: UUID; val OUTBOX: UUID; val CCCD: UUID; fun localName(bleId: String): String = "MT-$bleId" }
  class BleChannel(context: Context, bleId: String, sid: String, onReady: () -> Unit, onPong: () -> Unit, onLost: () -> Unit) : MoveTransport {
      fun start()        // scan → connect → MTU → subscribe → onReady()
      // MoveTransport: sendMv / sendScr / sendPing / onActiveChanged / close
  }
  ```
  コールバックは Binder スレッドから呼ばれる。呼び手(`ConnectionManager`)が `conn` に乗り換える。

- [ ] **Step 1: `BleUuids` とテスト**

```kotlin
package dev.eikichi.mactrackpad.net

import java.util.UUID

/** Identifiers of the Mac's BLE service (protocol/PROTOCOL.md, "BLE チャネル"). */
object BleUuids {
    val SERVICE: UUID = UUID.fromString("7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    val INBOX: UUID = UUID.fromString("7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    val OUTBOX: UUID = UUID.fromString("7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** Advertised local name for a Mac whose `ready.bleId` is [bleId]. */
    fun localName(bleId: String): String = "MT-$bleId"
}
```
テスト:
```kotlin
package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Test

class BleUuidsTest {
    @Test
    fun localNameMatchesTheMacsAdvertisement() {
        assertEquals("MT-a1b2c3d4", BleUuids.localName("a1b2c3d4"))
    }

    @Test
    fun uuidsAreTheProtocolsFixedValues() {
        assertEquals("7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a", BleUuids.SERVICE.toString())
        assertEquals("7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a", BleUuids.INBOX.toString())
        assertEquals("7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a", BleUuids.OUTBOX.toString())
    }
}
```

- [ ] **Step 2: `BleChannel`**

```kotlin
package dev.eikichi.mactrackpad.net

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log

/**
 * One BLE link to the Mac's `MT-<bleId>` peripheral for the `mv`/`scr` fast path. Datagrams are
 * the UDP ones ([UdpCodec]); each is one Write Without Response on the inbox characteristic, and
 * pongs arrive as notifications on the outbox. Android allows one in-flight GATT write at a time,
 * so outgoing traffic is held in three slots (latest summed mv, latest summed scr, ping flag)
 * that drain on each write completion — a stalled link therefore never queues stale motion.
 *
 * Callbacks ([onReady], [onPong], [onLost]) fire on Binder threads; the owner hops to its own
 * dispatcher. All mutable state here is guarded by [lock].
 *
 * Permissions (BLUETOOTH_SCAN / BLUETOOTH_CONNECT on API 31+, ACCESS_FINE_LOCATION below) must be
 * granted before construction; the owner checks. The lint suppression below reflects that.
 */
@SuppressLint("MissingPermission")
class BleChannel(
    private val context: Context,
    bleId: String,
    private val sid: String,
    private val onReady: () -> Unit,
    private val onPong: () -> Unit,
    private val onLost: () -> Unit,
) : MoveTransport {
    companion object {
        private const val TAG = "Ble"
        private const val MTU = 247
        private const val SCAN_TIMEOUT_MS = 15_000L
    }

    private val name = BleUuids.localName(bleId)
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val lock = Any()
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var inbox: BluetoothGattCharacteristic? = null
    private var ready = false
    private var closed = false
    private var writing = false
    // Outgoing slots (see class doc).
    private var mvDx = 0f; private var mvDy = 0f; private var mvPending = false
    private var scrDx = 0f; private var scrDy = 0f; private var scrPending = false
    private var pingPending = false
    private val timeoutHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Scans for the Mac and connects. Calls [onReady] once notifications are enabled, or [onLost]. */
    fun start() {
        val adapter = manager.adapter
        val s = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || s == null) { lost("bluetooth off"); return }
        synchronized(lock) { scanner = s }
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleUuids.SERVICE))
            .setDeviceName(name)
            .build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        s.startScan(listOf(filter), settings, scanCallback)
        timeoutHandler.postDelayed({ synchronized(lock) { if (gatt == null && !closed) { s.stopScan(scanCallback); lost("scan timeout") } } }, SCAN_TIMEOUT_MS)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            synchronized(lock) {
                if (gatt != null || closed) return
                scanner?.stopScan(this)
                gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            }
        }

        override fun onScanFailed(errorCode: Int) { lost("scan failed $errorCode") }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.requestMtu(MTU)
            } else {
                lost("disconnected status=$status")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { g.discoverServices() }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(BleUuids.SERVICE) ?: run { lost("service missing"); return }
            val ib = service.getCharacteristic(BleUuids.INBOX) ?: run { lost("inbox missing"); return }
            val ob = service.getCharacteristic(BleUuids.OUTBOX) ?: run { lost("outbox missing"); return }
            synchronized(lock) { inbox = ib }
            g.setCharacteristicNotification(ob, true)
            val cccd = ob.getDescriptor(BleUuids.CCCD) ?: run { lost("cccd missing"); return }
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { lost("subscribe failed $status"); return }
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
            synchronized(lock) { ready = true }
            onReady()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            synchronized(lock) { writing = false }
            drain()
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) handleNotify(c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handleNotify(value)
        }
    }

    private fun handleNotify(value: ByteArray) { if (UdpCodec.isPong(value, value.size)) onPong() }

    override fun sendMv(dx: Float, dy: Float) {
        synchronized(lock) { mvDx += dx; mvDy += dy; mvPending = true }
        drain()
    }

    override fun sendScr(dx: Float, dy: Float) {
        synchronized(lock) { scrDx += dx; scrDy += dy; scrPending = true }
        drain()
    }

    override fun sendPing() {
        synchronized(lock) { pingPending = true }
        drain()
    }

    override fun onActiveChanged(active: Boolean) {
        val g = synchronized(lock) { gatt } ?: return
        runCatching {
            g.requestConnectionPriority(
                if (active) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER
            )
        }
    }

    /** Writes at most one datagram if the link is ready and no write is in flight. Ping first. */
    private fun drain() {
        val (g, c, bytes) = synchronized(lock) {
            val g = gatt; val c = inbox
            if (!ready || writing || closed || g == null || c == null) return
            val bytes = when {
                pingPending -> { pingPending = false; UdpCodec.ping(sid) }
                mvPending -> { mvPending = false; val b = UdpCodec.mv(sid, mvDx, mvDy); mvDx = 0f; mvDy = 0f; b }
                scrPending -> { scrPending = false; val b = UdpCodec.scr(sid, scrDx, scrDy); scrDx = 0f; scrDy = 0f; b }
                else -> return
            }
            writing = true
            Triple(g, c, bytes)
        }
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                c.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }.getOrDefault(false)
        if (!ok) {
            // Busy or failed: release the slot so the next send retries; the datagram is lost,
            // which is fine for mv/scr (they re-sum) and for ping (next heartbeat).
            synchronized(lock) { writing = false }
        }
    }

    private fun lost(reason: String) {
        val notify = synchronized(lock) {
            if (closed) return
            closed = true
            true
        }
        Log.w(TAG, "lost: $reason")
        teardown()
        if (notify) onLost()
    }

    private fun teardown() {
        val (s, g) = synchronized(lock) { scanner to gatt }
        runCatching { s?.stopScan(scanCallback) }
        runCatching { g?.disconnect(); g?.close() }
        synchronized(lock) { gatt = null; inbox = null; ready = false }
    }

    override fun close() {
        synchronized(lock) { if (closed) return; closed = true }
        teardown()
    }
}
```

`Log` は既存の `android.util.Log`。`onCharacteristicChanged` の 2 つのオーバーライドは API 33 前後で片方だけ呼ばれる(33+ は新 API のみ)。

- [ ] **Step 3: ビルドとテスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.BleUuidsTest'` → PASS。全体ビルドで deprecation 以外の警告が出ないこと(deprecation は `@Suppress` 済みのはず)。

- [ ] **Step 4: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BleUuids.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BleChannel.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/BleUuidsTest.kt
git commit -m "feat(android): BleChannel — GATT client carrying the UDP datagrams over BLE"
```

---

### Task 6: Android — `ConnectionManager` に BLE 段のライフサイクル

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt`(factory の注入と設定購読。設定の `bleMove` は Task 7 で追加するので、このタスクでは `connection.setBleEnabled(false)` 相当の配線だけ準備し、購読行は Task 7 で足す)

**Interfaces:**
- Consumes: `BleChannel(context, bleId, sid, onReady, onPong, onLost).start()`(Task 5)、`startHeartbeat` / `setTier` / `ladder.forget`(Task 3)
- Produces: `ConnectionManager(…, bleFactory: ((bleId: String, sid: String, onReady: () -> Unit, onPong: () -> Unit, onLost: () -> Unit) -> MoveTransport?)? = null)`、`fun setBleEnabled(enabled: Boolean)`、`fun bleStart(transport: MoveTransport)` は不要(factory が返した `BleChannel` の `start()` を `ConnectionManager` が呼ぶため、factory の戻り型は `BleChannel` にする → `MoveTransport` に `start()` は足さず、factory 型を `(...) -> BleChannel?` とする)

- [ ] **Step 1: コンストラクタと状態**

コンストラクタに追加(最後):
```kotlin
    private val bleFactory: ((bleId: String, sid: String, onReady: () -> Unit, onPong: () -> Unit, onLost: () -> Unit) -> BleChannel?)? = null,
```
フィールド:
```kotlin
    private var bleEnabled = false
    private var bleId: String? = null
    @Volatile private var bleJob: Job? = null
    @Volatile private var bleHeartbeat: Job? = null
    private var bleAttempt = 0
```
`handle()` の `is Message.Ready -> { udpSid = msg.udpSid; onReady(msg.hostName) }` → `is Message.Ready -> { udpSid = msg.udpSid; bleId = msg.bleId; onReady(msg.hostName) }`。`Message.Paired` 経路では `bleId` は届かない(`paired` のあと `ready` は来ない)ので、その場合 BLE は次の再接続まで使えない。これは仕様どおり(初回ペアリング直後だけ)。

- [ ] **Step 2: `startBle()`**

`onReady()` の末尾 `startUdp()` の直後に `startBle()`。

```kotlin
    /**
     * Runs on [conn]: tears down any BLE link and, if the setting is on and the Mac advertised a
     * bleId, connects. Unlike UDP there is no probe: the link either comes up (onReady → first
     * ping → pong → Healthy) or is lost, in which case we retry with backoff while enabled.
     */
    private fun startBle() {
        bleHeartbeat?.cancel(); bleJob?.cancel()
        ble?.close(); ble = null
        bleHealth.reset()
        setTier(ladder.forget(Tier.BLE))
        val id = bleId ?: return
        val sid = udpSid ?: return
        val factory = bleFactory ?: return
        if (!bleEnabled) return
        bleJob = scope.launch(conn) {
            val holder = arrayOfNulls<BleChannel>(1)
            val channel = factory(
                id, sid,
                /* onReady */ {
                    scope.launch(conn) {
                        val me = holder[0] ?: return@launch
                        if (ble != null || shuttingDown || !bleEnabled || _state.value !is ConnectionState.Connected) { me.close(); return@launch }
                        ble = me
                        bleAttempt = 0
                        bleHeartbeat = startHeartbeat(Tier.BLE, bleHealth) { ble }
                        me.sendPing()          // first probe now rather than in 500 ms
                    }
                },
                /* onPong */ {
                    scope.launch(conn) {
                        val me = holder[0]
                        if (me != null && ble === me) {
                            val now = clock()
                            bleHealth.onPong(now)
                            publish(Tier.BLE, bleHealth, now)
                        }
                    }
                },
                /* onLost */ {
                    scope.launch(conn) {
                        val me = holder[0] ?: return@launch
                        if (ble === me) { ble = null; bleHeartbeat?.cancel() }
                        bleHealth.reset()
                        setTier(ladder.forget(Tier.BLE))
                        if (bleEnabled && !shuttingDown && _state.value is ConnectionState.Connected && holder[0] === me) {
                            val delayMs = (1000L shl bleAttempt.coerceAtMost(3)).coerceAtMost(10_000L)   // 1s,2s,4s,8s,10s…
                            bleAttempt++
                            delay(delayMs)
                            if (bleEnabled && ble == null && _state.value is ConnectionState.Connected) startBle()
                        }
                    }
                },
            ) ?: return@launch
            holder[0] = channel
            channel.start()
        }
    }
```

`closed()`: `udp?.close(); udp = null; …` の行の後に `bleHeartbeat?.cancel(); bleJob?.cancel(); ble?.close(); ble = null; bleId = null; bleHealth.reset()`。`ladder.reset()` と `setTier(Tier.WS)` は既にある。

`shutdown()`: `udpHeartbeat?.cancel(); …` の行に `bleHeartbeat?.cancel(); bleJob?.cancel(); ble?.close(); ble = null` を足す(`ble` は `@Volatile`)。

```kotlin
    /** Toggles the BLE tier at runtime; hops onto [conn]. */
    fun setBleEnabled(enabled: Boolean) {
        scope.launch(conn) {
            bleEnabled = enabled
            bleAttempt = 0
            if (!enabled) {
                bleHeartbeat?.cancel(); bleJob?.cancel(); ble?.close(); ble = null
                bleHealth.reset(); setTier(ladder.forget(Tier.BLE))
            } else if (_state.value is ConnectionState.Connected && ble == null) {
                startBle()
            }
        }
    }
```

- [ ] **Step 3: `AppViewModel` の factory 注入**

`ConnectionManager(...)` を構築している箇所に `bleFactory = { bleId, sid, onReady, onPong, onLost -> if (BlePermissions.granted(app)) BleChannel(app, bleId, sid, onReady, onPong, onLost) else null }` を足す。`BlePermissions` は Task 7 で作るので、**Task 6 の時点では** `bleFactory = { bleId, sid, onReady, onPong, onLost -> BleChannel(app, bleId, sid, onReady, onPong, onLost) }` とし、Task 7 で権限チェックを挟む。`app` は `Application` コンテキスト(`AndroidViewModel` なら `getApplication()`; 既存の生成箇所に合わせる)。

- [ ] **Step 4: ビルドと全テスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest` → PASS。挙動は `bleEnabled=false` 既定なので変わらない。

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt
git commit -m "feat(android): BLE tier lifecycle in ConnectionManager (connect after ready, heartbeat, backoff)"
```

---

### Task 7: 設定「Bluetooth を使う」と権限

**Files:**
- Modify: `android-app/app/src/main/AndroidManifest.xml:3-7`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/settings/Settings.kt`(`bleMove`)
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BlePermissions.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/SettingsScreen.kt:111-115`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt`(購読、factory の権限チェック)

**Interfaces:**
- Produces: `Settings.bleMove: Boolean = false`、`object BlePermissions { fun required(): Array<String>; fun granted(ctx: Context): Boolean; fun available(ctx: Context): String? /* null = OK, else 理由 */ }`

- [ ] **Step 1: Manifest**

`VIBRATE` の行の後に:
```xml
    <!-- BLE tier (Bluetooth を使う). API 31+: runtime scan/connect permissions, no location. -->
    <uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:usesPermissionFlags="neverForLocation" tools:targetApi="s" />
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
    <!-- API 26-30: classic permissions plus location for LE scans. -->
    <uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
    <uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />
    <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" android:maxSdkVersion="30" />
    <uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />
```
`<manifest>` に `xmlns:tools="http://schemas.android.com/tools"` を追加。

- [ ] **Step 2: Settings**

`Settings` に `val bleMove: Boolean = false,`(`udpMove` の次)。`K` に `val bleMove = booleanPreferencesKey("bleMove")`、読み書きの両方に `bleMove` を足す(既存の `udpMove` と同じ形)。

- [ ] **Step 3: `BlePermissions`**

```kotlin
package dev.eikichi.mactrackpad.net

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** What the BLE tier needs from the OS, in one place so the settings toggle and the factory agree. */
object BlePermissions {
    fun required(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun granted(ctx: Context): Boolean =
        required().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** null when BLE can be used right now; otherwise a short reason for the settings screen. */
    fun available(ctx: Context): String? {
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return "この端末は Bluetooth LE に対応していません"
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return "Bluetooth が利用できません"
        if (!adapter.isEnabled) return "Bluetooth をオンにしてください"
        if (!granted(ctx)) return "Bluetooth の権限が必要です"
        return null
    }
}
```
`Context.checkSelfPermission` は API 23+ で使える(minSdk 26)ので `androidx.core` は不要。

- [ ] **Step 4: 設定画面**

`SettingsGroup("接続")` の UDP スイッチの直後に:

```kotlin
                val ctx = LocalContext.current
                var bleReason by remember { mutableStateOf<String?>(null) }
                val askBle = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
                    if (result.values.all { it }) {
                        val why = BlePermissions.available(ctx)
                        if (why == null) onUpdate { it.copy(bleMove = true) } else bleReason = why
                    } else {
                        bleReason = "Bluetooth の権限が必要です"
                    }
                }
                SettingSwitch(
                    Icons.Outlined.Bluetooth, "Bluetooth を使う",
                    bleReason ?: "ONにするとWi-Fiの電波が弱い時でもスムーズに操作できることがあります",
                    settings.bleMove,
                ) { v ->
                    if (!v) { bleReason = null; onUpdate { it.copy(bleMove = false) }; return@SettingSwitch }
                    val why = BlePermissions.available(ctx)
                    when {
                        why == null -> { bleReason = null; onUpdate { it.copy(bleMove = true) } }
                        !BlePermissions.granted(ctx) -> askBle.launch(BlePermissions.required())
                        else -> bleReason = why
                    }
                }
```
imports: `androidx.activity.compose.rememberLauncherForActivityResult`, `androidx.activity.result.contract.ActivityResultContracts`, `androidx.compose.material.icons.outlined.Bluetooth`, `androidx.compose.runtime.*`(`remember`, `mutableStateOf`, `getValue`, `setValue`), `androidx.compose.ui.platform.LocalContext`, `dev.eikichi.mactrackpad.net.BlePermissions`。`SettingSwitch` のラムダが `(Boolean) -> Unit` なので `return@SettingSwitch` が使える。

- [ ] **Step 5: `AppViewModel`**

購読を追加(`udpMove` の行の隣):
```kotlin
        viewModelScope.launch {
            settings.map { it.bleMove }.distinctUntilChanged().collect { connection.setBleEnabled(it) }
        }
```
factory を `if (BlePermissions.granted(app)) BleChannel(...) else null` に。

- [ ] **Step 6: ビルド・テスト・実機**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest` → PASS。
実機(XIG04)+ Mac(Task 4 のビルドを起動済み)で: 設定の「Bluetooth を使う」ON → 権限ダイアログ → 許可 → 数秒でヘッダーが Bluetooth マークになるのは **UDP が生きている間は起きない**(UDP が上位)。確認は「UDP を OFF」→ Bluetooth マーク(色付き)が出て、カーソルとスクロールが動く。「UDP を ON」→ ⚡ に戻る。Bluetooth を OFF → ⚡ のまま(UDP OFF なら ⚡ 薄灰)。

- [ ] **Step 7: Commit**

```bash
git add android-app/app/src/main/AndroidManifest.xml android-app/app/src/main/java/dev/eikichi/mactrackpad/settings/Settings.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BlePermissions.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/SettingsScreen.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt
git commit -m "feat(android): 'Bluetooth を使う' setting with runtime permissions"
```

---

### Task 8: ドキュメント

**Files:**
- Modify: `README.md`(Bluetooth セクション、Mac 側の権限、Android 権限)
- Modify: `docs/manual-testing.md`(末尾に「Transport Ladder 3: BLE」)
- Modify: `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §4.1(`onActiveChanged`)、§5.4(`onActiveChanged` 経由)、§5.3(sid は 128 bit と確認済み)

- [ ] **Step 1: README**

「## ピンチズームと UDP について」の後に新セクション:

```
## Bluetooth 経路（Wi-Fi が弱いときの予備）

- 設定の「Bluetooth を使う」を ON にすると、Mac と Bluetooth LE で直接つながり、Wi-Fi の UDP が使えない間はカーソル移動とスクロールを Bluetooth で運ぶ（ヘッダーに Bluetooth マーク）。キー入力やジェスチャは Wi-Fi のまま
- 初回 ON 時に Android の Bluetooth 権限を求める。Mac 側は初回起動時に Bluetooth の使用許可ダイアログが出る（システム設定 → プライバシーとセキュリティ → Bluetooth で後から ON にできる）
- Mac は起動中ずっと `MT-xxxxxxxx` という名前でアドバタイズする。ペアリング（ボンディング）はしない。認証は Wi-Fi 側で配られる sid で行う
- 待機中の電池消費はほぼ無い。Bluetooth で運んでいる間も画面の消費に比べて数 % 程度
- 順序: UDP → Bluetooth → WebSocket。上位が安定して復活したら（10〜15 秒後）上位に戻る
```

- [ ] **Step 2: manual-testing**

末尾に追加:

```
## Transport Ladder 3: BLE 段

前提: 実機のみ（エミュレータは BLE 非対応）。Mac の Companion は Bluetooth 許可済み。Android は Wi-Fi 実 IP でペアリング済み。

- [ ] Mac 起動後、nRF Connect 等のスキャナで `MT-xxxxxxxx` が見える（任意）
- [ ] 設定「Bluetooth を使う」を ON → 権限ダイアログ → 許可 → トグルが ON のまま。拒否すると OFF に戻り「Bluetooth の権限が必要です」が説明文に出る
- [ ] Bluetooth 本体を OFF にして ON にすると「Bluetooth をオンにしてください」が出て OFF のまま
- [ ] UDP ON のまま: ヘッダーは ⚡ 色付き（UDP が上位）
- [ ] 設定で UDP を OFF → 数秒で Bluetooth マーク（色付き）。カーソルとスクロールが動く。遅延は UDP より少し大きいが実用範囲
- [ ] Bluetooth マークの間に Android の Wi-Fi を OFF → WebSocket が切れて「未接続 · 再接続中」になる（BLE は WS セッションに紐づくため単独では動かない）。Wi-Fi ON で再接続 → ⚡ または Bluetooth マークが戻る
- [ ] UDP を ON に戻す → ⚡ 色付きに戻る（Bluetooth は裏で接続維持）
- [ ] Mac から離れて（10 m 以上、壁越し）Bluetooth が切れる → ⚡ 薄灰（WebSocket）。近づく → 数秒で Bluetooth マークが戻る（1s→10s のバックオフで再接続）
- [ ] 「Bluetooth を使う」を OFF → Bluetooth マークが消え、Mac 側との BLE 接続が切れる（Mac のログ `BleServer` に central の切断が出る）
- [ ] アプリを閉じて 1 分放置 → Mac のアドバタイズは続いている（スキャナで見える）
```

- [ ] **Step 3: spec**

§4.1 の `MoveTransport` の箇条書きに `onActiveChanged(active)` を追加(「段が現役になった/外れたときに呼ばれる。BLE は接続優先度の切替に使う」)。§5.4 の「待機中は LOW_POWER、現役になったら HIGH」の文末に「(`MoveTransport.onActiveChanged` 経由)」。§5.3 の「sid は 64 bit 以上の乱数であること。実装時に現状の長さを確認して、短ければ伸ばす」→「sid は `UUID` 由来の 128 bit(hex 32 桁)。確認済み(ブランチ 3)」。

- [ ] **Step 4: Commit**

```bash
git add README.md docs/manual-testing.md docs/superpowers/specs/2026-09-15-transport-ladder-design.md
git commit -m "docs: Bluetooth tier — README, manual tests, spec catch-up"
```

---

### Task 9: ブランチの仕上げ

- [ ] **Step 1: 全テスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --rerun-tasks && cd ../mac-companion && swift test`
Expected: 両方 PASS

- [ ] **Step 2: 実機テスト**

`docs/manual-testing.md` の「Transport Ladder 3: BLE 段」を実機で通す。Mac 側は `scripts/bundle-app.sh` → 既存プロセス `kill -9` → `open`(Bluetooth 許可ダイアログ)。Android は `installDebug`。結果をユーザーに報告し、`superpowers:finishing-a-development-branch` でマージ方法を決める。
