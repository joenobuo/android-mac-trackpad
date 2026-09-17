# Transport Ladder フォローアップ Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** ブランチ 1〜3 のレビューで保留にした 3 点を片付ける: (1) `BleChannel` の teardown が `lost()` 直後の `close()` で捨てられる極小レース、(2) `ConnectionManager` の BLE ライフサイクルを JVM 単体テストで固定する(`BleLink` のフェイク)、(3) BLE の pong 往復時間(RTT)をログに出して、待機中 LOW_POWER で `Degraded` になる実態を計測できるようにする。

**Architecture:** (1) は `BleChannel` に「teardown は 1 回だけ要求する」ゲートを置き、`close()` がタイムアウトだけを外すようにする(`removeCallbacksAndMessages(null)` をやめる)。(2) は `ConnectionManager` にテスト用の継ぎ目を 2 つ足す: `PairingRepository` を `PairingStore` インターフェース越しに受ける、`ready` 相当の状態をソケット無しで作る `@VisibleForTesting internal fun debugReady(...)`。テストは `kotlinx-coroutines-test` の仮想時間で走らせ、`Log` は Gradle の `isReturnDefaultValues` で無害化する。(3) は `TransportHealth` に `lastRttMs` を足し、`ConnectionManager` の BLE pong 経路で `Log.d` する。

**Tech Stack:** Kotlin / Coroutines / kotlinx-coroutines-test / JUnit4。Mac 側の変更なし。

**Spec:** `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §5.4, §5.5, §8。台帳の保留項目(ブランチ 3 最終レビュー)が要件。

## Global Constraints

- 挙動は変えない(ログ追加とレース修正のみ)。ヘッダー表示・設定・プロトコルは触らない。
- `ConnectionManager` の可変状態は `conn` に閉じる(既存ルール)。テストは `injectedConn` に `StandardTestDispatcher` を渡し、`scope` に `TestScope` を渡す。
- `BleChannel` の `synchronized(lock)` 内でスタック呼び出し・コールバック呼び出しをしない(既存ルール)。
- `PairingStore` 化は `PairingRepository` の呼び手(`AppViewModel`, `Waker`, `WakeTileService`)を壊さない(具象クラスはそのまま、インターフェースを実装するだけ)。
- コミットメッセージ末尾(空行のあと、別々の行に、モデル名を差し替えない):
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_012twCTFgeKaxgxAdXH47Dr9
  ```
- テスト: `cd android-app && ./gradlew :app:testDebugUnitTest`(全体)/ `--tests '<FQCN>'`(単体)。worktree では `android-app/local.properties` を main からコピー。

---

### Task 1: `BleChannel` — teardown を 1 回だけ、`close()` はタイムアウトだけ外す

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BleChannel.kt`(`scan()` のタイムアウト投函、`lost()`、`close()`)

**Interfaces:** なし(内部のみ)

- [ ] **Step 1: タイムアウトを名前付き Runnable にする**

`scan()` 内:
```kotlin
        handler.postDelayed({
            val fire = synchronized(lock) { gatt == null && !closed && scanGen == gen }
            if (fire) lost("scan timeout") // teardown() stops the scan
        }, SCAN_TIMEOUT_MS)
```
→
```kotlin
        handler.postDelayed(scanTimeout, SCAN_TIMEOUT_MS)
```
フィールドに追加(`scanGen` の近く):
```kotlin
    /** One shared runnable so close() can remove exactly this, not everything queued. */
    private val scanTimeout = Runnable {
        val fire = synchronized(lock) { gatt == null && !closed && !teardownRequested }
        if (fire) lost("scan timeout") // teardown() stops the scan
    }
    /** Set once by whichever of lost()/close() comes first; the other becomes a no-op. */
    private var teardownRequested = false
