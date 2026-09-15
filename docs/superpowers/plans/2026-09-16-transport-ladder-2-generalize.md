# Transport Ladder 2/3: `TransportLadder` への一般化 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `mv`/`scr` の送り先を決めるロジックを、段(tier)を増やせる `TransportLadder` と段共通の `TransportHealth` に切り出す。段は UDP と WebSocket の 2 つのまま、ユーザーから見える挙動は変えない(ヘッダー表示だけ ⚡ アイコンから現役段のラベルに変わる)。

**Architecture:** 純粋クラス 2 つを新設する。`TransportHealth` は今の `UdpHealth`(ping/pong ハートビート)に `Degraded`(pong の往復が遅い)状態を足したもの。`TransportLadder` は各段の健康状態を受け取り、優先順(`UDP > BLE > WS`)で最上位の健康な段を現役にし、降格後の再昇格にヒステリシス(連続 5 回 Healthy かつ降格から 10 秒)を課す。`ConnectionManager` はこの 2 つに判断を委譲し、flush ループは `activeTransport()` 1 箇所で送り先を決める。`UdpChannel` は `MoveTransport` インターフェースを実装する。UI は `activeTier: StateFlow<Tier>` を受けて `UDP` / `BT` / `WS` のラベルを出す。

**Tech Stack:** Kotlin / Coroutines / StateFlow / JUnit4(Android)。Mac 側の変更は無し。

**Spec:** `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §4(このブランチ)。§5(BLE)には触れない。

## Global Constraints

- 段の優先順は `Udp > Ble > WebSocket`(spec §4.1)。`Ble` は enum に席だけ用意し、このブランチでは誰も報告しない。
- 健康判定(spec §4.2): `Down` = pong が連続 3 回欠けた(現状の `missThreshold=3`)。`Degraded` = pong の往復が連続 3 回 150 ms を超えた。それ以外 `Healthy`。ハートビートは 2 秒周期、Down 中の再 probe は 5 秒周期(現状どおり)。
- 降格(spec §4.3): 現役の段が `Down` または `Degraded` になったら即座に次の Healthy な段へ。全部だめなら `WS`。
- 昇格(spec §4.3): **一度も降格していない段は最初の Healthy で即昇格**(現状の「接続 1 秒以内に UDP が付く」を維持するための明確化。spec §4.3 に追記する: Task 6)。降格したことのある段は、連続 5 回の Healthy 報告(pong ごとに 1 報告 = 約 10 秒)かつ直近の降格から 10 秒以上で昇格。
- `WS` は常に存在する土台。ラダーは `WS` の健康を追跡しない。
- `MoveTransport` は `sendMv` / `sendScr` / `sendPing` / `close` のみ。spec §4.1 の `start()`/`stop()` は 2 つ目の実装(BLE)が入るブランチ 3 で足す(このブランチで足しても呼び手が一つしかなく設計が確定しないため)。
- 前ブランチからの持ち越し 3 点をこのブランチで片付ける: (a) `onReady` で `coalescer` / `scrCoalescer` を両方リセット、(b) flush ループの `udp`/`_udpActive` 重複条件を `activeTransport()` に一本化、(c) `ConnectionManager` の KDoc「`scrCoalescer` は UI から直接 add される」は誤り(`send()` 経由で `conn` 上)なので直す。
- `ConnectionManager` の可変状態はすべて `conn` ディスパッチャに閉じ込める(既存ルール)。`TransportHealth` / `TransportLadder` も `conn` 上でだけ触る。
- コミットメッセージ末尾に必ず付ける(空行のあと、別々の行に):
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_012twCTFgeKaxgxAdXH47Dr9
  ```
- Android のテスト実行: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '<FQCN>'`。全体は `--tests` 無し。
- worktree では `android-app/local.properties` を main からコピーする(git 管理外)。

---

### Task 1: `TransportHealth` — `UdpHealth` を段共通化して `Degraded` を足す

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportHealth.kt`
- Delete: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpHealth.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportHealthTest.kt`
- Delete: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpHealthTest.kt`

