# UDP 安定化（ハートビート・自動復帰・scr の UDP 化）実装計画

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** UDP 経路が生きている間は必ず UDP を使い、死んだら自動で WebSocket に落ち、復活したら自動で UDP に戻る。スクロール（`scr`）も UDP で送って遅延を下げる。

**Architecture:** Android 側に純粋な `UdpHealth`（ハートビートの送信タイミングと ACTIVE/DOWN 判定）を置き、`UdpChannel` に常駐の受信ループ（`pong` を検知して `onPong` を呼ぶ）と `sendPing` / `sendScr` を足す。`ConnectionManager` は接続中ずっと 2 秒間隔のハートビートループを回し、`UdpHealth` の判定で `_udpActive` を切り替える。`mv` と `scr` は `udpActive` のときだけ UDP。Mac 側は `UdpGate` が `scr` も受け付けるようにする（プロトコルの後方互換拡張）。

**Tech Stack:** Kotlin / coroutines / `DatagramSocket`（Android）、Swift `UdpGate`（Mac）。

**Spec:** `docs/superpowers/specs/2026-09-12-android-mac-trackpad-design.md` §8 Phase 6「UDP」、`protocol/PROTOCOL.md` UDP チャネル節（本計画で `scr` を追加）。

## Global Constraints

- ブランチは `main` から切る。マージ先は `main`。
- プロトコル拡張は後方互換のみ：UDP で受け付ける型に `scr`（`sid` 付き）を追加。`PROTOCOL.md` の表に行を足す。それ以外は変更しない。
- 定数：`heartbeatMs = 2_000`、`missThreshold = 3`（3 回連続未応答で DOWN）、`reprobeMs = 5_000`（DOWN 中の再 ping 間隔）。初回は接続直後に即 ping。
- `UdpHealth` は純粋（時刻は引数で受ける）。ACTIVE→DOWN は「未応答 ping が `missThreshold` 回連続」、DOWN→ACTIVE は「pong を 1 回受信」。ACTIVE 中は `heartbeatMs` ごとに ping、DOWN 中は `reprobeMs` ごとに ping。
- `_udpActive` は `UdpHealth.active` を鏡写しにする。`mv` は `udpActive` なら UDP、でなければ WebSocket（既存）。`scr` も同様に振り分ける（`send(Message.Scr)` 経由）。`Fling` の慣性も `Scr` として同じ経路。
- `UdpChannel` は接続（`ready`）ごとに 1 つ。DOWN でも閉じない（sid は同じ）。接続断・設定 OFF・再接続で閉じる（既存どおり）。
- Wi-Fi 復帰／切替（`NetworkMonitor` の available）時は、接続中なら即 ping を 1 発打つ（`kick()` の Connected 分岐）。
- 受信ループは `Dispatchers.IO` の 1 コルーチン。`pong` 以外のデータグラムは無視。ソケット close で終了。
- 設定画面の文言：「移動を UDP で送る」→「移動とスクロールを UDP で送る」、説明「低遅延。応答が無ければ自動で TCP に戻り、復活すれば UDP に戻ります」。
- Swift/Kotlin ともテスト出力 pristine。ビルド/テスト：Mac `cd mac-companion && swift build && swift test`、Android `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest`。
- コミットメッセージ末尾：
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JfyZCAejPeSyMX3NTzfJTU
  ```

## File Structure

```
protocol/PROTOCOL.md                                （UDP 表に scr 行）
mac-companion/Sources/TrackpadCore/UdpGate.swift    （.scr を inject）
mac-companion/Tests/TrackpadCoreTests/UdpGateTests.swift （scr テスト追加、click 等は drop のまま）
android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpHealth.kt   （新規、純粋）
android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpHealthTest.kt（新規）
android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpCodec.kt    （scr 追加）
android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpCodecTest.kt（scr テスト）
android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpChannel.kt  （受信ループ、sendPing、sendScr）
android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt（ハートビート、scr 振り分け、kick の即 ping）
android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/SettingsScreen.kt（文言）
docs/manual-testing.md / README.md
```

---

### Task 1: `UdpHealth`（Android、純粋）+ `UdpCodec.scr`

**Files:**
- Create: `net/UdpHealth.kt`、`net/UdpHealthTest.kt`
- Modify: `net/UdpCodec.kt`、`net/UdpCodecTest.kt`

**Interfaces:**
```kotlin
/** Decides when to ping and whether the UDP path is currently usable. Pure; time is passed in. */
class UdpHealth(
    private val heartbeatMs: Long = 2_000,
    private val missThreshold: Int = 3,
    private val reprobeMs: Long = 5_000,
) {
    val active: Boolean                    // false until the first pong
    /** Call on every heartbeat tick. Returns true when a ping should be sent now. */
    fun onTick(nowMs: Long): Boolean
    /** A pong arrived. Marks the path active and clears the miss counter. */
    fun onPong(nowMs: Long)
    /** Forget everything (new channel). */
    fun reset()
}
// UdpCodec
fun scr(sid: String, dx: Float, dy: Float): ByteArray
```
- 仕様：内部に `unanswered`（送って未応答の ping 数）、`lastPingAt`。`onTick(now)`：
  - `active`：`now - lastPingAt >= heartbeatMs` なら送る（`unanswered++`, `lastPingAt = now`）。送る前に `unanswered >= missThreshold` なら `active = false`（DOWN に落とす）、その tick でも ping は送る（再 probe の 1 発目）。
  - DOWN（`!active`）：`lastPingAt < 0`（初回）または `now - lastPingAt >= reprobeMs` なら送る。
  - `onPong`：`unanswered = 0; active = true`。
  - `reset()`：`active=false; unanswered=0; lastPingAt=-1`。

- [ ] **Step 1: 失敗するテスト**

```kotlin
// UdpHealthTest.kt
package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpHealthTest {
    @Test
    fun firstTickPingsAndPongActivates() {
        val h = UdpHealth()
        assertFalse(h.active)
        assertTrue(h.onTick(0))
        assertFalse(h.active)
        h.onPong(100)
        assertTrue(h.active)
    }

    @Test
    fun activePingsEveryHeartbeat() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        assertFalse(h.onTick(1_000))
        assertTrue(h.onTick(2_000))
        assertFalse(h.onTick(3_000))
        assertTrue(h.onTick(4_000))
    }

    @Test
    fun threeMissedPingsDropToDownThenReprobeEveryFiveSeconds() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        assertTrue(h.onTick(2_000)); assertTrue(h.active)   // miss 1 pending
        assertTrue(h.onTick(4_000)); assertTrue(h.active)   // miss 2
        assertTrue(h.onTick(6_000)); assertTrue(h.active)   // miss 3 sent
        assertTrue(h.onTick(8_000)); assertFalse(h.active)  // 3 unanswered → DOWN, reprobe sent
        assertFalse(h.onTick(10_000))                       // < reprobeMs since last ping
        assertTrue(h.onTick(13_000))                        // 5 s later
    }

    @Test
    fun pongWhileDownReactivatesImmediately() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000); h.onTick(6_000); h.onTick(8_000)
        assertFalse(h.active)
        h.onPong(8_100)
        assertTrue(h.active)
        assertTrue(h.onTick(10_100))   // back on the 2 s heartbeat
    }

    @Test
    fun latePongClearsAllMisses() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000)   // 2 unanswered
        h.onPong(4_500)
        h.onTick(6_000); h.onTick(8_000)   // 2 unanswered again — still active
        assertTrue(h.active)
    }

    @Test
    fun resetForgetsState() {
        val h = UdpHealth(); h.onTick(0); h.onPong(50)
        h.reset()
        assertFalse(h.active)
        assertTrue(h.onTick(1))
    }
}
```

`UdpCodecTest.kt` に追加：
```kotlin
    @Test
    fun scrDecodesAsScrAndCarriesSid() {
        val bytes = UdpCodec.scr("abc", -2f, 7.5f)
        assertEquals(Message.Scr(-2f, 7.5f), Wire.decode(String(bytes)))
        val obj = Wire.json.parseToJsonElement(String(bytes)) as JsonObject
        assertEquals(JsonPrimitive("abc"), obj["sid"])
    }