```
`scanGen` 比較は `scan()` 呼び出しごとに `handler.removeCallbacks(scanTimeout)` してから再投函する形に置き換える(世代カウンタが不要になる場合は削除。残す場合は Runnable 内の条件に `scanGen == gen` を保てないので、`scan()` の先頭で `handler.removeCallbacks(scanTimeout)` を必ず呼ぶことで同じ効果にする)。

- [ ] **Step 2: teardown 要求を一本化**

```kotlin
    /**
     * Runs exactly one teardown on our thread and lets the looper end after it. lost() and
     * close() both funnel through here, so a close() that races a lost() can neither drop the
     * queued teardown nor post a second one after the looper has quit.
     */
    private fun requestTeardown() {
        val first = synchronized(lock) { if (teardownRequested) false else { teardownRequested = true; true } }
        if (!first) return
        handler.removeCallbacks(scanTimeout)
        handler.post { teardown() }
        thread.quitSafely()
    }
```
`lost()`:
```kotlin
    private fun lost(reason: String) {
        val notify = synchronized(lock) { if (closed) return; closed = true; true }
        Log.w(TAG, "lost: $reason")
        requestTeardown()
        if (notify) onLost()
    }
```
`close()`:
```kotlin
    override fun close() {
        synchronized(lock) { closed = true }
        requestTeardown()
    }
```
既存の `handler.removeCallbacksAndMessages(null)` は削除する(`onActiveChanged` の優先度変更などが道連れに消えるのも防げる)。

- [ ] **Step 3: ビルドとロック規律の確認**

Run: `cd android-app && ./gradlew :app:compileDebugKotlin && ./gradlew :app:testDebugUnitTest`
Expected: PASS、新規警告なし。`grep -n "synchronized(lock)" -A3 BleChannel.kt` で各ブロック内にスタック呼び出し(`stopScan|connectGatt|disconnect|close()|write|request|discover|setCharacteristic`)やコールバック(`onReady|onPong|onLost`)が無いことを目視。

- [ ] **Step 4: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/BleChannel.kt
git commit -m "fix(android): BleChannel tears down exactly once even when close() races lost()"
```

---

### Task 2: `TransportHealth.lastRttMs` と BLE pong の RTT ログ

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportHealth.kt`
- Modify: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportHealthTest.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt`(BLE `onPong` ホップ)

**Interfaces:**
- Produces: `TransportHealth.lastRttMs: Long`(直近の「ちょうど 1 つ未応答」だった pong の往復 ms。無ければ -1)

- [ ] **Step 1: 失敗するテスト**

```kotlin
    @Test
    fun lastRttIsMeasuredOnlyWhenExactlyOnePingWasOutstanding() {
        val h = TransportHealth()
        assertEquals(-1L, h.lastRttMs)
        h.onTick(0); h.onPong(40)
        assertEquals(40L, h.lastRttMs)
        h.onTick(2_000); h.onTick(4_000); h.onPong(4_050)   // two outstanding: not measurable
        assertEquals(40L, h.lastRttMs)
        h.onPong(9_000)                                     // none outstanding: neutral, unchanged
        assertEquals(40L, h.lastRttMs)
        h.onTick(10_000); h.onPong(10_200)
        assertEquals(200L, h.lastRttMs)
        h.reset()
        assertEquals(-1L, h.lastRttMs)
    }
```

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.TransportHealthTest'`
Expected: コンパイルエラー(`lastRttMs` 無し)

- [ ] **Step 2: 実装**

`TransportHealth`:
```kotlin
    /** Round trip of the most recent pong that answered exactly one outstanding ping; -1 if none yet. */
    var lastRttMs: Long = -1
        private set
```
`onPong` の `val slow = ...` の直前に:
```kotlin
        if (unanswered == 1 && lastPingAt >= 0) lastRttMs = nowMs - lastPingAt
```
`reset()` に `lastRttMs = -1` を追加。

`ConnectionManager` の BLE `onPong` ホップ(`bleHealth.onPong(now)` の直後):
```kotlin
                            // Standby BLE sits at LOW_POWER (100–125 ms interval), so this is the
                            // number that decides whether the tier reads Degraded while idle.
                            Log.d(TAG, "ble pong rtt=${bleHealth.lastRttMs}ms state=${bleHealth.state}")
```