**Interfaces:**
- Consumes: なし(純粋クラス)
- Produces:
  ```kotlin
  enum class HealthState { HEALTHY, DEGRADED, DOWN }
  class TransportHealth(heartbeatMs: Long = 2_000, missThreshold: Int = 3, reprobeMs: Long = 5_000,
                        degradedRttMs: Long = 150, degradedCount: Int = 3) {
      val state: HealthState          // 初期値 DOWN
      fun onTick(nowMs: Long): Boolean  // true = 今 ping を送れ
      fun onPong(nowMs: Long)
      fun reset()
  }
  ```

このタスクの間 `ConnectionManager` は `UdpHealth` を参照したままなのでコンパイルが通らない。**Task 1 では `UdpHealth.kt` を削除せず**、`TransportHealth` を追加してテストを通すところまで。削除は Task 4 で `ConnectionManager` を差し替えるときに行う。

- [ ] **Step 1: Write the failing test**

`UdpHealthTest` の 6 ケースを `active` → `state != DOWN` に読み替えて移植し、`Degraded` の 3 ケースを足す。

```kotlin
package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportHealthTest {
    private fun up(h: TransportHealth) = h.state != HealthState.DOWN

    @Test
    fun firstTickPingsAndPongMakesHealthy() {
        val h = TransportHealth()
        assertEquals(HealthState.DOWN, h.state)
        assertTrue(h.onTick(0))
        assertEquals(HealthState.DOWN, h.state)
        h.onPong(100)
        assertEquals(HealthState.HEALTHY, h.state)
    }

    @Test
    fun healthyPingsEveryHeartbeat() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        assertFalse(h.onTick(1_000))
        assertTrue(h.onTick(2_000))
        assertFalse(h.onTick(3_000))
        assertTrue(h.onTick(4_000))
    }

    @Test
    fun threeMissedPingsDropToDownThenReprobeEveryFiveSeconds() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        assertTrue(h.onTick(2_000)); assertTrue(up(h))    // miss 1 pending
        assertTrue(h.onTick(4_000)); assertTrue(up(h))    // miss 2
        assertTrue(h.onTick(6_000)); assertTrue(up(h))    // miss 3 sent
        assertTrue(h.onTick(8_000)); assertEquals(HealthState.DOWN, h.state)  // 3 unanswered → DOWN, reprobe sent
        assertFalse(h.onTick(10_000))                     // < reprobeMs since last ping
        assertTrue(h.onTick(13_000))                      // 5 s later
    }

    @Test
    fun pongWhileDownRecoversImmediately() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000); h.onTick(6_000); h.onTick(8_000)
        assertEquals(HealthState.DOWN, h.state)
        h.onPong(8_100)
        assertEquals(HealthState.HEALTHY, h.state)
        assertTrue(h.onTick(10_100))   // back on the 2 s heartbeat
    }

    @Test
    fun latePongClearsAllMisses() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onTick(4_000)   // 2 unanswered
        h.onPong(4_500)
        h.onTick(6_000); h.onTick(8_000)   // 2 unanswered again — still up
        assertTrue(up(h))
    }

    @Test
    fun resetForgetsState() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.reset()
        assertEquals(HealthState.DOWN, h.state)
        assertTrue(h.onTick(1))
    }

    @Test
    fun threeConsecutiveSlowPongsDegrade() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200)   // rtt 200 > 150: slow 1
        assertEquals(HealthState.HEALTHY, h.state)
        h.onTick(4_000); h.onPong(4_200)   // slow 2
        assertEquals(HealthState.HEALTHY, h.state)
        h.onTick(6_000); h.onPong(6_200)   // slow 3 → DEGRADED
        assertEquals(HealthState.DEGRADED, h.state)
    }

    @Test
    fun oneFastPongClearsDegraded() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200); h.onTick(4_000); h.onPong(4_200); h.onTick(6_000); h.onPong(6_200)
        assertEquals(HealthState.DEGRADED, h.state)
        h.onTick(8_000); h.onPong(8_050)   // rtt 50
        assertEquals(HealthState.HEALTHY, h.state)
    }

    @Test
    fun slowThenFastPongsNeverDegrade() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200)   // slow
        h.onTick(4_000); h.onPong(4_050)   // fast resets the streak
        h.onTick(6_000); h.onPong(6_200)   // slow
        h.onTick(8_000); h.onPong(8_200)   // slow — only 2 in a row
        assertEquals(HealthState.HEALTHY, h.state)
    }

    @Test
    fun degradedStillPingsOnHeartbeatAndCanGoDown() {
        val h = TransportHealth(); h.onTick(0); h.onPong(50)
        h.onTick(2_000); h.onPong(2_200); h.onTick(4_000); h.onPong(4_200); h.onTick(6_000); h.onPong(6_200)
        assertEquals(HealthState.DEGRADED, h.state)
        assertTrue(h.onTick(8_000)); assertTrue(h.onTick(10_000)); assertTrue(h.onTick(12_000))
        assertTrue(h.onTick(14_000))
        assertEquals(HealthState.DOWN, h.state)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.TransportHealthTest'`
