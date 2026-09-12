# Phase 6: ピンチズーム + UDP 移動パケット 実装計画

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 2 本指ピンチで Mac のズーム（⌘+ / ⌘−）を操作できるようにし、カーソル移動 `mv` を UDP でも送れるようにする（UDP が通らない環境では自動で従来の WebSocket に戻る）。

**Architecture:** ピンチは `GestureInterpreter` の TwoFinger モードに「2 点間距離の変化がしきい値を超えたらピンチ」という分岐を足し、`TrackpadAction.Zoom(scale)` → `zoom {s}` を送る。Mac 側は純粋な `ZoomStepper`（log スケールを積算し 1.25 倍ごとに ±1 ステップ）が出したステップ数だけ `⌘=` / `⌘-` を押す（macOS に公開のピンチ注入 API が無いためキー方式）。UDP は既存 WebSocket セッションに紐づく **セッション ID（`udpSid`）を `ready` で配り**、UDP データグラム（同じ JSON + `sid`）を Mac の UDP リスナが `sid` で認証して注入する。Android は接続確立後に UDP `ping` → `pong` の疎通確認を 1 回行い、通れば `mv` を UDP、ダメなら WebSocket のまま。純粋ロジックは `ZoomStepper`（Mac）、`UdpGate`（Mac、データグラムの sid 検証と剥がし）、`UdpCodec`（Android、データグラムの組立/判定）、`GestureInterpreter` のピンチ判定。

**Tech Stack:** Kotlin 2.3 / Compose / `DatagramSocket` / coroutines（Android）。Swift 6 / Network.framework `NWListener(using: .udp)` / CoreGraphics（Mac）。プロトコル v1 の**後方互換の拡張**（`ready.udpSid` は省略可、UDP は追加チャネル）。

**Spec:** `docs/superpowers/specs/2026-09-12-android-mac-trackpad-design.md`（§3 protocol `zoom`、§5.1 GestureInterpreter「ピンチ: Zoom（ストレッチ）」、§8 Phase 6「UDP、ピンチズーム」）。設計判断（ズームをキー送信に変換、UDP は sid 認証 + 疎通確認付きフォールバック）はこの計画で確定する。

## Global Constraints

- ブランチは `main` から切る（SDD スキルが worktree/branch を用意）。マージ先は `main`。
- プロトコル拡張は後方互換に限る：`ready` に省略可能フィールド `udpSid: string` を追加。UDP データグラムは WebSocket と同じ JSON オブジェクトに `sid: string` を加えたもの。UDP で受け付けるのは `mv` と `ping` のみ（他は破棄）。`ping` には UDP で `{"t":"pong"}` を送信元へ返す。`sid` が認証済みセッションのものでなければ黙って破棄。UDP ポートは **47800/udp**（TCP と同番号）。`protocol/PROTOCOL.md` を更新し、fixture `ready.json` に `udpSid` を入れ、`udp_mv.json` を追加する（fixture 総数 17 → 18。両側のテストの件数アサートを 18 に）。
- `udpSid` は Mac がセッションごとに生成する 32 桁 hex 乱数（`UUID().uuidString` からハイフンを除いた小文字で可）。認証成功時点から有効、セッション close で無効。
- ピンチ判定：2 本指接地時の 2 点間距離 `d0` から `|d - d0| >= pinchThresholdPx`（コンストラクタ引数、デフォルト `40f`）になった時点で PINCH に入る。PINCH 中は Scroll/Fling/2 本指タップを出さず、距離の変化ごとに `Zoom(scale = d / dPrev)` を出す（`dPrev` は前回イベント時の距離）。指が 1 本になったら以降は何も出さない（既存の ENDED 挙動）。
- Mac の `ZoomStepper`：`feed(scale:, at:)` は `ln(scale)` を積算し、`|acc| >= ln(1.25)` ごとに ±1 ステップを返して同量を差し引く。前回 `feed` から **0.5 秒以上**空いたら積算をリセット（新しいピンチとみなす）。ズームイン = `⌘=`（keyCode 24）、ズームアウト = `⌘-`（keyCode 27）。
- UDP の Android 側：設定 `udpMove: Boolean = true`（設定画面に Switch「移動を UDP で送る（低遅延。通らない環境では自動で TCP）」）。`ready` に `udpSid` があり `udpMove` が ON のとき、`ping` を送って **1 秒以内**に `pong` が返れば UDP を有効化。有効中は `mv` のみ UDP、それ以外は従来どおり WebSocket。切断・再接続・設定 OFF で UDP を無効化。ヘッダの接続表示に UDP 使用中は ` · UDP` を付ける。
- 感度・反転などの既存設定の適用位置は変えない（UDP は送信経路だけ差し替える）。
- Swift/Kotlin ともテスト出力は pristine（警告なし）。
- ビルド/テスト：Mac `cd mac-companion && swift build && swift test`、Android `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest`。実機は `./gradlew :app:installDebug`、Mac は `scripts/bundle-app.sh`（署名は Phase 5 で安定化済み。再ビルド後は `kill -9` → `open` のみ）。
- コミットメッセージ末尾に付ける：
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JfyZCAejPeSyMX3NTzfJTU
  ```
- **実機テストの注意**：普段の USB + `adb reverse` は TCP しか転送しないので UDP は自動的に無効（` · UDP` が付かない）になるのが正しい挙動。UDP の検証は Wi-Fi 経由の実 IP でペアリングして行う。

## File Structure（Phase 6 で触るもの）

```
protocol/PROTOCOL.md                                  （拡張: ready.udpSid、UDP チャネル）
protocol/fixtures/ready.json                          （変更: udpSid 追加）
protocol/fixtures/udp_mv.json                         （新規）
mac-companion/Sources/TrackpadCore/Message.swift      （拡張: ready udpSid）
mac-companion/Sources/TrackpadCore/SessionStateMachine.swift （拡張: udpSid を ready に載せる）
mac-companion/Sources/TrackpadCore/ZoomStepper.swift  （新規: 純粋）
mac-companion/Sources/TrackpadCore/UdpGate.swift      （新規: 純粋。sid 検証 + Message 化）
mac-companion/Tests/TrackpadCoreTests/MessageTests.swift            （件数 18、ready の udpSid）
mac-companion/Tests/TrackpadCoreTests/SessionStateMachineTests.swift（ready の udpSid）
mac-companion/Tests/TrackpadCoreTests/ZoomStepperTests.swift        （新規）
mac-companion/Tests/TrackpadCoreTests/UdpGateTests.swift            （新規）
mac-companion/Sources/TrackpadCompanion/EventInjector.swift （拡張: .zoom）
mac-companion/Sources/TrackpadCompanion/Session.swift       （拡張: udpSid 生成、認証時に登録）
mac-companion/Sources/TrackpadCompanion/Server.swift        （拡張: sid レジストリ、UdpServer 起動、順序保証付き注入）
mac-companion/Sources/TrackpadCompanion/UdpServer.swift     （新規: NWListener udp）