Run: テスト → 13 tests PASS。全体スイート PASS。

- [ ] **Step 3: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportHealth.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportHealthTest.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt
git commit -m "feat(android): TransportHealth.lastRttMs; log the BLE pong round trip"
```

---

### Task 3: テストの継ぎ目 — `PairingStore`、`debugReady`、`isReturnDefaultValues`

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/PairingRepository.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt`
- Modify: `android-app/app/build.gradle.kts`

**Interfaces:**
- Produces:
  ```kotlin
  interface PairingStore {
      val pairing: Flow<Pairing?>
      suspend fun deviceId(): String
      suspend fun save(p: Pairing)
      suspend fun updateHost(host: String, port: Int)
      suspend fun clear()
  }
  class PairingRepository(context: Context) : PairingStore
  ConnectionManager(scope, repo: PairingStore, …)
  @VisibleForTesting internal fun ConnectionManager.debugReady(hostName: String, udpSid: String?, bleId: String?)
  ```

- [ ] **Step 1: `PairingStore`**

`PairingRepository.kt` の `data class Pairing` の直後に上記インターフェースを追加し、`class PairingRepository(private val context: Context) : PairingStore` として既存メソッドに `override` を付ける(`save`/`updateHost`/`clear` の戻り値は `Preferences` を返しているはずなので、インターフェースの戻り型に合わせて `: Unit` にするか、インターフェース側を `suspend fun save(p: Pairing): Any` にせず、実装側で `{ context.dataStore.edit { … } }` をブロック本体にして `Unit` を返す形に直す)。

`ConnectionManager` のコンストラクタ `private val repo: PairingRepository` → `private val repo: PairingStore`。呼び手(`AppViewModel`)は `PairingRepository` を渡しているのでそのまま通る。

- [ ] **Step 2: `debugReady`**

`ConnectionManager` の `handle()` の近くに:
```kotlin
    /**
     * Test seam: puts the manager into the state a `ready` message would, without a socket.
     * Runs on [conn] like the real path. Never call from production code.
     */
    @androidx.annotation.VisibleForTesting
    internal fun debugReady(hostName: String, udpSid: String?, bleId: String?) {
        scope.launch(conn) {
            this@ConnectionManager.udpSid = udpSid
            this@ConnectionManager.bleId = bleId
            onReady(hostName)
        }
    }
```
`androidx.annotation.VisibleForTesting` が解決できなければ(依存が無い)注釈を外して `internal` だけにし、KDoc で意図を残す。

- [ ] **Step 3: Gradle**

`android-app/app/build.gradle.kts` の `android { … }` 内に追加:
```kotlin
    testOptions {
        // ConnectionManager calls android.util.Log; in JVM tests those become no-ops.
        unitTests.isReturnDefaultValues = true
    }
```

- [ ] **Step 4: ビルドと全テスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest`
Expected: PASS、警告なし。

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/PairingRepository.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt android-app/app/build.gradle.kts
git commit -m "refactor(android): PairingStore interface and a debugReady seam for ConnectionManager tests"
```

---

### Task 4: `ConnectionManager` の BLE ライフサイクルテスト

**Files:**
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/FakeBleLink.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/FakePairingStore.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/ConnectionManagerBleTest.kt`

**Interfaces:**
- Consumes: `BleLink`, `PairingStore`, `ConnectionManager.debugReady`, `setBleEnabled`, `activeTier`, `disconnect()`

- [ ] **Step 1: フェイク**

`FakePairingStore.kt`:
```kotlin
package dev.eikichi.mactrackpad.net

import kotlinx.coroutines.flow.MutableStateFlow

class FakePairingStore : PairingStore {
    override val pairing = MutableStateFlow<Pairing?>(null)
    override suspend fun deviceId() = "test-device"
    override suspend fun save(p: Pairing) { pairing.value = p }
    override suspend fun updateHost(host: String, port: Int) { pairing.value = pairing.value?.copy(host = host, port = port) }
    override suspend fun clear() { pairing.value = null }
}
```

`FakeBleLink.kt`:
```kotlin
package dev.eikichi.mactrackpad.net