Expected: コンパイルエラー(`TransportHealth` / `HealthState` 未定義)

- [ ] **Step 3: Write minimal implementation**

```kotlin
package dev.eikichi.mactrackpad.net

enum class HealthState { HEALTHY, DEGRADED, DOWN }

/**
 * Liveness and quality of one transport tier, driven by a ping/pong heartbeat. While up, a ping
 * goes out every [heartbeatMs]; after [missThreshold] consecutive unanswered pings the tier is
 * [HealthState.DOWN] and probes every [reprobeMs] until a pong brings it back. A pong whose
 * round trip exceeds [degradedRttMs] [degradedCount] times in a row marks the tier
 * [HealthState.DEGRADED]; one fast pong clears it. Pure: callers pass the clock in.
 */
class TransportHealth(
    private val heartbeatMs: Long = 2_000,
    private val missThreshold: Int = 3,
    private val reprobeMs: Long = 5_000,
    private val degradedRttMs: Long = 150,
    private val degradedCount: Int = 3,
) {
    var state: HealthState = HealthState.DOWN
        private set
    private var unanswered = 0
    private var slowStreak = 0
    private var lastPingAt = -1L

    /** @return true when the caller should send a ping now. */
    fun onTick(nowMs: Long): Boolean {
        if (state != HealthState.DOWN) {
            if (nowMs - lastPingAt < heartbeatMs) return false
            if (unanswered >= missThreshold) { state = HealthState.DOWN; unanswered = 0; slowStreak = 0 }
        } else if (lastPingAt >= 0 && nowMs - lastPingAt < reprobeMs) {
            return false
        }
        unanswered++
        lastPingAt = nowMs
        return true
    }

    fun onPong(nowMs: Long) {
        unanswered = 0
        // Round trip measured against the most recent ping; a pong answering an older ping only
        // looks slower, which errs toward Degraded, never toward Healthy.
        slowStreak = if (lastPingAt >= 0 && nowMs - lastPingAt > degradedRttMs) slowStreak + 1 else 0
        state = if (slowStreak >= degradedCount) HealthState.DEGRADED else HealthState.HEALTHY
    }

    fun reset() { state = HealthState.DOWN; unanswered = 0; slowStreak = 0; lastPingAt = -1 }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.TransportHealthTest'`
Expected: 10 tests PASS

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportHealth.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportHealthTest.kt
git commit -m "feat(android): TransportHealth — tier heartbeat state machine with a Degraded state"
```

---

### Task 2: `TransportLadder` — 段の優先順と降格/昇格のヒステリシス

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportLadder.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportLadderTest.kt`

**Interfaces:**
- Consumes: `HealthState`(Task 1)
- Produces:
  ```kotlin
  enum class Tier(val label: String) { UDP("UDP"), BLE("BT"), WS("WS") }   // 宣言順 = 優先順
  class TransportLadder(promoteAfter: Int = 5, holdDownMs: Long = 10_000) {
      val active: Tier              // 初期値 WS
      fun report(tier: Tier, state: HealthState, nowMs: Long): Tier   // 新しい active を返す
      fun reset()
  }
  ```

- [ ] **Step 1: Write the failing test**