android-app/app/src/main/java/dev/eikichi/mactrackpad/
  protocol/Message.kt                 （拡張: Ready.udpSid）
  gesture/GestureInterpreter.kt       （拡張: PINCH モード、Zoom）
  net/UdpCodec.kt                     （新規: 純粋）
  net/UdpChannel.kt                   （新規: DatagramSocket、probe/sendMv）
  net/ConnectionManager.kt            （拡張: udpSid 受領、probe、mv 経路切替、udpActive）
  settings/Settings.kt                （拡張: udpMove）
  ui/SettingsScreen.kt                （拡張: Switch）
  ui/TrackpadScreen.kt                （拡張: Zoom 送信、UDP 表示）
  AppViewModel.kt / MainActivity.kt   （拡張: udpMove 配線、udpActive 表示）
android-app/app/src/test/java/dev/eikichi/mactrackpad/
  protocol/MessageTest.kt             （件数 18、Ready.udpSid）
  gesture/GestureInterpreterTest.kt   （ピンチ 3 本）
  net/UdpCodecTest.kt                 （新規）
docs/manual-testing.md / README.md
```

---

### Task 1: プロトコル拡張（PROTOCOL.md、fixtures、両側の `Message`）

**Files:**
- Modify: `protocol/PROTOCOL.md`
- Modify: `protocol/fixtures/ready.json`
- Create: `protocol/fixtures/udp_mv.json`
- Modify: `mac-companion/Sources/TrackpadCore/Message.swift`
- Modify: `mac-companion/Sources/TrackpadCore/SessionStateMachine.swift`
- Modify: `mac-companion/Tests/TrackpadCoreTests/MessageTests.swift`
- Modify: `mac-companion/Tests/TrackpadCoreTests/SessionStateMachineTests.swift`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt`
- Modify: `android-app/app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt`

**Interfaces:**
- Produces:
  - Swift: `case ready(hostName: String, udpSid: String?)`; `SessionStateMachine.init(hostName:macAddr:udpSid: String? = nil)` が `.send(.ready(hostName:udpSid:))` を返す。
  - Kotlin: `data class Ready(val hostName: String, val udpSid: String? = null)`（`explicitNulls = false` により null は省略）。

- [ ] **Step 1: PROTOCOL.md に追記**

`ready` の行を `| M→A | ready | hostName:string, udpSid?:string | 認証済み。udpSid があれば UDP チャネルが使える |` に変え、表の後に節を追加：

```markdown
## UDP チャネル（省略可、v1 互換拡張）

Mac は 47800/udp でも待ち受ける。`ready.udpSid` を受け取った Android は、同じ JSON オブジェクトに `sid: string` を加えたデータグラムを送れる。

| 方向 | t | 追加フィールド | 説明 |
|---|---|---|---|
| A→M | ping | sid | 疎通確認。Mac は送信元へ UDP で `{"t":"pong"}` を返す |
| A→M | mv | sid | カーソル相対移動。WebSocket の `mv` と同じ意味 |

- `sid` が認証済みセッションのものでないデータグラムは黙って破棄する。`mv`/`ping` 以外も破棄する
- UDP は到達保証が無いので Android は接続ごとに `ping`→`pong`（1 秒）で疎通を確認し、通った場合のみ `mv` を UDP で送る。`pong` が無ければ従来どおり WebSocket で送る
- `udpSid` はセッション close で無効になる。再接続すると新しい `udpSid` が配られる
```

- [ ] **Step 2: fixtures**

`protocol/fixtures/ready.json` → `{"t":"ready","hostName":"Mac Studio","udpSid":"0123456789abcdef0123456789abcdef"}`
`protocol/fixtures/udp_mv.json`（新規） → `{"t":"mv","dx":1.5,"dy":-0.5,"sid":"0123456789abcdef0123456789abcdef"}`

- [ ] **Step 3: Swift `Message`**

`case ready(hostName: String, udpSid: String?)`。`Keys` に `udpSid` を追加。decode: `self = .ready(hostName: try c.decode(String.self, forKey: .hostName), udpSid: try c.decodeIfPresent(String.self, forKey: .udpSid))`。encode: `try c.encode(hostName, forKey: .hostName); try c.encodeIfPresent(udpSid, forKey: .udpSid)`。

