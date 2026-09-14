# Transport Ladder 1/3: TCP 底上げ + Wake 文言整理 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** WebSocket にフォールバックしたときにカーソルが「過去の動きを再生」しなくなるようにし、あわせて「Macを起こす」まわりの文言とボタン表示を整理する。

**Architecture:** Android の flush ループが OkHttp の送信キューを見て、詰まっている間は `mv` を `MoveCoalescer` に溜め続け、空いた瞬間に合算値 1 件だけ送る。この判断を `MoveFlusher` として切り出して単体テストする。WebSocket 現役時のみフラッシュ間隔を 16 ms に伸ばす。Mac 側は `NWListener` の TCP オプションで Nagle を無効化する。番外として Wake タイルのラベル変更とトップバーの「起こす」ボタン非表示。

**Tech Stack:** Kotlin / Coroutines / OkHttp WebSocket / JUnit4(Android)、Swift / Network.framework(Mac)

**Spec:** `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §6, §7(このブランチは §4, §5 には触れない)

## Global Constraints

- UDP / BLE 経路のフラッシュ間隔は 8 ms のまま。WebSocket 現役時のみ 16 ms(spec §6.2)。
- Android 側は OkHttp の `socketFactory` で TCP_NODELAY を明示する(最終レビューで既定が Nagle 有効と判明)。
- 「起こす」ボタンのコードは削除せず、定数フラグで非表示にする(spec §7)。
- タイルのラベルは「Mac：スリープ復帰」(全角コロン)(spec §7)。
- コミットメッセージ末尾に必ず付ける:
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_012twCTFgeKaxgxAdXH47Dr9
  ```
- Android のテスト実行: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '<FQCN>'`
- Mac のテスト実行: `cd mac-companion && swift test`

---

### Task 1: `MoveFlusher` — 送信キューを見て合算値 1 件だけ送る

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/MoveFlusher.kt`
- Test: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/MoveFlusherTest.kt`

**Interfaces:**
- Consumes: `MoveCoalescer.drain(): Pair<Float, Float>?`(`ConnectionManager.kt` 内で定義済み)
- Produces: `class MoveFlusher(coalescer: MoveCoalescer, queuedBytes: () -> Long, send: (Float, Float) -> Unit)` with `fun flush()`

- [ ] **Step 1: Write the failing test**

```kotlin
package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Test

class MoveFlusherTest {
    private val sent = mutableListOf<Pair<Float, Float>>()

    @Test
    fun sendsCoalescedDeltaWhenQueueIsEmpty() {
        val c = MoveCoalescer()
        val f = MoveFlusher(c, queuedBytes = { 0L }) { dx, dy -> sent += dx to dy }
        c.add(1f, 2f); c.add(1f, 1f)
        f.flush()
        assertEquals(listOf(2f to 3f), sent)
    }

    @Test
    fun holdsWhileQueueIsBackedUpThenSendsOneSum() {
        val c = MoveCoalescer()
        var queued = 10L
        val f = MoveFlusher(c, queuedBytes = { queued }) { dx, dy -> sent += dx to dy }
        c.add(1f, 1f); f.flush()
        c.add(2f, 2f); f.flush()
        assertEquals(emptyList<Pair<Float, Float>>(), sent)
        queued = 0L
        f.flush()
        assertEquals(listOf(3f to 3f), sent)
        f.flush()
        assertEquals(listOf(3f to 3f), sent)
    }