```kotlin
package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Test

class TransportLadderTest {
    private val H = HealthState.HEALTHY
    private val D = HealthState.DEGRADED
    private val X = HealthState.DOWN

    @Test
    fun startsOnWebSocket() {
        assertEquals(Tier.WS, TransportLadder().active)
    }

    @Test
    fun firstHealthyReportPromotesImmediately() {
        val l = TransportLadder()
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 0))
    }

    @Test
    fun downDemotesToWebSocket() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.WS, l.report(Tier.UDP, X, 1_000))
    }

    @Test
    fun degradedDemotesToo() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.WS, l.report(Tier.UDP, D, 1_000))
    }

    @Test
    fun afterDemotionNeedsFiveHealthyReportsAndTenSeconds() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        // 5 healthy reports but only 8 s since demotion → still WS
        for (t in listOf(2_000L, 4_000L, 6_000L, 8_000L, 9_000L)) assertEquals(Tier.WS, l.report(Tier.UDP, H, t))
        // 10 s reached on the 6th → promote
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 11_000))
    }

    @Test
    fun healthyStreakResetsOnAnyBadReport() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        for (t in listOf(20_000L, 22_000L, 24_000L, 26_000L)) l.report(Tier.UDP, H, t)   // 4 healthy
        l.report(Tier.UDP, D, 28_000)                                                     // streak broken
        for (t in listOf(30_000L, 32_000L, 34_000L, 36_000L)) assertEquals(Tier.WS, l.report(Tier.UDP, H, t))
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 38_000))                              // 5th in a row
    }

    @Test
    fun timeAloneIsNotEnough() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        assertEquals(Tier.WS, l.report(Tier.UDP, H, 60_000))   // 1 healthy report, long after
    }

    @Test
    fun higherTierWinsWhenBothHealthy() {
        val l = TransportLadder()
        assertEquals(Tier.BLE, l.report(Tier.BLE, H, 0))
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 100))
    }

    @Test
    fun demotionFallsToNextHealthyTierNotStraightToWebSocket() {
        val l = TransportLadder(); l.report(Tier.BLE, H, 0); l.report(Tier.UDP, H, 100)
        assertEquals(Tier.BLE, l.report(Tier.UDP, X, 1_000))
    }

    @Test
    fun lowerTierReportsDoNotDisturbActiveHigherTier() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0)
        assertEquals(Tier.UDP, l.report(Tier.BLE, H, 100))
        assertEquals(Tier.UDP, l.report(Tier.BLE, X, 200))
    }

    @Test
    fun resetForgetsDemotionsAndReturnsToWebSocket() {
        val l = TransportLadder(); l.report(Tier.UDP, H, 0); l.report(Tier.UDP, X, 1_000)
        l.reset()
        assertEquals(Tier.WS, l.active)
        assertEquals(Tier.UDP, l.report(Tier.UDP, H, 2_000))   // instant again: never demoted since reset
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.TransportLadderTest'`
Expected: コンパイルエラー(`Tier` / `TransportLadder` 未定義)

- [ ] **Step 3: Write minimal implementation**

```kotlin
package dev.eikichi.mactrackpad.net

/** Transport tiers for `mv`/`scr`, best first. Declaration order is priority order. */
enum class Tier(val label: String) { UDP("UDP"), BLE("BT"), WS("WS") }

/**
 * Picks which tier carries cursor and scroll traffic. [Tier.WS] is the always-present floor and
 * is never reported. Any other tier is adopted as soon as it first reports
 * [HealthState.HEALTHY]; once it has been demoted (a [HealthState.DOWN] or
 * [HealthState.DEGRADED] report while active) it must report healthy [promoteAfter] times in a
 * row and wait [holdDownMs] after the demotion before it is trusted again, so a flapping link
 * cannot bounce the cursor between paths. Pure: callers pass the clock in and confine access to
 * one thread.
 */
class TransportLadder(
    private val promoteAfter: Int = 5,
    private val holdDownMs: Long = 10_000,
) {
    var active: Tier = Tier.WS
        private set
    private val known = HashMap<Tier, HealthState>()
    private val healthyStreak = HashMap<Tier, Int>()
    private val demotedAt = HashMap<Tier, Long>()

    fun report(tier: Tier, state: HealthState, nowMs: Long): Tier {
        require(tier != Tier.WS) { "WS is the floor and has no health" }
        known[tier] = state
        if (state == HealthState.HEALTHY) {
            healthyStreak[tier] = (healthyStreak[tier] ?: 0) + 1
        } else {
            healthyStreak[tier] = 0
            if (tier == active) { demotedAt[tier] = nowMs; active = bestHealthyBelow(tier) }
            return active
        }
        if (tier.ordinal < active.ordinal && trusted(tier, nowMs)) active = tier
        return active
    }

    private fun trusted(tier: Tier, nowMs: Long): Boolean {
        val since = demotedAt[tier] ?: return true          // never demoted: adopt on first healthy
        return (healthyStreak[tier] ?: 0) >= promoteAfter && nowMs - since >= holdDownMs
    }

    private fun bestHealthyBelow(tier: Tier): Tier =
        Tier.values().firstOrNull { it.ordinal > tier.ordinal && it != Tier.WS && known[it] == HealthState.HEALTHY }
            ?: Tier.WS

    fun reset() { active = Tier.WS; known.clear(); healthyStreak.clear(); demotedAt.clear() }
}
```