`SessionStateMachine`：`private let udpSid: String?` と `public init(hostName: String, macAddr: String, udpSid: String? = nil)`、`.authSucceeded` で `.send(.ready(hostName: hostName, udpSid: udpSid))`。

テスト：`MessageTests.testDecodesEveryFixtureAndRoundTrips` の件数を 18 に。追加：

```swift
    func testReadyCarriesOptionalUdpSid() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("ready")),
                       .ready(hostName: "Mac Studio", udpSid: "0123456789abcdef0123456789abcdef"))
        let bare = try Message.decode(Data(#"{"t":"ready","hostName":"X"}"#.utf8))
        XCTAssertEqual(bare, .ready(hostName: "X", udpSid: nil))
        let obj = try JSONSerialization.jsonObject(with: try bare.encode()) as? [String: Any]
        XCTAssertNil(obj?["udpSid"])
    }

    func testUdpMvFixtureDecodesIgnoringSid() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("udp_mv")), .mv(dx: 1.5, dy: -0.5))
    }
```

`SessionStateMachineTests`：既存の `.send(.ready(hostName: "Mac Studio"))` を `.send(.ready(hostName: "Mac Studio", udpSid: nil))` に。追加：

```swift
    func testReadyCarriesUdpSidWhenConfigured() {
        var sm = SessionStateMachine(hostName: "Mac Studio", macAddr: "aa:bb:cc:dd:ee:ff", udpSid: "sid1")
        _ = sm.handle(.received(.hello(v: 1, deviceId: "d", name: "n", token: "t")))
        XCTAssertEqual(sm.handle(.authSucceeded), [.send(.ready(hostName: "Mac Studio", udpSid: "sid1"))])
    }
```

（`hello` の組み立ては既存テストの書き方に合わせる。）

- [ ] **Step 4: Kotlin `Message`**

`@Serializable @SerialName("ready") data class Ready(val hostName: String, val udpSid: String? = null) : Message()`。`MessageTest.everyFixtureDecodesAndRoundTrips` の件数を 18 に。追加：

```kotlin
    @Test
    fun readyCarriesOptionalUdpSid() {
        assertEquals(Message.Ready("Mac Studio", "0123456789abcdef0123456789abcdef"),
            Wire.decode(File(fixtures, "ready.json").readText()))
        assertEquals(Message.Ready("X"), Wire.decode("""{"t":"ready","hostName":"X"}"""))
        assertEquals("""{"t":"ready","hostName":"X"}""", Wire.encode(Message.Ready("X")))
    }

    @Test
    fun udpMvFixtureDecodesIgnoringSid() {
        assertEquals(Message.Mv(1.5f, -0.5f), Wire.decode(File(fixtures, "udp_mv.json").readText()))
    }
```

- [ ] **Step 5: 両側のテスト**

Run: `cd mac-companion && swift test 2>&1 | grep -E "Executed [0-9]+ tests|error" | tail -2; cd ../android-app && ./gradlew :app:testDebugUnitTest -q 2>&1 | tail -3; echo "exit=${PIPESTATUS[0]}"`
Expected: Mac 41 tests（38 + 3）PASS、Android green。`ConnectionManager.handle` の `is Message.Ready -> onReady(msg.hostName)` は名前付きプロパティなのでそのまま通る。Mac `Session` は `SessionStateMachine(hostName:macAddr:)` のままで通る（udpSid デフォルト nil）。

- [ ] **Step 6: コミット**

```bash
git add protocol mac-companion/Sources/TrackpadCore/Message.swift mac-companion/Sources/TrackpadCore/SessionStateMachine.swift mac-companion/Tests android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt
git commit -m "feat(protocol): optional ready.udpSid and UDP mv/ping datagrams with sid"
```

---

### Task 2: ピンチ判定（Android、純粋）+ `Zoom` 送信

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt`
- Modify: `android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt`

**Interfaces:**
- Produces: `data class Zoom(val scale: Float) : TrackpadAction`；コンストラクタ末尾に `val pinchThresholdPx: Float = 40f`。`TrackpadScreen` は `is TrackpadAction.Zoom -> onSend(Message.Zoom(a.scale))`。
- 挙動：TWO モードで `onMove` のたびに 2 点間距離 `d` を計算。`pinching == false` かつ `|d - pinchStartDist| >= pinchThresholdPx` → `pinching = true`, `pinchLastDist = d`, `twoFingerTapPending = false`、このイベントでは何も出さない（Scroll も出さない）。`pinching == true` → `d != pinchLastDist` なら `Zoom(d / pinchLastDist)`、`pinchLastDist = d`。Scroll/速度サンプリングは行わない。`onUp` で PINCH 中は Fling を出さない。`onDown` の 2 本目で `pinchStartDist = 距離`, `pinching = false`。`reset()` で両方リセット。

- [ ] **Step 1: 失敗するテストを書く**

```kotlin
    @Test
    fun pinchOutEmitsZoomGreaterThanOne() {
        val g = gi()   // pinchThresholdPx = 40
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)                 // d0 = 100
        assertEquals(emptyList<TrackpadAction>(), g.onMove(1, 250f, 100f, 20))   // d = 150: crosses threshold, nothing yet
        val a = g.onMove(1, 300f, 100f, 30)         // d = 200 → scale 200/150
        assertEquals(1, a.size)
        val z = a[0] as TrackpadAction.Zoom
        assertEquals(200f / 150f, z.scale, 0.001f)
        assertTrue(g.onMove(0, 100f, 100f, 40).isEmpty())   // no distance change → nothing
    }

    @Test
    fun pinchSuppressesScrollAndRightClickAndFling() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        g.onMove(1, 260f, 100f, 20)                 // pinch engaged
        val a = g.onMove(0, 90f, 100f, 25)          // both fingers moved → only Zoom, never Scroll
        assertTrue(a.all { it is TrackpadAction.Zoom })
        val up1 = g.onUp(0, 90f, 100f, 60)
        val up2 = g.onUp(1, 260f, 100f, 70)
        assertTrue((up1 + up2).none { it is TrackpadAction.Click || it is TrackpadAction.Fling || it is TrackpadAction.Scroll })
    }

    @Test
    fun smallDistanceChangeStaysScroll() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        val a = g.onMove(1, 220f, 110f, 20)         // d = ~122, below 40px change → still scrolling
        assertTrue(a.any { it is TrackpadAction.Scroll })
        assertTrue(a.none { it is TrackpadAction.Zoom })
    }
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.gesture.GestureInterpreterTest' 2>&1 | tail -15`
Expected: コンパイルエラー（`Zoom` 未定義）