/** A BleLink the test drives by hand: it records calls and lets the test fire the callbacks. */
class FakeBleLink(
    val bleId: String,
    val sid: String,
    private val onReady: () -> Unit,
    private val onPong: () -> Unit,
    private val onLost: () -> Unit,
) : BleLink {
    var started = 0; var closed = 0; var pings = 0; var mvs = 0
    val activeChanges = mutableListOf<Boolean>()
    override fun start() { started++ }
    override fun sendMv(dx: Float, dy: Float) { mvs++ }
    override fun sendScr(dx: Float, dy: Float) {}
    override fun sendPing() { pings++ }
    override fun onActiveChanged(active: Boolean) { activeChanges += active }
    override fun close() { closed++ }
    fun ready() = onReady()
    fun pong() = onPong()
    fun lost() = onLost()
}
```

- [ ] **Step 2: テスト本体**

```kotlin
package dev.eikichi.mactrackpad.net

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionManagerBleTest {
    private class Harness(scope: TestScope) {
        val links = mutableListOf<FakeBleLink>()
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val cm = ConnectionManager(
            scope = scope, repo = FakePairingStore(), deviceName = "phone",
            injectedConn = dispatcher,
            clock = { scope.testScheduler.currentTime },
            bleFactory = { bleId, sid, onReady, onPong, onLost -> FakeBleLink(bleId, sid, onReady, onPong, onLost).also { links += it } },
        )
    }

    @Test
    fun linkIsStartedAfterReadyAndAdoptedOnFirstPong() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", udpSid = "sid1", bleId = "abcd1234"); runCurrent()
        assertEquals(1, h.links.size); assertEquals(1, h.links[0].started)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.links[0].ready(); runCurrent()
        assertEquals(1, h.links[0].pings)                 // first probe right away
        assertEquals(Tier.WS, h.cm.activeTier.value)      // not until a pong
        h.links[0].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        assertEquals(listOf(true), h.links[0].activeChanges)
        h.cm.shutdown()
    }

    @Test
    fun lostLinkDemotesAndReconnectsWithBackoff() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        h.links[0].lost(); runCurrent()
        assertEquals(Tier.WS, h.cm.activeTier.value)
        assertEquals(1, h.links.size)                     // not yet: 1 s backoff
        advanceTimeBy(1_001); runCurrent()
        assertEquals(2, h.links.size); assertEquals(1, h.links[1].started)
        h.links[1].lost(); runCurrent()
        advanceTimeBy(1_001); runCurrent()
        assertEquals(2, h.links.size)                     // second backoff is 2 s
        advanceTimeBy(1_000); runCurrent()
        assertEquals(3, h.links.size)
        h.cm.shutdown()
    }

    @Test
    fun staleLinkFromAPreviousSessionIsClosedNotAdopted() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        val old = h.links[0]
        h.cm.debugReady("Mac", "sid2", "abcd1234"); runCurrent()     // session replaced before old link came up
        assertEquals(2, h.links.size)
        old.ready(); runCurrent()
        assertEquals(1, old.closed)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.links[1].ready(); h.links[1].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        h.cm.shutdown()
    }

    @Test
    fun threeMissedPongsDemoteAndRestartTheLink() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        assertEquals(Tier.BLE, h.cm.activeTier.value)
        advanceTimeBy(9_000); runCurrent()                 // 2 s heartbeat × 3 misses + edge tick
        assertEquals(Tier.WS, h.cm.activeTier.value)
        assertEquals(1, h.links[0].closed)
        assertEquals(2, h.links.size)                     // restarted immediately (no backoff: not a lost())
        h.cm.shutdown()
    }

    @Test
    fun disablingTheSettingClosesTheLink() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        h.cm.setBleEnabled(false); runCurrent()
        assertEquals(1, h.links[0].closed)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.cm.shutdown()
    }

    @Test
    fun noLinkWithoutBleIdOrWhenDisabled() = runTest {
        val h = Harness(this)
        h.cm.debugReady("Mac", "sid1", bleId = null); runCurrent()
        assertEquals(0, h.links.size)
        h.cm.setBleEnabled(true); runCurrent()
        assertEquals(0, h.links.size)                     // bleId unknown for this session
        h.cm.shutdown()
    }

    @Test
    fun disconnectClosesTheLinkAndForgetsTheSession() = runTest {
        val h = Harness(this)
        h.cm.setBleEnabled(true); runCurrent()
        h.cm.debugReady("Mac", "sid1", "abcd1234"); runCurrent()
        h.links[0].ready(); h.links[0].pong(); runCurrent()
        h.cm.disconnect(); runCurrent()
        assertEquals(1, h.links[0].closed)
        assertEquals(Tier.WS, h.cm.activeTier.value)
        h.cm.shutdown()
    }
}
```

`threeMissedPongsDemoteAndRestartTheLink` の時刻: 採用時に `sendPing`(採用直後の即時 ping は `TransportHealth` を経由しないので未応答カウントは 0)、pong で HEALTHY。ハートビートは 500 ms ごとに `onTick`: 2 s ごとに ping、3 回未応答で次の tick に DOWN → 約 8 s。`advanceTimeBy(9_000)` で十分。ずれたら実装を読んで数値を直す(仕様値は変えない)。

`lostLinkDemotesAndReconnectsWithBackoff` の `advanceTimeBy` は `runTest` の仮想時間。`onLost` ホップ内の `delay(delayMs)` は `conn`(= テストディスパッチャ)上なので進む。

- [ ] **Step 3: 実行**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.ConnectionManagerBleTest'`
Expected: 7 tests PASS。失敗したら原因を切り分ける: (a) `Log` で落ちる → Task 3 Step 3 の設定漏れ、(b) `OkHttpClient` 生成で落ちる → JVM では動くはず、スタックを報告、(c) タイミング → `runCurrent()` の追加や `advanceTimeBy` の調整(仕様値に合わせる)。**プロダクションコードの挙動を変えてテストを通さない**。挙動の不整合を見つけたら報告して止める。