```

- [ ] **Step 2: 失敗確認** `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.UdpHealthTest' --tests 'dev.eikichi.mactrackpad.net.UdpCodecTest' 2>&1 | tail -8` → コンパイルエラー

- [ ] **Step 3: 実装**

```kotlin
// net/UdpHealth.kt
package dev.eikichi.mactrackpad.net

/**
 * Liveness of the UDP fast path. While active, a ping goes out every [heartbeatMs]; after
 * [missThreshold] consecutive unanswered pings the path is declared down and `mv`/`scr` fall
 * back to the WebSocket. While down, a ping goes out every [reprobeMs]; the first pong
 * re-activates the path. Pure: callers pass the clock in.
 */
class UdpHealth(
    private val heartbeatMs: Long = 2_000,
    private val missThreshold: Int = 3,
    private val reprobeMs: Long = 5_000,
) {
    var active: Boolean = false
        private set
    private var unanswered = 0
    private var lastPingAt = -1L

    fun onTick(nowMs: Long): Boolean {
        if (active) {
            if (nowMs - lastPingAt < heartbeatMs) return false
            if (unanswered >= missThreshold) { active = false; unanswered = 0 }
        } else if (lastPingAt >= 0 && nowMs - lastPingAt < reprobeMs) {
            return false
        }
        unanswered++
        lastPingAt = nowMs
        return true
    }

    fun onPong(nowMs: Long) { unanswered = 0; active = true }

    fun reset() { active = false; unanswered = 0; lastPingAt = -1 }
}
```