注意: `bestHealthyBelow` は「下位の段で、最後の報告が Healthy だったもの」を選ぶ。その段が過去に降格していても `trusted` は問わない(spec §4.3「次に優先度が高い Healthy な段へ降格」)。

- [ ] **Step 4: Run test to verify it passes**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.TransportLadderTest'`
Expected: 11 tests PASS

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/TransportLadder.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/TransportLadderTest.kt
git commit -m "feat(android): TransportLadder picks the best healthy tier with re-promotion hysteresis"
```

---

### Task 3: `MoveTransport` インターフェースと `UdpChannel` の実装宣言

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/MoveTransport.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpChannel.kt:19-25`(クラス宣言)、`:50-71`(`override` 付与)

**Interfaces:**
- Produces:
  ```kotlin
  interface MoveTransport : java.io.Closeable {
      fun sendMv(dx: Float, dy: Float)
      fun sendScr(dx: Float, dy: Float)
      fun sendPing()
  }
  ```
  `UdpChannel : MoveTransport`

- [ ] **Step 1: Create the interface**

```kotlin
package dev.eikichi.mactrackpad.net

import java.io.Closeable

/**
 * One tier's wire for the latency-bound traffic (`mv`, `scr`) plus the ping that keeps its
 * [TransportHealth] fed. Implementations answer pongs through a callback they take at
 * construction; [close] ends the tier for good. `start()`/`stop()` lifecycle lands with the
 * second implementation (BLE) once there are two callers to design against.
 */
interface MoveTransport : Closeable {
    fun sendMv(dx: Float, dy: Float)
    fun sendScr(dx: Float, dy: Float)
    fun sendPing()
}
```

- [ ] **Step 2: Make `UdpChannel` implement it**

`class UdpChannel(...) : Closeable {` → `class UdpChannel(...) : MoveTransport {`。`java.io.Closeable` の import が他で使われていなければ削除。`fun sendPing()`, `fun sendMv(...)`, `fun sendScr(...)` に `override` を付ける(`close` は既に `override`)。

- [ ] **Step 3: Build and run the UDP tests**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.UdpCodecTest'`
Expected: コンパイル成功、PASS

- [ ] **Step 4: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/MoveTransport.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpChannel.kt
git commit -m "refactor(android): MoveTransport interface; UdpChannel implements it"
```

---

### Task 4: `ConnectionManager` をラダーに委譲する

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt`(フィールド、`onReady`、`startUdp`、`closed`、`setUdpEnabled`、`send`、`kick`、KDoc)
- Delete: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpHealth.kt`
- Delete: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpHealthTest.kt`

**Interfaces:**
- Consumes: `TransportHealth` / `HealthState`(Task 1)、`TransportLadder` / `Tier`(Task 2)、`MoveTransport`(Task 3)
- Produces: `ConnectionManager.activeTier: StateFlow<Tier>`(`udpActive: StateFlow<Boolean>` は削除)

**Task 4 と Task 5 は同じ実装者が続けて行い、1 つのコミットにまとめる。** `udpActive` を消すと `AppViewModel` → `MainActivity` → `TrackpadScreen` → `TrackpadChrome` が連鎖してコンパイルエラーになるため、途中の状態ではビルドが通らない。Task 4 の Step 1〜7 を終えたら Task 5 の Step 1〜3 を適用し、そこで初めてビルドとテストを回す。

- [ ] **Step 1: フィールドを差し替える**

```kotlin
    private val udpHealth = UdpHealth()
```
→
```kotlin
    private val udpHealth = TransportHealth()
    private val ladder = TransportLadder()
```

```kotlin
    private val _udpActive = MutableStateFlow(false)
    val udpActive: StateFlow<Boolean> = _udpActive
```
→
```kotlin
    private val _activeTier = MutableStateFlow(Tier.WS)
    /** Which tier currently carries `mv`/`scr`; drives the header label. */
    val activeTier: StateFlow<Tier> = _activeTier
```