- [ ] **Step 3: 実装**

`TrackpadAction` に `data class Zoom(val scale: Float) : TrackpadAction` を追加。コンストラクタ末尾に `val pinchThresholdPx: Float = 40f`。フィールド追加：

```kotlin
    // Pinch bookkeeping (two fingers). Engages once the inter-finger distance departs from its
    // value at second-finger-down by pinchThresholdPx; from then on only Zoom is emitted.
    private var pinching = false
    private var pinchStartDist = 0f
    private var pinchLastDist = 0f

    private fun fingerDistance(): Float {
        if (pointers.size < 2) return 0f
        val it = pointers.values.iterator()
        val a = it.next(); val b = it.next()
        return hypot(a.x - b.x, a.y - b.y)
    }
```

`onDown` の `2 ->` 分岐に `pinching = false; pinchStartDist = fingerDistance(); pinchLastDist = pinchStartDist` を追加（`recomputeCentroid()` の隣）。

`onMove` の `Mode.TWO ->` を置き換え：

```kotlin
            Mode.TWO -> {
                val d = fingerDistance()
                if (!pinching && abs(d - pinchStartDist) >= pinchThresholdPx) {
                    pinching = true
                    pinchLastDist = d
                    twoFingerTapPending = false
                    recomputeCentroid()
                    return emptyList()
                }
                if (pinching) {
                    if (d == pinchLastDist || pinchLastDist == 0f) return emptyList()
                    val s = d / pinchLastDist
                    pinchLastDist = d
                    return listOf(TrackpadAction.Zoom(s))
                }
                val (cx, cy) = centroid()
                val sdx = cx - lastCentroidX
                val sdy = cy - lastCentroidY
                lastCentroidX = cx; lastCentroidY = cy
                sampleVelocity(cx, cy, timeMs)
                if (sdx == 0f && sdy == 0f) emptyList()
                else listOf(TrackpadAction.Scroll(sdx, sdy))
            }
```

（`import kotlin.math.abs` を追加。）`onUp` の Fling 判定 `if (!emittedRightClick && hypot(...) >= MIN_FLING_PX_PER_S)` に `&& !pinching` を足す。`reset()` に `pinching = false; pinchStartDist = 0f; pinchLastDist = 0f` を追加。

`TrackpadScreen.kt` のアクション分岐に追加：

```kotlin
                                    is TrackpadAction.Zoom -> {
                                        stopInertia()
                                        onSend(Message.Zoom(a.scale))
                                    }
```

- [ ] **Step 4: テストが通ることを確認**

Run: `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest -q 2>&1 | grep -iE "warning|error|FAIL"; echo "exit=${PIPESTATUS[0]}"`
Expected: 出力なし、`exit=0`（GestureInterpreterTest 28 本）

- [ ] **Step 5: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt
git commit -m "feat(android): two-finger pinch emits Zoom and sends zoom messages"
```

---

### Task 3: `ZoomStepper`（Mac、純粋）+ `EventInjector.zoom`

**Files:**
- Create: `mac-companion/Sources/TrackpadCore/ZoomStepper.swift`
- Create: `mac-companion/Tests/TrackpadCoreTests/ZoomStepperTests.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/EventInjector.swift`

**Interfaces:**
- Produces:
  ```swift
  public struct ZoomStepper: Sendable {
      public init(stepRatio: Double = 1.25, resetAfter: TimeInterval = 0.5)
      /// Returns the number of zoom steps to apply now (+ = in, − = out).
      public mutating func feed(scale: Double, at time: TimeInterval) -> Int
  }
  ```
- `EventInjector`：`private var zoom = ZoomStepper()`；`case let .zoom(s): let n = zoom.feed(scale: s, at: Date().timeIntervalSinceReferenceDate); for _ in 0..<abs(n) { text.press(KeyStroke(keyCode: n > 0 ? 24 : 27, flags: .maskCommand)) }`（`handle` の `.wakeDisplay` の前に追加）。`handleMouse` の `default` コメントを `// nothing else reaches here` に。

- [ ] **Step 1: 失敗するテストを書く**