`UdpCodec.kt`：`fun scr(sid: String, dx: Float, dy: Float): ByteArray = withSid(Message.Scr(dx, dy), sid)`。

- [ ] **Step 4: テスト** 上記コマンド → PASS（UdpHealth 6、UdpCodec 4）
- [ ] **Step 5: コミット** `feat(android): UdpHealth heartbeat state machine and scr datagram codec`

---

### Task 2: Mac `UdpGate` が `scr` を受け付ける + PROTOCOL.md

**Files:** `mac-companion/Sources/TrackpadCore/UdpGate.swift`、`Tests/TrackpadCoreTests/UdpGateTests.swift`、`protocol/PROTOCOL.md`

- [ ] **Step 1: テスト追加**
```swift
    func testScrWithValidSidIsInjected() {
        let d = Data(#"{"t":"scr","dx":-2,"dy":7.5,"sid":"good"}"#.utf8)
        XCTAssertEqual(UdpGate.classify(d, isValidSid: ok), .inject(.scr(dx: -2, dy: 7.5)))
    }
```
- [ ] **Step 2: 失敗確認** `swift test --filter UdpGateTests`
- [ ] **Step 3: 実装** `case .mv, .scr: return .inject(msg)`。PROTOCOL.md の UDP 表に `| A→M | scr | sid | スクロール。WebSocket の scr と同じ意味 |` を追加し、本文の「通った場合のみ `mv` を UDP で送る」を「`mv` と `scr` を UDP で送る。以後 2 秒ごとに `ping` を送り、3 回連続で `pong` が無ければ WebSocket に戻し、5 秒ごとの `ping` で復活を検知する」に書き換える。
- [ ] **Step 4: テスト** `swift build`（警告 0）、`swift test` → 53
- [ ] **Step 5: コミット** `feat(mac): accept scr over UDP; document heartbeat`

---

### Task 3: `UdpChannel` 受信ループ + `ConnectionManager` ハートビート/振り分け + 設定文言

**Files:** `net/UdpChannel.kt`、`net/ConnectionManager.kt`、`ui/SettingsScreen.kt`