- [ ] **Step 4: 全テストと Commit**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest` → PASS

```bash
git add android-app/app/src/test/java/dev/eikichi/mactrackpad/net/FakeBleLink.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/FakePairingStore.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/ConnectionManagerBleTest.kt
git commit -m "test(android): ConnectionManager BLE lifecycle with a fake BleLink"
```

---

### Task 5: ドキュメントと仕上げ

**Files:**
- Modify: `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §8(テスト)
- Modify: `docs/manual-testing.md`(BLE セクションに RTT ログの見方)

- [ ] **Step 1: spec §8**

「Android 単体テスト」の箇条書きに追加:
```
  - `ConnectionManager` の BLE ライフサイクル(`FakeBleLink` + `debugReady`): ready 後の開始、初回 pong で採用、切断時のバックオフ再接続(1s→2s)、古いセッションのリンク拒否、pong 3 回欠けで降格+再接続、設定 OFF と切断でのクローズ
```

- [ ] **Step 2: manual-testing**

「Transport Ladder 3: BLE 段」の末尾に:
```
- [ ] （計測）`adb logcat -s Conn:D | grep "ble pong"` で待機中(UDP ON、BLE は裏で接続)の RTT を 1 分ほど眺める。多くが 150 ms 超なら `state=DEGRADED` が続くはず。数値を記録し、spec §5.4/§5.7 の LOW_POWER 前提を見直す材料にする
```

- [ ] **Step 3: 全テスト、Commit**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --rerun-tasks && cd ../mac-companion && swift test` → PASS

```bash
git add docs/superpowers/specs/2026-09-15-transport-ladder-design.md docs/manual-testing.md
git commit -m "docs: BLE lifecycle tests and the RTT measurement step"
```

- [ ] **Step 4: 実機**

`installDebug` → UDP ON / Bluetooth ON で 1 分放置し `adb logcat -s Conn:D | grep "ble pong"` の RTT を記録。結果を報告し、`superpowers:finishing-a-development-branch` でマージ方法を決める。