```swift
// mac-companion/Tests/TrackpadCoreTests/ZoomStepperTests.swift
import XCTest
@testable import TrackpadCore

final class ZoomStepperTests: XCTestCase {
    func testAccumulatesUntilStepRatio() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 1.1, at: 0.00), 0)
        XCTAssertEqual(z.feed(scale: 1.1, at: 0.05), 0)   // 1.21 < 1.25
        XCTAssertEqual(z.feed(scale: 1.1, at: 0.10), 1)   // 1.331 ≥ 1.25 → one step, remainder kept
        XCTAssertEqual(z.feed(scale: 1.2, at: 0.15), 1)   // remainder 1.0648 × 1.2 = 1.278 ≥ 1.25
    }

    func testZoomOutIsNegative() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 0.5, at: 0), -3)     // ln(0.5)/ln(1.25) = -3.1 → -3
    }

    func testBigJumpYieldsMultipleSteps() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 2.0, at: 0), 3)      // ln2/ln1.25 = 3.1 → 3
    }

    func testIdleGapResetsAccumulator() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 1.2, at: 0), 0)
        XCTAssertEqual(z.feed(scale: 1.1, at: 1.0), 0)    // 1s gap: 1.2 forgotten, 1.1 alone < 1.25
    }

    func testScaleOneOrInvalidIsNoop() {
        var z = ZoomStepper()
        XCTAssertEqual(z.feed(scale: 1.0, at: 0), 0)
        XCTAssertEqual(z.feed(scale: 0, at: 0.1), 0)
        XCTAssertEqual(z.feed(scale: .nan, at: 0.2), 0)
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd mac-companion && swift test --filter ZoomStepperTests 2>&1 | tail -3`
Expected: コンパイルエラー

- [ ] **Step 3: 実装**

```swift
// mac-companion/Sources/TrackpadCore/ZoomStepper.swift
import Foundation

/// Converts a stream of multiplicative pinch scale factors into discrete zoom steps: every
/// `stepRatio`× of accumulated scale yields one step. Idle gaps reset the accumulator so a new
/// pinch starts clean.
public struct ZoomStepper: Sendable {
    private let stepLog: Double
    private let resetAfter: TimeInterval
    private var acc: Double = 0
    private var last: TimeInterval?

    public init(stepRatio: Double = 1.25, resetAfter: TimeInterval = 0.5) {
        stepLog = log(stepRatio)
        self.resetAfter = resetAfter
    }

    public mutating func feed(scale: Double, at time: TimeInterval) -> Int {
        guard scale.isFinite, scale > 0 else { return 0 }
        if let last, time - last > resetAfter { acc = 0 }
        last = time
        acc += log(scale)
        let steps = Int((acc / stepLog).rounded(.towardZero))
        acc -= Double(steps) * stepLog
        return steps
    }
}
```

`EventInjector.swift`：`private var zoom = ZoomStepper()` を追加し、`handle` に：

```swift
        case let .zoom(s):
            let n = zoom.feed(scale: s, at: Date().timeIntervalSinceReferenceDate)
            for _ in 0..<abs(n) {
                text.press(KeyStroke(keyCode: n > 0 ? 24 : 27, flags: .maskCommand))   // ⌘= / ⌘-
            }
```

- [ ] **Step 4: テスト**

Run: `cd mac-companion && swift build 2>&1 | grep -ciE "warning|error"; swift test 2>&1 | grep -E "Executed [0-9]+ tests" | tail -1`
Expected: `0`、`Executed 46 tests`（41 + 5）

- [ ] **Step 5: コミット**

```bash
git add mac-companion/Sources/TrackpadCore/ZoomStepper.swift mac-companion/Tests/TrackpadCoreTests/ZoomStepperTests.swift mac-companion/Sources/TrackpadCompanion/EventInjector.swift
git commit -m "feat(mac): zoom messages drive ⌘= / ⌘- via ZoomStepper"
```

---

### Task 4: UDP 受信（Mac）— `UdpGate`（純粋）、sid レジストリ、`UdpServer`

**Files:**
- Create: `mac-companion/Sources/TrackpadCore/UdpGate.swift`
- Create: `mac-companion/Tests/TrackpadCoreTests/UdpGateTests.swift`
- Create: `mac-companion/Sources/TrackpadCompanion/UdpServer.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/Session.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/Server.swift`

**Interfaces:**
- Produces:
  ```swift
  // TrackpadCore
  public enum UdpGate {
      public enum Verdict: Equatable, Sendable { case inject(Message), pong, drop }
      /// Parses one datagram: requires a top-level "sid" accepted by `isValidSid`; `ping` → .pong,
      /// `mv` → .inject, anything else → .drop.
      public static func classify(_ data: Data, isValidSid: (String) -> Bool) -> Verdict
  }
  // TrackpadCompanion
  final class UdpServer: @unchecked Sendable {
      init(port: UInt16, isValidSid: @escaping @Sendable (String) -> Bool, inject: @escaping @Sendable (Message) -> Void)
      func start()
  }
  ```
- `Session`：`let udpSid: String`（init で `UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()`）、`SessionStateMachine(hostName:macAddr:udpSid: udpSid)`、init に `onAuthenticated: @escaping @Sendable (String, String) -> Void = { _, _ in }`（sessionId, udpSid）を追加し、`authenticated = true` にする 2 箇所の直後で `onAuthenticated(id, udpSid)` を呼ぶ。
- `Server`：`private var activeSids: [String: String] = [:]`（sessionId → sid、`lock` 保護）。`newConnectionHandler` で `onAuthenticated: { [weak self] id, sid in self?.registerSid(id, sid) }` を渡す。`remove(id:)` で `activeSids` からも削除。`func isValidSid(_ s: String) -> Bool { lock.withLock { activeSids.values.contains(s) } }`。`start()` の末尾で `UdpServer(port: Self.port, isValidSid: { [weak self] in self?.isValidSid($0) ?? false }, inject: { [weak self] m in self?.udpInbox.yield(m) })` を生成・`start()`。順序保証のため `private let (udpStream, udpInbox) = AsyncStream<Message>.makeStream()` を持ち、`start()` で `Task { @MainActor [injector] in for await m in udpStream { await injector.handle(m) } }` を起動。

- [ ] **Step 1: 失敗するテストを書く**