`import kotlinx.coroutines.flow.MutableStateFlow` は残る。

- [ ] **Step 2: 送り先を決めるヘルパーを 1 箇所に置く**

`private val coalescer = MoveCoalescer()` の直後に追加:

```kotlin
    /**
     * The transport that should carry `mv`/`scr` right now, or null for the WebSocket floor.
     * The single place that maps the ladder's verdict onto a live channel; read it fresh before
     * every send so a tier torn down a moment ago is never written to.
     */
    private fun activeTransport(): MoveTransport? = when (ladder.active) {
        Tier.UDP -> udp
        Tier.BLE, Tier.WS -> null
    }

    /** Runs on [conn]: feeds one tier's health into the ladder and publishes the verdict. */
    private fun publish(tier: Tier, nowMs: Long) {
        _activeTier.value = ladder.report(tier, udpHealth.state, nowMs)
    }
```

- [ ] **Step 3: `onReady` の flush ループ**

```kotlin
    private fun onReady(hostName: String) {
        policy.onSuccess()
        missedPongs = 0
        _state.value = ConnectionState.Connected(hostName)
        flushJob?.cancel()
        flushJob = scope.launch(conn) {
```
の直後(`val wsFlusher = ...` の前)に、持ち越し (a) を入れる:

```kotlin
            // Fresh session: anything left over from before the (re)connect would replay as one
            // stale jump on the first tick.
            coalescer.drain(); scrCoalescer.drain()
```

ループ本体を次に置き換える:

```kotlin
            while (isActive) {
                delay(if (activeTransport() != null) FLUSH_MS else WS_FLUSH_MS)
                // Re-read after the delay: the tier may have been torn down while we slept, and
                // the delta must not be drained into a dead channel.
                val t = activeTransport()
                if (t != null) {
                    coalescer.drain()?.let { (dx, dy) -> t.sendMv(dx, dy) }
                    // A scroll delta may have been parked in scrCoalescer while we were on the
                    // WebSocket; don't strand it now that a fast tier is back.
                    scrCoalescer.drain()?.let { (dx, dy) -> t.sendScr(dx, dy) }
                } else {
                    wsFlusher.flush()
                    wsScrFlusher.flush()
                }
            }
```

- [ ] **Step 4: `startUdp` — pong と heartbeat がラダーに報告する**

```kotlin
        udpHealth.reset()
        _udpActive.value = false
```
→
```kotlin
        udpHealth.reset()
        ladder.reset()
        _activeTier.value = Tier.WS
```

pong コールバック:
```kotlin
                                    if (me != null && udp === me) {
                                        udpHealth.onPong(clock())
                                        _udpActive.value = udpHealth.active
                                    }
```
→
```kotlin
                                    if (me != null && udp === me) {
                                        val now = clock()
                                        udpHealth.onPong(now)
                                        publish(Tier.UDP, now)
                                    }
```

heartbeat ループ:
```kotlin
                            while (isActive && !shuttingDown) {
                                if (udpHealth.onTick(clock())) udp?.sendPing()
                                _udpActive.value = udpHealth.active
                                delay(500)
                            }
```
→
```kotlin
                            while (isActive && !shuttingDown) {
                                val now = clock()
                                val wasDown = udpHealth.state == HealthState.DOWN
                                if (udpHealth.onTick(now)) udp?.sendPing()
                                // onTick only ever moves the state toward DOWN; report that edge
                                // so the ladder demotes without waiting for a pong that won't come.
                                if (!wasDown && udpHealth.state == HealthState.DOWN) publish(Tier.UDP, now)
                                delay(500)
                            }
```

- [ ] **Step 5: `closed`, `setUdpEnabled`, `send`, `kick`**

`closed`:
```kotlin
        udp?.close(); udp = null; udpSid = null; udpHealth.reset(); _udpActive.value = false
```
→
```kotlin
        udp?.close(); udp = null; udpSid = null; udpHealth.reset(); ladder.reset(); _activeTier.value = Tier.WS
```

`setUdpEnabled`:
```kotlin
                udpHealth.reset(); _udpActive.value = false
```
→
```kotlin
                udpHealth.reset(); ladder.reset(); _activeTier.value = Tier.WS
```