**Interfaces:**
```kotlin
class UdpChannel(host: String, port: Int, sid: String, scope: CoroutineScope, onPong: () -> Unit) : Closeable {
    fun sendPing(); fun sendMv(dx, dy); fun sendScr(dx, dy); override fun close()
}
```
- `UdpChannel`：コンストラクタで `scope.launch(Dispatchers.IO)` の受信ループを開始（`socket.receive` をループ、`UdpCodec.isPong` なら `onPong()`。`SocketException`（close）で終了）。`probe()` は削除。`onPong` は呼び出し側で `scope.launch(conn)` に載せ替える。
- `ConnectionManager`：
  - `private val udpHealth = UdpHealth()`、`private var udpHeartbeat: Job? = null`、時刻は `SystemClock.elapsedRealtime()`（`android.os`）。テスト容易性のため `clock: () -> Long` をコンストラクタ末尾にデフォルト付きで追加してもよい。
  - `startUdp()`：既存の probe 方式を置き換え。チャネル生成（`Dispatchers.IO + NonCancellable`、`onPong = { scope.launch(conn) { if (udp === ch) { udpHealth.onPong(clock()); _udpActive.value = udpHealth.active } } }`）→ `udp = ch`（adopt はここで即。`_udpActive` は false のまま）→ `udpHealth.reset()` → ハートビートループ起動：`while (isActive) { if (udpHealth.onTick(clock())) udp?.sendPing(); _udpActive.value = udpHealth.active; delay(500) }`（500 ms 刻みで tick し、送る判定は `UdpHealth` が行う）。
  - `closed()` / `setUdpEnabled(false)`：`udpHeartbeat?.cancel()`、チャネル close、`udpHealth.reset()`、`_udpActive=false`（既存の処理に追加）。
  - `send(m)`：`if (m is Message.Scr && _udpActive.value) { udp?.sendScr(m.dx, m.dy); return }`（`conn` に載せてから判定する既存パターンを踏襲）。
  - `kick()`：`if (_state.value is ConnectionState.Connected) { udp?.sendPing(); return@launch }`。
- `SettingsScreen`：文言を Global Constraints のとおりに。

- [ ] **Step 1: 実装（上記）**
- [ ] **Step 2: ビルドとテスト** `./gradlew :app:assembleDebug :app:testDebugUnitTest` 警告 0
- [ ] **Step 3: コミット** `feat(android): UDP heartbeat with automatic fallback/recovery; scroll over UDP`

---

### Task 4: ドキュメント

- [ ] `docs/manual-testing.md` に「UDP 安定化」節（Phase 6 の後）：
```markdown
## UDP 安定化（Wi-Fi 実 IP で接続した状態で）
- [ ] 接続直後 1 秒以内にヘッダの ⚡ が点く
- [ ] 2 本指スクロールと慣性が UDP でも滑らか（⚡ 点灯中にスクロール）
- [ ] Mac アプリを強制終了せずに `pmset sleepnow` などで経路を切る／Android を機内モードに 10 秒 → ⚡ が 6 秒程度で消え、カーソルは（接続が残っていれば）TCP で動く
- [ ] 経路が戻る（機内モード解除・Wi-Fi 再接続）→ 5 秒以内に ⚡ が復活する。WebSocket が切れて再接続した場合も再接続直後に ⚡ が点く
- [ ] Wi-Fi の別 AP/帯域に切り替え → 数秒で ⚡ が消えて再点灯する（カーソルは途切れない、または一瞬止まる程度）
- [ ] 設定の「移動とスクロールを UDP で送る」OFF → ⚡ が消える。ON → 1 秒以内に点く
```
- [ ] README の「ピンチズームと UDP について」に 1 文追加：「UDP は 2 秒ごとのハートビートで監視し、途切れたら自動で WebSocket に戻り、復活すれば UDP に戻る」
- [ ] コミット `docs: UDP heartbeat manual tests`

### Task 5: 実機テスト（人間と協働）とマージ
- `scripts/bundle-app.sh` → `kill -9` → `open`；`installDebug`；Wi-Fi 実 IP で確認。