```swift
// mac-companion/Tests/TrackpadCoreTests/UdpGateTests.swift
import XCTest
@testable import TrackpadCore

final class UdpGateTests: XCTestCase {
    private let ok: (String) -> Bool = { $0 == "good" }

    func testMvWithValidSidIsInjected() {
        let d = Data(#"{"t":"mv","dx":1.5,"dy":-0.5,"sid":"good"}"#.utf8)
        XCTAssertEqual(UdpGate.classify(d, isValidSid: ok), .inject(.mv(dx: 1.5, dy: -0.5)))
    }

    func testPingWithValidSidIsPong() {
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"ping","sid":"good"}"#.utf8), isValidSid: ok), .pong)
    }

    func testBadOrMissingSidIsDropped() {
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"mv","dx":1,"dy":1,"sid":"bad"}"#.utf8), isValidSid: ok), .drop)
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"mv","dx":1,"dy":1}"#.utf8), isValidSid: ok), .drop)
    }

    func testOnlyMvAndPingAreAccepted() {
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"click","b":"l","n":1,"sid":"good"}"#.utf8), isValidSid: ok), .drop)
        XCTAssertEqual(UdpGate.classify(Data(#"{"t":"txt","s":"x","sid":"good"}"#.utf8), isValidSid: ok), .drop)
    }

    func testGarbageIsDropped() {
        XCTAssertEqual(UdpGate.classify(Data("not json".utf8), isValidSid: ok), .drop)
        XCTAssertEqual(UdpGate.classify(Data(#"[1,2]"#.utf8), isValidSid: ok), .drop)
    }

    func testFixtureRoundTrip() throws {
        XCTAssertEqual(UdpGate.classify(try Fixtures.load("udp_mv"), isValidSid: { $0 == "0123456789abcdef0123456789abcdef" }),
                       .inject(.mv(dx: 1.5, dy: -0.5)))
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd mac-companion && swift test --filter UdpGateTests 2>&1 | tail -3`
Expected: コンパイルエラー

- [ ] **Step 3: `UdpGate.swift`**

```swift
// mac-companion/Sources/TrackpadCore/UdpGate.swift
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
        case .mv: return .inject(msg)
        default: return .drop
        }
    }
}
```

- [ ] **Step 4: `UdpServer.swift`**

```swift
// mac-companion/Sources/TrackpadCompanion/UdpServer.swift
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
```

- [ ] **Step 5: `Session.swift`**

`let udpSid = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()` をプロパティに追加。init に `onAuthenticated: @escaping @Sendable (String, String) -> Void = { _, _ in }` を追加して保持。`self.machine = SessionStateMachine(hostName: hostName, macAddr: macAddr, udpSid: udpSid)`。`.verifyPin` 成功時と `.authenticate` 成功時の `authenticated = true` の直後に `onAuthenticated(id, udpSid)`。

- [ ] **Step 6: `Server.swift`**

```swift
    private var activeSids: [String: String] = [:]      // sessionId → udpSid, under `lock`
    private var udp: UdpServer?
    private let udpPipe = AsyncStream<Message>.makeStream()

    func isValidSid(_ sid: String) -> Bool { lock.withLock { activeSids.values.contains(sid) } }
    private func registerSid(_ id: String, _ sid: String) { lock.withLock { activeSids[id] = sid } }
```

`remove(id:)` を `lock.withLock { _ = sessions.removeValue(forKey: id); _ = activeSids.removeValue(forKey: id) }` に。`Session(...)` 生成に `onAuthenticated: { [weak self] id, sid in self?.registerSid(id, sid) }` を追加。`start()` の `listener = l` の後に：

```swift
            // UDP fast path for `mv`: datagrams are authenticated by udpSid and injected in order
            // through a single MainActor consumer so they never interleave out of sequence.
            let injector = self.injector
            let stream = udpPipe.stream
            Task { @MainActor in for await m in stream { await injector.handle(m) } }
            let u = UdpServer(port: Self.port,
                              isValidSid: { [weak self] in self?.isValidSid($0) ?? false },
                              inject: { [weak self] m in self?.udpPipe.continuation.yield(m) })
            u.start()
            udp = u
```

（`AsyncStream.makeStream()` は macOS 14 で利用可。`EventInjector` は `@MainActor` なのでクロージャ内の `injector` キャプチャに Sendable 警告が出る場合は `nonisolated(unsafe) let injector` ではなく、`Task { @MainActor [weak self] in guard let inj = self?.injector ... }` の形にする。警告ゼロを維持。）

- [ ] **Step 7: ビルドとテスト**

Run: `cd mac-companion && swift build 2>&1 | grep -ciE "warning|error"; swift test 2>&1 | grep -E "Executed [0-9]+ tests" | tail -1`
Expected: `0`、`Executed 52 tests`（46 + 6）

- [ ] **Step 8: コミット**

```bash
git add mac-companion/Sources mac-companion/Tests
git commit -m "feat(mac): UDP listener injects sid-authenticated mv datagrams and answers ping"
```

---

### Task 5: UDP 送信（Android）— `UdpCodec`（純粋）、`UdpChannel`、`ConnectionManager`、設定、表示

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpCodec.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpCodecTest.kt`
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpChannel.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/settings/Settings.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/SettingsScreen.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt`