`send`:
```kotlin
            if (m is Message.Scr) {
                val u = udp
                if (u != null && _udpActive.value) u.sendScr(m.dx, m.dy) else scrCoalescer.add(m.dx, m.dy)
            } else {
```
→
```kotlin
            if (m is Message.Scr) {
                val t = activeTransport()
                if (t != null) t.sendScr(m.dx, m.dy) else scrCoalescer.add(m.dx, m.dy)
            } else {
```

`kick` の `udp?.sendPing()` はそのまま(UDP 段に限った早期 probe。BLE が入ったら見直す)。

- [ ] **Step 6: KDoc(持ち越し c)**

クラスの KDoc:
```
 * exception is [coalescer], which is internally `@Synchronized` and fed straight from the UI.
```
を含む文(前ブランチで `(and [scrCoalescer])` が足されている)を次に直す:

```
 * exception is [coalescer], which is internally `@Synchronized` and fed straight from the UI by
 * [move]; [scrCoalescer] is only ever touched on [conn] (via [send]) and shares the type for
 * convenience.
```

- [ ] **Step 7: `UdpHealth` を消し、`AppViewModel` の 1 行を直す**

```bash
git rm android-app/app/src/main/java/dev/eikichi/mactrackpad/net/UdpHealth.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/UdpHealthTest.kt
```

`AppViewModel.kt`: `val udpActive: StateFlow<Boolean> = connection.udpActive` → `val activeTier: StateFlow<Tier> = connection.activeTier`、import に `dev.eikichi.mactrackpad.net.Tier` を追加。

- [ ] **Step 8: Task 5 の Step 1〜3 を適用する**

`MainActivity` / `TrackpadScreen` / `TrackpadChrome` の `udpActive` → `activeTier` 置き換え(内容は Task 5 に書いてある)。

- [ ] **Step 9: 全ビルドと全テスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL、全 PASS(`UdpHealthTest` は消え、`TransportHealthTest` / `TransportLadderTest` が入っている)、未使用 import 警告なし

- [ ] **Step 10: Commit(Task 4 + 5 を 1 コミット)**

```bash
git add -A android-app/app/src/main/java/dev/eikichi/mactrackpad android-app/app/src/test/java/dev/eikichi/mactrackpad/net
git commit -m "refactor(android): route mv/scr through TransportLadder; header shows the active tier"
```

---

### Task 5: ヘッダーに現役段のラベルを出す

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt:43`, `:81`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt:66`, `:161`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadChrome.kt:57`, `:97-103`

**Interfaces:**
- Consumes: `AppViewModel.activeTier: StateFlow<Tier>`(Task 4)、`Tier.label`(Task 2)
- Produces: `TrackpadTopBar(activeTier: Tier, ...)`、`TrackpadScreen(activeTier: Tier = Tier.WS, ...)`

- [ ] **Step 1: MainActivity**

`val udpActive by vm.udpActive.collectAsStateWithLifecycle()` → `val activeTier by vm.activeTier.collectAsStateWithLifecycle()`
`udpActive = udpActive,` → `activeTier = activeTier,`

- [ ] **Step 2: TrackpadScreen**

パラメータ `udpActive: Boolean = false,` → `activeTier: Tier = Tier.WS,`(import `dev.eikichi.mactrackpad.net.Tier`)。`TrackpadTopBar(... udpActive = udpActive, ...)` → `activeTier = activeTier,`。

- [ ] **Step 3: TrackpadChrome — ⚡ アイコンをラベルに**

パラメータ `udpActive: Boolean,` → `activeTier: Tier,`(import 追加)。

```kotlin
                if (connected && udpActive) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Outlined.Bolt, contentDescription = "UDP",
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp),
                    )
                }
```
→
```kotlin
                if (connected) {
                    Spacer(Modifier.width(6.dp))
                    // Which tier carries the cursor right now. A fast tier is tinted so the
                    // fallback to the WebSocket floor is visible at a glance.
                    Text(
                        activeTier.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (activeTier == Tier.WS) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { contentDescription = "transport ${activeTier.label}" },
                    )
                }