    @Test
    fun nothingToSendIsNoop() {
        val c = MoveCoalescer()
        val f = MoveFlusher(c, queuedBytes = { 0L }) { dx, dy -> sent += dx to dy }
        f.flush()
        assertEquals(emptyList<Pair<Float, Float>>(), sent)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.MoveFlusherTest'`
Expected: コンパイルエラー(`MoveFlusher` 未定義)

- [ ] **Step 3: Write minimal implementation**

```kotlin
package dev.eikichi.mactrackpad.net

/**
 * Drains [coalescer] onto a byte-stream transport only when that transport has nothing queued.
 * While the socket is backed up (TCP retransmits on a weak link) the deltas keep summing in the
 * coalescer, so when the queue clears exactly one `mv` carrying the whole accumulated movement goes
 * out. Without this the queue grows without bound and the cursor replays stale motion for seconds.
 */
class MoveFlusher(
    private val coalescer: MoveCoalescer,
    private val queuedBytes: () -> Long,
    private val send: (dx: Float, dy: Float) -> Unit,
) {
    fun flush() {
        if (queuedBytes() > 0L) return
        coalescer.drain()?.let { (dx, dy) -> send(dx, dy) }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.net.MoveFlusherTest'`
Expected: 3 tests PASS

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/MoveFlusher.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/MoveFlusherTest.kt
git commit -m "feat(android): MoveFlusher holds mv while the WebSocket send queue is backed up"
```

---

### Task 2: `ConnectionManager` の flush ループに `MoveFlusher` と 16 ms 間隔を組み込む

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt:73-74`(定数)、`:199-212`(`onReady` の flushJob)

**Interfaces:**
- Consumes: `MoveFlusher(coalescer, queuedBytes, send).flush()`(Task 1)、`okhttp3.WebSocket.queueSize(): Long`
- Produces: `ConnectionManager.WS_FLUSH_MS = 16L`

- [ ] **Step 1: 定数を追加**

`companion object` の `const val FLUSH_MS = 8L` の直後に追加:

```kotlin
        /** Flush period while `mv` rides the WebSocket. Fewer, larger frames stall less on a lossy TCP link. */
        const val WS_FLUSH_MS = 16L
```

- [ ] **Step 2: flush ループを書き換える**

`onReady` 内の

```kotlin
        flushJob = scope.launch(conn) {
            while (isActive) {
                delay(FLUSH_MS)
                coalescer.drain()?.let { (dx, dy) ->
                    val u = udp
                    if (u != null && _udpActive.value) u.sendMv(dx, dy) else socket?.send(Wire.encode(Message.Mv(dx, dy)))
                }
            }
        }
```

を次に置き換える:

```kotlin
        flushJob = scope.launch(conn) {
            // WebSocket path: only hand OkHttp a frame when its send queue is empty, otherwise the
            // deltas keep summing in the coalescer (see MoveFlusher).
            val wsFlusher = MoveFlusher(
                coalescer,
                queuedBytes = { socket?.queueSize() ?: 0L },
            ) { dx, dy -> socket?.send(Wire.encode(Message.Mv(dx, dy))) }
            while (isActive) {
                // Local val so the null check smart-casts below.
                val u = udp?.takeIf { _udpActive.value }
                delay(if (u != null) FLUSH_MS else WS_FLUSH_MS)
                if (u != null) {
                    coalescer.drain()?.let { (dx, dy) -> u.sendMv(dx, dy) }
                } else {
                    wsFlusher.flush()
                }
            }
        }
```

注意: `u` は `delay` の前に読んでいるので、`delay` 中に UDP が落ちた場合は次のループで WS 側に切り替わる。1 tick(8 ms)の遅れは許容範囲。

- [ ] **Step 3: 全 Android 単体テストを実行**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL、全 PASS

- [ ] **Step 4: 実機で確認(可能なら)**

`./gradlew :app:installDebug` で入れ、設定で「UDP を使う」を OFF にして WS 経路にし、カーソルが普通に動くことを確認。電子レンジ等で電波を荒らすか、Mac から遠ざかって、止まった後に復帰したとき「過去の動きを再生」せず最新位置に追従することを確認。

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt
git commit -m "fix(android): back-pressure mv on the WebSocket and flush at 16 ms while on TCP"
```

---

### Task 3: Mac 側 `NWListener` の Nagle 無効化

**Files:**
- Modify: `mac-companion/Sources/TrackpadCompanion/Server.swift:36-37`

**Interfaces:**
- Produces: なし(挙動のみ)

- [ ] **Step 1: TCP オプションを明示して `noDelay` を立てる**

```swift
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
```

を次に置き換える:

```swift
        // Nagle off: `mv` frames are tiny and latency-bound; coalescing them on the Mac side only
        // adds delay when the phone is already on the slow WebSocket path.
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let params = NWParameters(tls: nil, tcp: tcp)
        params.allowLocalEndpointReuse = true
```

- [ ] **Step 2: ビルドとテスト**

Run: `cd mac-companion && swift test`
Expected: ビルド成功、全 PASS(この変更にテストは無い。コンパイルが通ることを確認する)

- [ ] **Step 3: アプリを束ねて起動確認**

Run: `cd mac-companion && scripts/bundle-app.sh && open build/MacTrackpadCompanion.app`
Expected: メニューバーに「待受中 (ポート 47800)」が出て、Android から従来どおり接続できる。

- [ ] **Step 4: Commit**

```bash
git add mac-companion/Sources/TrackpadCompanion/Server.swift
git commit -m "perf(mac): disable Nagle on the WebSocket listener"
```

---

### Task 4: Wake タイルのラベルを「Mac：スリープ復帰」に、トップバーの「起こす」を非表示に

**Files:**
- Modify: `android-app/app/src/main/AndroidManifest.xml:30`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/wake/WakeTileService.kt:14-17`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadChrome.kt:100-111`

**Interfaces:**
- Produces: `TrackpadChrome.kt` に `private const val SHOW_WAKE_BUTTON = false`

- [ ] **Step 1: Manifest のラベル**

`android:label="Macを起こす"` → `android:label="Mac：スリープ復帰"`

- [ ] **Step 2: タイルのラベル定数とコメント**

```kotlin
/** Quick-settings tile "Macを起こす": observes the process-wide [WakeRunner] so the wake survives
```
→
```kotlin
/** Quick-settings tile "Mac：スリープ復帰": observes the process-wide [WakeRunner] so the wake survives
```

```kotlin
    companion object { private const val LABEL = "Macを起こす" }
```
→
```kotlin
    companion object { private const val LABEL = "Mac：スリープ復帰" }
```

- [ ] **Step 3: トップバーのボタンをフラグで隠す**

`TrackpadChrome.kt` の import 群の直後(`@Composable fun TrackpadTopBar` より前)に追加:

```kotlin
/**
 * The top bar got crowded once the shortcut-rail button landed, so the wake button is hidden for
 * now; waking is done from the quick-settings tile. Kept behind a flag so it can come back.
 */
private const val SHOW_WAKE_BUTTON = false
```

`if (!connected) {` で始まる `FilledTonalButton(onClick = onWake, ...)` のブロックを

```kotlin
        if (SHOW_WAKE_BUTTON && !connected) {
```

に変える。ブロックの中身(ボタン、`Text("起こす")`、`Spacer`)はそのまま残す。

- [ ] **Step 4: ビルドと単体テスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL(Kotlin の「条件は常に false」警告が出ても良い)

- [ ] **Step 5: 実機かエミュレータで確認**

`./gradlew :app:installDebug` 後、未接続状態のトップバーに「起こす」ボタンが無いこと、クイック設定パネルの編集でタイル名が「Mac：スリープ復帰」になっていることを確認(エミュレータの癖はメモリ `ui-screenshot-loop` 参照)。

- [ ] **Step 6: Commit**

```bash
git add android-app/app/src/main/AndroidManifest.xml android-app/app/src/main/java/dev/eikichi/mactrackpad/wake/WakeTileService.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadChrome.kt
git commit -m "feat(android): rename wake tile to 'Mac：スリープ復帰' and hide the top-bar wake button"
```

---

### Task 5: ドキュメント更新

**Files:**
- Modify: `README.md:33-34`(UDP の段落)、`README.md:64`
- Modify: `docs/manual-testing.md:64-71`、末尾に新セクション追加

- [ ] **Step 1: README の Wake 記述**

```
- 起こす操作はアプリ内の「Macを起こす」ボタン、またはクイック設定タイル「Macを起こす」から。成功判定は WebSocket 認証完了で、最大 30 秒で諦める
```
→
```
- 起こす操作はクイック設定タイル「Mac：スリープ復帰」から（アプリ内のボタンはトップバーが窮屈になったため一旦非表示。`TrackpadChrome.kt` の `SHOW_WAKE_BUTTON` で戻せる）。成功判定は WebSocket 認証完了で、最大 30 秒で諦める
```

- [ ] **Step 2: README の UDP 段落に TCP 底上げの一文を追加**

「## ピンチズームと UDP について」の UDP の箇条書きの末尾に追加:

```
- WebSocket に落ちている間は、送信キューが詰まっていれば `mv` を溜めて合算し、空いた時点で 1 件だけ送る（16 ms 周期）。電波が悪いときにカーソルが「過去の動きを再生」しないための処置。Mac 側は Nagle を無効化している
```

- [ ] **Step 3: manual-testing の Phase 4 を現状に合わせる**

64〜70 行の「Macを起こす」ボタンに関する項目を次に置き換える(タイルの項目 71 行以降はラベルだけ直す):

```
- [ ] トップバーに「起こす」ボタンが出ない（接続中・未接続とも）。`SHOW_WAKE_BUTTON = true` にビルドし直すと未接続時のみ出る
- [ ] クイック設定パネルの編集で「Mac：スリープ復帰」タイルを追加できる。ペアリング前はグレー（利用不可）
- [ ] Mac をスリープ → タイルをタップ →「起こしています… Ns」と秒数が進む
- [ ] 数秒〜十数秒で Mac が起き、ディスプレイが点灯し、「起きました」→ 4 秒後にラベルが戻る
- [ ] ディスプレイだけがスリープしている状態（Mac 本体は起きている）でもタイルで画面が点く
- [ ] Mac の電源を落とした状態でタイル → 30 秒後に「失敗: …」が出て、4 秒後にラベルが戻る
- [ ] 起こしている最中にタイルを連打しても二重に走らない
```

続く「アプリを閉じた状態でタイルをタップ…」以降の項目はそのまま残す。

- [ ] **Step 4: manual-testing に TCP 底上げのセクションを追加**

ファイル末尾に追加:

```
## Transport Ladder 1: TCP 底上げ

- [ ] 設定で「UDP を使う」を OFF → ヘッダの ⚡ が消え、カーソルは WS 経由で普通に動く
- [ ] その状態で Mac から遠ざかる／電子レンジを回すなどで電波を荒らし、カーソルが一瞬止まった後に復帰したとき、過去の動きを再生せず最新位置に追従する（止まる前に動かした分は「一発で」反映される）
- [ ] 「UDP を使う」を ON に戻す → ⚡ が戻り、8 ms 周期の滑らかさに戻る
```

- [ ] **Step 5: Commit**

```bash
git add README.md docs/manual-testing.md
git commit -m "docs: TCP back-pressure notes; wake tile rename and hidden top-bar button"
```

---

### Task 6: ブランチの仕上げ

- [ ] **Step 1: 全テスト**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest && cd ../mac-companion && swift test`
Expected: 両方 PASS

- [ ] **Step 2: 手動テスト**

`docs/manual-testing.md` の「Transport Ladder 1: TCP 底上げ」と Phase 4 の直した項目を実機で通す。結果をユーザーに報告し、`superpowers:finishing-a-development-branch` でマージ方法を決める。