**Interfaces:**
- Produces:
  ```kotlin
  object UdpCodec {
      fun ping(sid: String): ByteArray          // {"t":"ping","sid":...}
      fun mv(sid: String, dx: Float, dy: Float): ByteArray
      fun isPong(data: ByteArray, len: Int): Boolean
  }
  class UdpChannel(host: String, port: Int, private val sid: String) : Closeable {
      /** ping → pong within timeoutMs? Runs on Dispatchers.IO. */
      suspend fun probe(timeoutMs: Long): Boolean
      fun sendMv(dx: Float, dy: Float)          // fire-and-forget, swallows IOException
      override fun close()
  }
  // ConnectionManager
  val udpActive: StateFlow<Boolean>
  fun setUdpEnabled(enabled: Boolean)
  // Settings
  val udpMove: Boolean = true
  // TrackpadScreen (末尾に追加)
  udpActive: Boolean = false
  ```
- `ConnectionManager` の変更：`private var udp: UdpChannel? = null`, `private var udpEnabled = true`, `private var udpSid: String? = null`, `private val _udpActive = MutableStateFlow(false)`。`handle`: `is Message.Ready -> { udpSid = msg.udpSid; onReady(msg.hostName) }`。`onReady` の末尾で `startUdp()`：`udp?.close(); udp = null; _udpActive.value = false; val sid = udpSid; val (host, port, _) = target ?: return; if (udpEnabled && sid != null) scope.launch(conn) { val ch = UdpChannel(host, port, sid); val ok = ch.probe(1000); if (_state.value is ConnectionState.Connected && udpSid == sid && udpEnabled) { if (ok) { udp = ch; _udpActive.value = true } else ch.close() } else ch.close() }`。flushJob: `coalescer.drain()?.let { (dx, dy) -> val u = udp; if (u != null) u.sendMv(dx, dy) else socket?.send(Wire.encode(Message.Mv(dx, dy))) }`。`closed()`: `udp?.close(); udp = null; udpSid = null; _udpActive.value = false`。`setUdpEnabled(e)`: `scope.launch(conn) { udpEnabled = e; if (!e) { udp?.close(); udp = null; _udpActive.value = false } else if (_state.value is ConnectionState.Connected && udp == null) startUdp() }`。
- `Settings.udpMove` を追加（key `udpMove`、`toSettings()` と `update` に 1 行ずつ）。`SettingsScreen` に `SettingSwitch("移動を UDP で送る（低遅延。通らない環境では自動で TCP）", settings.udpMove) { v -> onUpdate { it.copy(udpMove = v) } }`。`AppViewModel.init` の settings collector に `connection.setUdpEnabled(it.udpMove)` を追加。`val udpActive = connection.udpActive`。`MainActivity`: `val udpActive by vm.udpActive.collectAsStateWithLifecycle()` → `TrackpadScreen(..., udpActive = udpActive)`。`TrackpadScreen` の Connected 表示を `"● $hostName" + if (udpActive) " · UDP" else ""` に。

- [ ] **Step 1: 失敗するテストを書く**

```kotlin
// android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpCodecTest.kt
package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpCodecTest {
    @Test
    fun pingCarriesTypeAndSid() {
        val obj = Wire.json.parseToJsonElement(String(UdpCodec.ping("abc"))) as JsonObject
        assertEquals(JsonPrimitive("ping"), obj["t"])
        assertEquals(JsonPrimitive("abc"), obj["sid"])
        assertEquals(setOf("t", "sid"), obj.keys)
    }

    @Test
    fun mvDecodesAsMvOnTheWireAndCarriesSid() {
        val bytes = UdpCodec.mv("abc", 1.5f, -0.5f)
        assertEquals(Message.Mv(1.5f, -0.5f), Wire.decode(String(bytes)))   // sid is ignored by Wire
        val obj = Wire.json.parseToJsonElement(String(bytes)) as JsonObject
        assertEquals(JsonPrimitive("abc"), obj["sid"])
    }

    @Test
    fun isPongMatchesOnlyPong() {
        val pong = """{"t":"pong"}""".toByteArray()
        assertTrue(UdpCodec.isPong(pong, pong.size))
        val ping = """{"t":"ping"}""".toByteArray()
        assertFalse(UdpCodec.isPong(ping, ping.size))
        assertFalse(UdpCodec.isPong("garbage".toByteArray(), 7))
        // trailing buffer bytes beyond len must be ignored
        val padded = pong + ByteArray(8)
        assertTrue(UdpCodec.isPong(padded, pong.size))
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.UdpCodecTest' 2>&1 | tail -10`
Expected: コンパイルエラー

- [ ] **Step 3: `UdpCodec.kt` と `UdpChannel.kt`**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpCodec.kt
package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.protocol.Wire
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Builds and recognises the UDP datagrams of the protocol's optional UDP channel. Pure. */
object UdpCodec {
    private fun withSid(m: Message, sid: String): ByteArray {
        val obj = Wire.json.parseToJsonElement(Wire.encode(m)).jsonObject
        return JsonObject(obj + ("sid" to JsonPrimitive(sid))).toString().toByteArray()
    }

    fun ping(sid: String): ByteArray = withSid(Message.Ping, sid)

    fun mv(sid: String, dx: Float, dy: Float): ByteArray = withSid(Message.Mv(dx, dy), sid)