```

import に `androidx.compose.ui.semantics.contentDescription` と `androidx.compose.ui.semantics.semantics` を追加。`Icons.Outlined.Bolt` の import は他で未使用なら削除。`Icon` の import は他(設定・キーボード等)で使うので残す。

- [ ] **Step 4: ビルド・テスト・コミットは Task 4 の Step 9〜10 で行う**

- [ ] **Step 5: エミュレータで確認**

`./gradlew :app:installDebug` → 接続後、ヘッダーのピルに `UDP`(色付き)が出る。設定で UDP を OFF → `WS`(灰色)。ON に戻す → `UDP`。`adb shell uiautomator dump` で `content-desc="transport UDP"` / `"transport WS"` を確認できる(メモリ `device-test-harness` の手順)。

---

### Task 6: ドキュメント

**Files:**
- Modify: `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §4.1, §4.3
- Modify: `README.md`(UDP の段落)
- Modify: `docs/manual-testing.md`(`· UDP` / ⚡ の記述、末尾に新セクション)

- [ ] **Step 1: spec の明確化**

§4.3 の昇格条件の箇条書きの直後に追加:

```
- 明確化(ブランチ 2 実装時): 一度も降格していない段は最初の Healthy で即昇格する(接続直後 1 秒以内に UDP が付く現状の体験を維持するため)。上記の「連続 5 回 + 10 秒」は降格を経験した段にだけ課す。
```

§4.1 の `MoveTransport` の箇条書きを次に置き換える:

```
- 各段は共通インターフェース `MoveTransport` を実装する。
  - `sendMv(dx, dy)` / `sendScr(dx, dy)` / `sendPing()` / `close()`
  - 健康状態は段ごとの `TransportHealth`(`Healthy / Degraded / Down`)が持ち、`TransportLadder.report(tier, state, now)` で報告する
  - `start()` / `stop()` は 2 つ目の実装(BLE、ブランチ 3)と一緒に足す
```

- [ ] **Step 2: README**

「## ピンチズームと UDP について」の UDP の箇条書きの先頭(`- カーソル移動は Mac が 47800/udp でも待ち受け…`)の末尾に追加:

```
ヘッダーのピルには今カーソルを運んでいる経路が `UDP`（色付き）/ `WS`（灰色）で出る。将来 Bluetooth 段が入ると `BT` も出る
```

- [ ] **Step 3: manual-testing の表記を揃える**

既存の「· UDP」「⚡」の項目(Phase 6 と UDP 安定化のセクション)は、ヘッダー表示が変わったので読み替えを 1 行足す。Phase 6 セクションの冒頭(「- [ ] 接続直後にヘッダが「● <Mac名> · UDP」になる」の直前)に追加:

```
（Transport Ladder 2 以降: 「· UDP」「⚡」はヘッダー右端のラベル `UDP`（色付き）に、消灯は `WS`（灰色）に読み替える）
```

ファイル末尾に追加:

```
## Transport Ladder 2: TransportLadder への一般化

挙動はブランチ 1 と同じであること（リグレッション確認）。

- [ ] 接続直後 1 秒以内にヘッダーのラベルが `UDP` になる（降格を経験していない段は即昇格）
- [ ] 設定で UDP を OFF → `WS`、ON → `UDP`
- [ ] Android を機内モードに 10 秒 → `WS` に落ちる（6〜8 秒）。解除後、UDP の pong が 5 回連続で返り、降格から 10 秒以上経つと `UDP` に戻る（目安 10〜15 秒）
- [ ] `WS` の間もカーソルとスクロールが動く
- [ ] Mac アプリを再起動して自動再接続 → `UDP` が即（1 秒以内）付く（再接続でラダーがリセットされる）
- [ ] 再接続直後にカーソルが一瞬飛ばない（切断前に溜まった移動が捨てられている）
```

- [ ] **Step 4: Commit**

```bash
git add docs/superpowers/specs/2026-09-15-transport-ladder-design.md README.md docs/manual-testing.md
git commit -m "docs: transport ladder tier label, spec clarifications for branch 2"
```

---

### Task 7: ブランチの仕上げ

- [ ] **Step 1: 全テスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --rerun-tasks && cd ../mac-companion && swift test`
Expected: 両方 PASS(Mac は変更なしの確認)

- [ ] **Step 2: 手動テスト**

`docs/manual-testing.md` の「Transport Ladder 2」をエミュレータ(機内モードは `adb shell cmd connectivity airplane-mode enable|disable`、worktree セッションではスクラッチにスクリプトを置いて実行)と、可能なら実機で通す。結果をユーザーに報告し、`superpowers:finishing-a-development-branch` でマージ方法を決める。