    fun isPong(data: ByteArray, len: Int): Boolean =
        runCatching {
            Wire.json.parseToJsonElement(String(data, 0, len)).jsonObject["t"]?.jsonPrimitive?.content == "pong"
        }.getOrDefault(false)
}
```

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpChannel.kt
package dev.eikichi.mactrackpad.net

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** One UDP socket to the Mac for the `mv` fast path. `probe` must succeed before `sendMv` is used. */
class UdpChannel(host: String, private val port: Int, private val sid: String) : Closeable {
    companion object { private const val TAG = "Udp" }
    private val addr: InetAddress = InetAddress.getByName(host)
    private val socket = DatagramSocket()

    suspend fun probe(timeoutMs: Long): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val ping = UdpCodec.ping(sid)
            socket.soTimeout = timeoutMs.toInt()
            socket.send(DatagramPacket(ping, ping.size, addr, port))
            val buf = ByteArray(256)
            val pkt = DatagramPacket(buf, buf.size)
            socket.receive(pkt)
            UdpCodec.isPong(buf, pkt.length)
        }.getOrElse { e ->
            if (e !is SocketTimeoutException) Log.w(TAG, "probe failed: ${e.message}")
            false
        }
    }

    fun sendMv(dx: Float, dy: Float) {
        val b = UdpCodec.mv(sid, dx, dy)
        runCatching { socket.send(DatagramPacket(b, b.size, addr, port)) }
            .onFailure { Log.w(TAG, "send failed: ${it.message}") }
    }

    override fun close() { runCatching { socket.close() } }
}
```

- [ ] **Step 4: `ConnectionManager` / `Settings` / UI / ViewModel を Interfaces のとおりに変更**

`ConnectionManager` の `UdpChannel(...)` 生成は `InetAddress.getByName` を呼ぶため `Dispatchers.IO` で行う：`val ch = withContext(Dispatchers.IO) { runCatching { UdpChannel(host, port, sid) }.getOrNull() } ?: return@launch`。`import kotlinx.coroutines.Dispatchers` / `withContext` を追加。

- [ ] **Step 5: ビルドとテスト**

Run: `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest -q 2>&1 | grep -iE "warning|error|FAIL"; echo "exit=${PIPESTATUS[0]}"`
Expected: 出力なし、`exit=0`

- [ ] **Step 6: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/ android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpCodecTest.kt
git commit -m "feat(android): send mv over UDP when the Mac answers a sid-authenticated ping; setting and header indicator"
```

---

### Task 6: 手動テストチェックリストと進捗更新

**Files:**
- Modify: `docs/manual-testing.md`
- Modify: `README.md`

- [ ] **Step 1: `docs/manual-testing.md` に追記**（Phase 5 節の後）

```markdown
## Phase 6: ピンチズーム + UDP 移動

### ピンチズーム
- [ ] Safari でページを開き、2 本指を広げると拡大（⌘=）、つまむと縮小（⌘-）される。1 回のピンチで数段階ズームする
- [ ] 2 本指を平行に動かす通常のスクロールはこれまでどおり（ピンチと誤判定されない）
- [ ] 2 本指タップの右クリックがこれまでどおり出る
- [ ] Finder のアイコン表示でも ⌘= / ⌘- でサイズが変わる（キー方式のため、⌘= に反応しないアプリでは効かないのは仕様）

### UDP 移動（Wi-Fi 経由の実 IP でペアリングした状態で）
- [ ] 接続直後にヘッダが「● <Mac名> · UDP」になる
- [ ] カーソルが滑らかに動く（TCP と比べて体感で悪化していない）
- [ ] 設定の「移動を UDP で送る」を OFF → ヘッダから「· UDP」が消え、カーソルは引き続き動く（TCP）。ON に戻すと「· UDP」が復活する
- [ ] Mac アプリを再起動して自動再接続したあとも「· UDP」が付く（新しい udpSid で疎通確認し直す）
- [ ] USB + `adb reverse` 接続（127.0.0.1）では「· UDP」が付かず、カーソルは TCP で動く（UDP は adb reverse で転送されないため、自動フォールバックの確認）
- [ ] クリック・スクロール・キー入力は UDP 有効中も従来どおり（WebSocket 経由のまま）
```

- [ ] **Step 2: `README.md`**

`- [ ] Phase 6: UDP、自前フリック、ピンチズーム` を `- [x] Phase 6: ピンチズーム、UDP 移動（自前フリックは見送り：システム IME で十分）` に。「Wake-on-LAN の前提」節の前に短い節を追加：

```markdown
## ピンチズームと UDP について

- ピンチは macOS に公開のピンチ注入 API が無いため ⌘= / ⌘- のキー送信に変換している。ブラウザ・Preview・エディタなど ⌘= に反応するアプリで効く
- カーソル移動は Mac が 47800/udp でも待ち受け、接続時に UDP の疎通確認（ping/pong）が通れば UDP で送る。通らない環境（USB + adb reverse など）では自動で WebSocket に戻る。設定でオフにもできる
```

- [ ] **Step 3: コミット**

```bash
git add docs/manual-testing.md README.md
git commit -m "docs: phase 6 manual test checklist and progress update"
```

---

### Task 7: 実機テストと調整（人間と協働）

- [ ] **Step 1: ビルドとインストール**

```bash
cd mac-companion && scripts/bundle-app.sh && kill -9 $(pgrep -x MacTrackpadCompanion); open build/MacTrackpadCompanion.app
cd ../android-app && ./gradlew :app:installDebug
```

- [ ] **Step 2: ピンチは USB のままで確認**（`adb reverse tcp:47800 tcp:47800`）。ズームが敏感すぎる／鈍い場合は `ZoomStepper(stepRatio:)` を 1.25 → 1.4（鈍く）/ 1.15（敏感）に、誤判定が多ければ `pinchThresholdPx` を 40 → 60 に。
- [ ] **Step 3: UDP は Wi-Fi でペアリングし直して確認**（`adb reverse --remove-all` → Android で解除 → 実 IP でペアリング）。「· UDP」が付かない場合は Mac 側 `log show --predicate 'process == "MacTrackpadCompanion"' | grep -i udp` と Android `adb logcat -s Udp Conn` を見る。
- [ ] **Step 4: マージ**

```bash
git checkout main && git merge --no-ff <phase6-branch> -m "Merge phase 6: pinch zoom and UDP move channel"
```
