# Phase 2: ジェスチャ一式 + ボリュームボタンクリック 実装計画

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Magic Trackpad 相当の操作感で、右クリック（2本指タップ）・スクロール（2本指ドラッグ＋慣性）・ドラッグ（ダブルタップ＋ドラッグ）を実装し、Android の物理ボリュームボタンで左右クリックできるようにする。

**Architecture:** ジェスチャ判定は `GestureInterpreter` をモード式ステートマシン（Idle / OneFinger / TwoFinger / DragLock）に拡張した純粋ロジックに集約し、時間駆動の慣性スクロールは純粋な減衰計算 `ScrollInertia` を UI 側のコルーチンが回して `scr` を送る。ボリュームボタンは純粋な `VolumeButtonMapper` が KeyEvent 列を `btn` アクションに変換し、`MainActivity.dispatchKeyEvent` が音量変更を抑止する。Mac 側は既存の `EventInjector` に `scr`（CGEvent scrollWheelEvent2、ピクセル単位、ナチュラル方向）を追加する。

**Tech Stack:** Kotlin 2.3 / Jetpack Compose / Coroutines / JUnit4（Android）。Swift 6.3 / CoreGraphics（Mac）。既存の protocol/fixtures とプロトコル定義を再利用（`scr`/`btn`/`click`/`zoom` は Phase 1 で定義済み）。

**Spec:** `docs/superpowers/specs/2026-09-12-android-mac-trackpad-design.md`（§4.2 EventInjector、§5.1 GestureInterpreter/VolumeButtonMapper、トラックパッド操作仕様）

## Global Constraints

- ブランチは `main` から切る（SDD スキルが worktree/branch を用意）。マージ先は `main`。
- 既存の公開シグネチャを壊さない：`GestureInterpreter(tapTimeoutMs, tapSlopPx)` のコンストラクタ引数は残す（新引数は末尾にデフォルト付きで追加）。`onDown/onMove/onUp(pointerId, x, y, timeMs)` と `onCancel()` のシグネチャは維持し、戻り値の `List<TrackpadAction>` も維持する。
- `TrackpadAction` は既存の `Move`/`Click` を残し、新規に `Scroll(dx, dy)`、`ButtonDown(button)`、`ButtonUp(button)`、`Fling(vx, vy)` を追加する（`button` は `"l"`/`"r"`）。
- プロトコルに新メッセージは追加しない。右クリックは `Click(b="r", n=1)`、ドラッグは `Btn(b="l", s="d"/"u")`、スクロールは `Scr(dx, dy)`。
- Magic Trackpad 準拠のデフォルト：2本指タップ＝右クリック、2本指ドラッグ＝**ナチュラルスクロール**（指を下へ動かすとコンテンツが上、= 画面は下方向へ。CGEvent へは「指の移動量と同符号」で渡し、Mac の scrollWheel に natural 相当で送る）、ダブルタップ＋ドラッグ＝ドラッグ保持、慣性あり。方向反転・感度・タップ有効化などの設定は Phase 5（この Phase では定数）。
- スクロール量・慣性は px 単位で Android 側が算出して送る。Mac は受けた `scr.dx/dy` をそのままピクセルスクロールに使う（感度は Android 側のみ、Phase 1 の方針を踏襲）。
- ボリュームボタン：デフォルト 音量UP=左クリック、音量DOWN=右クリック。押している間 `Btn down`、離したら `Btn up`。`repeatCount == 0` の DOWN のみ down を出し、リピートは消費して無視。フォーカス喪失時は押下中ボタンを up してからパススルー。押下中はタップ判定を無効（`suppressTaps`）。アプリがフォアグラウンド（Activity にフォーカス）でのみ横取り、それ以外は通常音量。
- Swift/Kotlin ともテスト出力は pristine（警告なし）。
- ビルド/テスト：Mac `cd mac-companion && swift test`、Android `cd android-app && ./gradlew :app:testDebugUnitTest`。実機は `./gradlew :app:installDebug`。
- コミットメッセージ末尾に付ける：
  ```
  Co-Authored-By: Claude Opus 4.8 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JfyZCAejPeSyMX3NTzfJTU
  ```
- **実機テスト時の注意（既知）**：mac-companion は ad-hoc 署名のため再ビルドするたびにアクセシビリティ権限が無効化される。再ビルド後は `tccutil reset Accessibility dev.eikichi.mactrackpad.companion` → アプリ再起動 → 権限付け直しが必要。

## File Structure（Phase 2 で触るもの）

```
android-app/app/src/main/java/dev/eikichi/mactrackpad/
  gesture/GestureInterpreter.kt        （拡張: モード式ステートマシン、新アクション）
  gesture/ScrollInertia.kt             （新規: 純粋な慣性減衰計算）
  gesture/VolumeButtonMapper.kt        （新規: 純粋なボリューム→btn変換）
  ui/TrackpadScreen.kt                 （拡張: scroll/fling コルーチン、右クリック・ドラッグ・ハプティクス、suppressTaps連携）
  MainActivity.kt                      （拡張: dispatchKeyEvent, フォーカス連携）
android-app/app/src/test/java/dev/eikichi/mactrackpad/
  gesture/GestureInterpreterTest.kt    （拡張: 2本指・ドラッグロックのテスト追加）
  gesture/ScrollInertiaTest.kt         （新規）
  gesture/VolumeButtonMapperTest.kt    （新規）
mac-companion/Sources/TrackpadCompanion/EventInjector.swift  （拡張: .scr 処理）
docs/manual-testing.md                 （Phase 2 チェックリスト追記）
README.md                              （進捗更新）
```

Phase 1 の `GestureInterpreterTest` は 7 本。Phase 2 でここに追加していく。

---

### Task 1: `GestureInterpreter` を2本指対応のモード式に再構築（右クリック・スクロール）

既存の1本指ロジック（Move / 左クリック / セカンドポインタ無視）を壊さずに、内部を「同時に触れているポインタの集合」を追うモード式ステートマシンへ作り替える。このタスクでは 2本指タップ→右クリック と 2本指ドラッグ→スクロール までを入れる（ダブルタップドラッグと慣性は Task 2/3）。

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt`
- Modify (add tests): `android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt`

**Interfaces:**
- Produces (追加する `TrackpadAction`):
  ```kotlin
  sealed interface TrackpadAction {
      data class Move(val dx: Float, val dy: Float) : TrackpadAction
      data class Click(val button: String, val count: Int = 1) : TrackpadAction
      data class Scroll(val dx: Float, val dy: Float) : TrackpadAction
      data class ButtonDown(val button: String) : TrackpadAction
      data class ButtonUp(val button: String) : TrackpadAction
      data class Fling(val vx: Float, val vy: Float) : TrackpadAction   // Task 3 で使用
  }
  ```
- Consumes: なし（純粋ロジック）。UI からは Phase 1 と同じ `onDown/onMove/onUp/onCancel` を呼ぶ。
- 動作仕様（このタスクの範囲）:
  - 1本指のみ：Phase 1 と同一（ドラッグで Move、タップ<200ms かつ移動<slop で `Click("l")`）。
  - 1本指接地中に2本目が接地したら、モードを TwoFinger に切り替える。**それまでに送った Move は取り消せない**が、以降は Move を出さない。1本指時に出た Move は許容する（実機で問題なければよい）。
  - TwoFinger 中の移動：2点の**重心の移動量**を `Scroll(dx, dy)` として出す（各イベントの重心 - 前回の重心）。重心が動いていなければ何も出さない。
  - TwoFinger で、接地から 200ms 以内に両指が離れ、かつどちらの指も slop 以内 → `Click("r", 1)`（2本指タップ＝右クリック）。それ以外（動いた/長い）は右クリックを出さない。
  - 指の本数が 2→1 に減ったら、残り1本での移動は Move に**戻さない**（スクロール継続は終了、以降 Idle まで何も出さない）。3本目以降は無視。
  - `onCancel()` は全状態をリセットして空リストを返す（押下中フラグ等も戻す）。
- Fling はこのタスクでは出さない（Task 3 で TwoFinger 終了時に追加）。

- [ ] **Step 1: 失敗するテストを追加**（既存の7本はそのまま残す）

```kotlin
// GestureInterpreterTest.kt に追記
    @Test
    fun twoFingerTapIsRightClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 140f, 100f, 10)
        // both lift quickly, little movement
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 101f, 100f, 120))
        assertEquals(listOf(TrackpadAction.Click("r", 1)), g.onUp(1, 141f, 100f, 130))
    }

    @Test
    fun twoFingerDragScrollsByCentroidDelta() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)          // centroid (150,100)
        // move both down by 10 → centroid (150,110)
        val a1 = g.onMove(0, 100f, 110f, 20)
        val a2 = g.onMove(1, 200f, 110f, 21) // after both moved, centroid delta accumulates to +10 in y
        val scrolls = (a1 + a2).filterIsInstance<TrackpadAction.Scroll>()
        assertEquals(10f, scrolls.sumOf { it.dy.toDouble() }.toFloat(), 0.001f)
        assertEquals(0f, scrolls.sumOf { it.dx.toDouble() }.toFloat(), 0.001f)
    }

    @Test
    fun secondFingerStopsEmittingMove() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        g.onMove(0, 10f, 0f, 5)             // one-finger move allowed
        g.onDown(1, 100f, 0f, 10)           // now two-finger
        val a = g.onMove(0, 20f, 0f, 15)    // must not be a Move anymore
        assertEquals(emptyList<TrackpadAction>(), a.filterIsInstance<TrackpadAction.Move>())
    }

    @Test
    fun twoFingerMovedIsNotRightClick() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 5)
        g.onMove(0, 100f, 140f, 20)
        g.onMove(1, 200f, 140f, 21)
        g.onUp(0, 100f, 140f, 40)
        val a = g.onUp(1, 200f, 140f, 45)
        assertEquals(emptyList<TrackpadAction>(), a.filterIsInstance<TrackpadAction.Click>())
    }

    @Test
    fun droppingToOneFingerDoesNotResumeMove() {
        val g = gi()
        g.onDown(0, 0f, 0f, 0)
        g.onDown(1, 100f, 0f, 5)
        g.onUp(1, 100f, 0f, 20)
        val a = g.onMove(0, 40f, 0f, 30)
        assertEquals(emptyList<TrackpadAction>(), a)
    }
```

- [ ] **Step 2: 失敗確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -12`
Expected: 追加テストがコンパイル不能または失敗（`Scroll` 未定義など）

- [ ] **Step 3: 実装（GestureInterpreter を再構築）**

以下で全面置き換え。1本指の Move/タップ挙動は Phase 1 と同値になるよう注意（既存7テストも通ること）。

```kotlin
package dev.eikichi.mactrackpad.gesture

import kotlin.math.hypot
import kotlin.math.max

sealed interface TrackpadAction {
    data class Move(val dx: Float, val dy: Float) : TrackpadAction
    data class Click(val button: String, val count: Int = 1) : TrackpadAction
    data class Scroll(val dx: Float, val dy: Float) : TrackpadAction
    data class ButtonDown(val button: String) : TrackpadAction
    data class ButtonUp(val button: String) : TrackpadAction
    data class Fling(val vx: Float, val vy: Float) : TrackpadAction
}

/**
 * Pure touch → trackpad action state machine. Coordinates are pixels; the caller converts
 * emitted deltas to dp/sensitivity before sending.
 *
 * Modes:
 *  - Idle: no pointers down.
 *  - OneFinger: exactly one pointer; drag → Move, quick still lift → left Click.
 *  - TwoFinger: two pointers; centroid move → Scroll, quick still lift of both → right Click.
 *  - Once a gesture escalates (2nd finger, or a drag lock in Task 2) it does not fall back
 *    to one-finger Move until all fingers lift.
 */
class GestureInterpreter(
    val tapTimeoutMs: Long = 200,
    val tapSlopPx: Float,
) {
    private data class P(var x: Float, var y: Float, val downTime: Long, val downX: Float, val downY: Float, var maxExcursion: Float)

    private val pointers = LinkedHashMap<Int, P>()
    private var mode = Mode.IDLE
    private var lastCentroidX = 0f
    private var lastCentroidY = 0f
    // once true, no more one-finger Move for the rest of this touch sequence
    private var escalated = false

    private enum class Mode { IDLE, ONE, TWO, ENDED }

    fun onDown(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        pointers[pointerId] = P(x, y, timeMs, x, y, 0f)
        return when (pointers.size) {
            1 -> { mode = Mode.ONE; emptyList() }
            2 -> { mode = Mode.TWO; escalated = true; recomputeCentroid(); emptyList() }
            else -> { mode = Mode.ENDED; emptyList() } // 3+ fingers: stop interpreting until reset
        }
    }

    fun onMove(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        val p = pointers[pointerId] ?: return emptyList()
        val dxOne = x - p.x
        val dyOne = y - p.y
        p.x = x; p.y = y
        p.maxExcursion = max(p.maxExcursion, hypot(x - p.downX, y - p.downY))
        return when (mode) {
            Mode.ONE -> {
                if (escalated) emptyList()
                else if (dxOne == 0f && dyOne == 0f) emptyList()
                else listOf(TrackpadAction.Move(dxOne, dyOne))
            }
            Mode.TWO -> {
                val (cx, cy) = centroid()
                val sdx = cx - lastCentroidX
                val sdy = cy - lastCentroidY
                lastCentroidX = cx; lastCentroidY = cy
                if (sdx == 0f && sdy == 0f) emptyList()
                else listOf(TrackpadAction.Scroll(sdx, sdy))
            }
            else -> emptyList()
        }
    }

    fun onUp(pointerId: Int, x: Float, y: Float, timeMs: Long): List<TrackpadAction> {
        val p = pointers[pointerId] ?: return emptyList()
        p.x = x; p.y = y
        p.maxExcursion = max(p.maxExcursion, hypot(x - p.downX, y - p.downY))
        val wasMode = mode
        val liftedCount = pointers.size

        val out = mutableListOf<TrackpadAction>()
        if (wasMode == Mode.ONE && liftedCount == 1 && !escalated) {
            val q = pointers.values.first()
            if (timeMs - q.downTime < tapTimeoutMs && q.maxExcursion <= tapSlopPx) {
                out += TrackpadAction.Click("l", 1)
            }
        } else if (wasMode == Mode.TWO && liftedCount == 2) {
            // right click if BOTH fingers were quick & still; evaluate at the first lift
            val quickStill = pointers.values.all {
                timeMs - it.downTime < tapTimeoutMs && it.maxExcursion <= tapSlopPx
            }
            if (quickStill) out += TrackpadAction.Click("r", 1)
        }

        pointers.remove(pointerId)
        when (pointers.size) {
            0 -> reset()
            1 -> { mode = Mode.ENDED } // dropped from two to one: do not resume Move
            else -> recomputeCentroid()
        }
        return out
    }

    fun onCancel(): List<TrackpadAction> {
        reset()
        return emptyList()
    }

    private fun reset() {
        pointers.clear()
        mode = Mode.IDLE
        escalated = false
        lastCentroidX = 0f; lastCentroidY = 0f
    }

    private fun centroid(): Pair<Float, Float> {
        var sx = 0f; var sy = 0f
        for (p in pointers.values) { sx += p.x; sy += p.y }
        val n = pointers.size.coerceAtLeast(1)
        return (sx / n) to (sy / n)
    }

    private fun recomputeCentroid() {
        val (cx, cy) = centroid()
        lastCentroidX = cx; lastCentroidY = cy
    }
}
```

- [ ] **Step 4: テスト通過確認**（既存7 + 追加5 = 12 本）

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -6`
Expected: `BUILD SUCCESSFUL`。`app/build/test-results/testDebugUnitTest/*.xml` の GestureInterpreter が 12 tests。

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt
git commit -m "feat(android): multi-finger gestures — two-finger tap right-click and scroll"
```

---

### Task 2: ダブルタップ＋ドラッグ → ドラッグ保持

1本指で「タップ→短時間で再接地して動かす」と、左ボタン押下（`ButtonDown("l")`）→ 移動（`Move`）→ 離したら `ButtonUp("l")` を出す。Magic Trackpad の「ダブルタップしてそのままドラッグ」に相当。

**Files:**
- Modify: `GestureInterpreter.kt`
- Modify: `GestureInterpreterTest.kt`

**Interfaces:**
- Produces: 既存 `TrackpadAction` のみ使用（`ButtonDown`/`Move`/`ButtonUp`）。
- 仕様:
  - 1本指の onUp で左クリックを出した後、`doubleTapWindowMs`（既定 300ms、コンストラクタに追加）以内に再度1本指が onDown したら「ドラッグ候補」に入る。
  - ドラッグ候補中に移動が始まったら（最初の onMove で）`ButtonDown("l")` を出し、以後その指の移動を `Move` として出す。指を離したら `ButtonUp("l")`。
  - ドラッグ候補に入った後、移動せずに `doubleTapWindowMs` を超えて指が接地し続けても、動いた時点で drag に入る（時間切れの厳密判定は不要。動くまで待つ）。ただし、再接地がタップ判定（<200ms・slop内）で終わったら通常のクリックとして扱う（＝結果的にダブルクリックにはしない。1回の追加クリックは出さない。YAGNI：ダブルクリックは今は不要）。
  - 実装メモ：`ButtonDown` を一度出したら、その指の onUp では左クリックは出さず必ず `ButtonUp("l")` を出す。2本指に増えた場合はドラッグ候補を破棄（通常の TwoFinger へ）。

- [ ] **Step 1: 失敗するテストを追加**

```kotlin
    private fun giDrag() = GestureInterpreter(tapSlopPx = 10f) // doubleTapWindowMs default 300

    @Test
    fun doubleTapThenDragHoldsLeftButton() {
        val g = giDrag()
        // first tap
        g.onDown(0, 50f, 50f, 0)
        assertEquals(listOf(TrackpadAction.Click("l", 1)), g.onUp(0, 50f, 50f, 80))
        // re-press within window, then move → button down + moves
        g.onDown(0, 50f, 50f, 150)
        val m1 = g.onMove(0, 60f, 50f, 170)
        assertEquals(
            listOf(TrackpadAction.ButtonDown("l"), TrackpadAction.Move(10f, 0f)),
            m1
        )
        val m2 = g.onMove(0, 70f, 50f, 190)
        assertEquals(listOf(TrackpadAction.Move(10f, 0f)), m2)
        assertEquals(listOf(TrackpadAction.ButtonUp("l")), g.onUp(0, 70f, 50f, 300))
    }

    @Test
    fun tapThenTapWithoutMoveDoesNotStartDrag() {
        val g = giDrag()
        g.onDown(0, 50f, 50f, 0)
        g.onUp(0, 50f, 50f, 80)
        g.onDown(0, 50f, 50f, 150)
        // quick still lift again → a normal left click, no ButtonDown/Up
        val a = g.onUp(0, 50f, 50f, 210)
        assertEquals(listOf(TrackpadAction.Click("l", 1)), a)
    }

    @Test
    fun dragCandidateExpiresAfterWindow() {
        val g = giDrag()
        g.onDown(0, 50f, 50f, 0)
        g.onUp(0, 50f, 50f, 80)
        // re-press well after the 300ms window → plain one-finger move, no ButtonDown
        g.onDown(0, 50f, 50f, 500)
        val a = g.onMove(0, 60f, 50f, 520)
        assertEquals(listOf(TrackpadAction.Move(10f, 0f)), a)
    }
```

- [ ] **Step 2: 失敗確認** — `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -12`（新テスト失敗）

- [ ] **Step 3: 実装**

`GestureInterpreter` に以下を加える（差分の要点。既存構造に統合すること）:
- コンストラクタに `val doubleTapWindowMs: Long = 300` を末尾追加。
- フィールド追加：`private var lastTapUpTime = Long.MIN_VALUE`、`private var dragCandidate = false`、`private var dragging = false`。
- 左クリックを出す箇所（`onUp` の ONE 分岐）で、クリックを出すと同時に `lastTapUpTime = timeMs` を記録。
- `onDown` の 1本指分岐で、`timeMs - lastTapUpTime <= doubleTapWindowMs` なら `dragCandidate = true`（そうでなければ `dragCandidate = false`）。`lastTapUpTime` はここで消費（`Long.MIN_VALUE` に戻す）。
- `onMove` の ONE 分岐で、`dragCandidate && !dragging` かつ実際に移動があるときは、`dragging = true; dragCandidate = false` として `listOf(ButtonDown("l"), Move(dx,dy))` を返す。`dragging` 中は通常どおり `Move` を返す。
- `onUp` の ONE 分岐で、`dragging` なら左クリックを出さず `listOf(ButtonUp("l"))` を返し、`dragging = false`。
- 2本指に増えた（`onDown` で size==2）ときは `dragCandidate = false`。もし `dragging` 中に2本目が来たら…は起こりにくいが、安全のため `dragging` は維持し2本指移動は無視（YAGNI、実機で問題があれば別途）。
- `reset()` で `dragCandidate/dragging` を false に、`lastTapUpTime` は保持（次のシーケンスの onDown で判定するため reset では消さない）。ただし `onCancel()` では `dragging` が true なら `ButtonUp("l")` を返してからリセットすること（ボタンが押しっぱなしにならないように）。

`onCancel()` を次のように変更：

```kotlin
    fun onCancel(): List<TrackpadAction> {
        val out = if (dragging) listOf(TrackpadAction.ButtonUp("l")) else emptyList()
        reset()
        return out
    }
```

- [ ] **Step 4: テスト通過確認**（GestureInterpreter 15 本）

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -6`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt
git commit -m "feat(android): double-tap-and-drag holds the left button"
```

---

### Task 3: 慣性スクロール（速度算出 + 純粋な減衰）

2本指スクロールの終了時に指の速度から `Fling(vx, vy)` を出し、UI 側が回す純粋な減衰器 `ScrollInertia` を追加する。減衰は Magic Trackpad 風に指数減衰。

**Files:**
- Modify: `GestureInterpreter.kt`（TwoFinger 終了時に `Fling` を出す。速度は直近の重心移動から算出）
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/ScrollInertia.kt`
- Modify: `GestureInterpreterTest.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/ScrollInertiaTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  // ScrollInertia.kt
  class ScrollInertia(
      val decayPerSecond: Float = 4f,      // e^{-decay*t}; 大きいほど早く止まる
      val minVelocityPx: Float = 30f,      // これ未満で停止（px/s）
      val frameMs: Long = 16L,
  ) {
      /** 初速 (px/s)。tick() が次フレームの (dx,dy) px を返し、停止したら null。 */
      fun start(vx: Float, vy: Float)
      fun tick(): Pair<Float, Float>?      // 1フレーム分のスクロール量 px。停止で null
      fun stop()
      val isActive: Boolean
  }
  ```
- GestureInterpreter 側：TwoFinger で両指のどちらかが離れて2本指スクロールが終わるとき、直近の onMove での重心速度（px/ms → px/s）を保持しておき、`Fling(vx, vy)` を onUp の戻り値に含める（ただし速度が小さいときは Fling を出さない、しきい値 `minFlingPx/s`= 例 50）。速度は「最後の onMove の重心デルタ ÷ 経過ms × 1000」で近似。移動が無ければ Fling なし。
- 仕様（ScrollInertia）:
  - `start(vx,vy)` で初速をセットし active に。
  - `tick()` 呼ぶごとに、現在速度に `frameMs` を掛けた px 量 (v*frame/1000) を返し、速度を `exp(-decayPerSecond*frameMs/1000)` 倍に減衰。速度の大きさ（hypot）が `minVelocityPx` 未満になったら停止して null。
  - `stop()` で即停止（ユーザーが再タッチしたとき用）。

- [ ] **Step 1: 失敗するテスト**

```kotlin
// ScrollInertiaTest.kt
package dev.eikichi.mactrackpad.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.math.abs

class ScrollInertiaTest {
    @Test
    fun decaysAndStops() {
        val si = ScrollInertia(decayPerSecond = 4f, minVelocityPx = 30f, frameMs = 16L)
        si.start(0f, 600f)              // 600 px/s downward
        assertTrue(si.isActive)
        val first = si.tick()!!
        assertEquals(0f, first.first, 0.001f)
        assertEquals(600f * 16f / 1000f, first.second, 0.5f) // ~9.6 px first frame
        var frames = 1
        while (si.tick() != null) { frames++; if (frames > 1000) break }
        assertTrue("should stop in finite frames", frames in 2..1000)
        assertFalse(si.isActive)
        assertNull(si.tick())
    }

    @Test
    fun successiveFramesShrink() {
        val si = ScrollInertia()
        si.start(0f, 800f)
        val a = si.tick()!!.second
        val b = si.tick()!!.second
        assertTrue(abs(b) < abs(a))
    }

    @Test
    fun stopEndsImmediately() {
        val si = ScrollInertia()
        si.start(500f, 0f)
        si.stop()
        assertFalse(si.isActive)
        assertNull(si.tick())
    }
}
```

GestureInterpreterTest 追記:

```kotlin
    @Test
    fun twoFingerFlingEmitsFlingOnRelease() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 0)
        g.onMove(0, 100f, 150f, 16)
        g.onMove(1, 200f, 150f, 16)     // centroid moved +50 in y over 16ms → ~3125 px/s
        g.onUp(0, 100f, 150f, 24)
        val a = g.onUp(1, 200f, 150f, 24)
        val fling = a.filterIsInstance<TrackpadAction.Fling>()
        assertTrue(fling.isNotEmpty())
        assertTrue(fling.first().vy > 0f)
    }

    @Test
    fun slowTwoFingerReleaseHasNoFling() {
        val g = gi()
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 200f, 100f, 0)
        // move very slowly then rest before lifting
        g.onMove(0, 100f, 101f, 200)
        g.onMove(1, 200f, 101f, 200)
        g.onUp(0, 100f, 101f, 600)
        val a = g.onUp(1, 200f, 101f, 600)
        assertEquals(emptyList<TrackpadAction>(), a.filterIsInstance<TrackpadAction.Fling>())
    }
```

- [ ] **Step 2: 失敗確認** — `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -12`

- [ ] **Step 3: 実装**

`ScrollInertia.kt`:

```kotlin
package dev.eikichi.mactrackpad.gesture

import kotlin.math.exp
import kotlin.math.hypot

class ScrollInertia(
    val decayPerSecond: Float = 4f,
    val minVelocityPx: Float = 30f,
    val frameMs: Long = 16L,
) {
    private var vx = 0f
    private var vy = 0f
    private var active = false

    val isActive: Boolean get() = active

    fun start(vx: Float, vy: Float) {
        this.vx = vx; this.vy = vy
        active = hypot(vx, vy) >= minVelocityPx
    }

    fun tick(): Pair<Float, Float>? {
        if (!active) return null
        val dt = frameMs / 1000f
        val dx = vx * dt
        val dy = vy * dt
        val factor = exp(-decayPerSecond * dt)
        vx *= factor; vy *= factor
        if (hypot(vx, vy) < minVelocityPx) active = false
        return dx to dy
    }

    fun stop() { active = false; vx = 0f; vy = 0f }
}
```

`GestureInterpreter` の TwoFinger 終了時の Fling：
- フィールド追加：`private var lastScrollVx = 0f`、`private var lastScrollVy = 0f`、`private var lastScrollTime = 0L`。`companion object { const val MIN_FLING_PX_PER_S = 50f }`。
- `onMove` の TWO 分岐で Scroll を出すとき、`dt = (timeMs - lastScrollTime)`（ms、0 なら 1 とみなす）から `lastScrollVx = sdx / dt * 1000f`、`lastScrollVy = sdy / dt * 1000f`、`lastScrollTime = timeMs` を更新。TwoFinger 開始（onDown で size==2）と recomputeCentroid 時に `lastScrollTime = timeMs`（onDown の引数）で初期化し、速度を 0 に。
- `onUp` で「TWO から最初の指が離れて2本指スクロールが終わる瞬間」（`wasMode == TWO && liftedCount == 2`）に、右クリックを出さない場合のみ、`hypot(lastScrollVx, lastScrollVy) >= MIN_FLING_PX_PER_S` なら `out += Fling(lastScrollVx, lastScrollVy)`。右クリック（quickStill）のときは Fling を出さない。
- `reset()` で lastScroll* を 0 に。

  注意：`onDown(size==2)` の引数名は `timeMs` なので、`recomputeCentroid()` 呼び出しの近くで `lastScrollTime = timeMs` を設定する。テスト `twoFingerFlingEmitsFlingOnRelease` は最初の onMove の時刻 16ms と直前の基準時刻からの差で速度を出す想定。基準時刻は2本目の onDown の時刻（0ms）なので dt=16ms、sdy=+50 → vy≈3125 px/s（> 50）。`slowTwoFingerReleaseHasNoFling` は最後の onMove(200ms) 後 onUp(600ms) で、最後の速度は sdy=1px/(200-0)ms→ 5px/s（< 50）で Fling なし。

- [ ] **Step 4: テスト通過確認**（GestureInterpreter 17 本 + ScrollInertia 3 本）

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -6`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/ android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/
git commit -m "feat(android): fling velocity on two-finger release and ScrollInertia decay"
```

---

### Task 4: Mac 側 `EventInjector` にスクロール注入を追加

`.scr(dx, dy)` を受けてピクセル単位のスクロールイベントを注入する。ナチュラル方向（指の移動と同符号でコンテンツが動く）。

**Files:**
- Modify: `mac-companion/Sources/TrackpadCompanion/EventInjector.swift`

**Interfaces:**
- Consumes: `Message.scr(dx, dy)`（既存）。
- 仕様:
  - `CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 2, wheel1: <縦>, wheel2: <横>, wheel3: 0)` を作成し `post(tap: .cghidEventTap)`。
  - macOS の縦スクロール `wheel1` は「正で上方向にコンテンツ移動（＝ホイールを上に回す）」。ナチュラルスクロールで「指を下へ→コンテンツ下へ（画面は上に進む）」の Magic Trackpad 挙動に合わせるには、指の下移動（Android の `dy > 0`）をコンテンツ下方向にする。ここでは **`wheel1 = Int32(-dy)`, `wheel2 = Int32(-dx)`** を基準とし、実機で方向が逆なら符号を反転する（この符号決定は実機テストで確定。コード中にコメントで明記）。
  - `.scr` を受けたら `position = nil` は不要（カーソルは動かさない）。押下中フラグにも触れない。
  - 値は `Int32` に丸める。小数の取りこぼしは Android 側が px を積算して送るため Mac 側での残差処理は不要（必要なら後続 Phase）。

- [ ] **Step 1: 実装（`handle` の `default` 直前に分岐追加）**

```swift
        case let .scr(dx, dy):
            // Natural scrolling: finger-down (dy>0) should move content the Magic Trackpad way.
            // wheel1 = vertical, wheel2 = horizontal, pixel units. Sign verified on device (Task 4 manual);
            // flip here if direction feels inverted.
            if let ev = CGEvent(scrollWheelEvent2Source: nil, units: .pixel,
                                wheelCount: 2, wheel1: Int32(-dy), wheel2: Int32(-dx), wheel3: 0) {
                ev.post(tap: .cghidEventTap)
            }
```

（`Message.scr` の連想値名は Phase 1 の定義に合わせる。`case let .scr(dx, dy)` で受けられることを `Message.swift` で確認すること。）

- [ ] **Step 2: ビルド確認**

Run: `cd mac-companion && swift build 2>&1 | grep -E "error|warning" | head; swift test 2>&1 | grep -E "Executed [0-9]+ tests" | tail -1`
Expected: エラー・警告なし、27 tests 通過（Core のテストは不変）。

- [ ] **Step 3: Commit**

```bash
git add mac-companion/Sources/TrackpadCompanion/EventInjector.swift
git commit -m "feat(mac): pixel-precise scroll injection for scr messages"
```

---

### Task 5: `VolumeButtonMapper`（純粋ロジック）

Android の KeyEvent 列を `btn` アクションに変換する純粋クラス。Activity から独立してテストする。

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapper.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapperTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  sealed interface VolumeAction {
      data class Button(val button: String, val down: Boolean) : VolumeAction   // "l"/"r"
  }
  class VolumeButtonMapper(
      var upButton: String = "l",     // 音量UP の割当（既定 左）
      var downButton: String = "r",   // 音量DOWN の割当（既定 右）
  ) {
      /** KEYCODE_VOLUME_UP/DOWN の押下。repeatCount==0 のときだけ down を出す。
       *  戻り値: (consumed: Boolean, actions: List<VolumeAction>)。consumed=true なら音量変更を抑止。 */
      fun onKeyDown(keyCode: Int, repeatCount: Int): Pair<Boolean, List<VolumeAction>>
      fun onKeyUp(keyCode: Int): Pair<Boolean, List<VolumeAction>>
      /** フォアグラウンド喪失など。押下中のボタンがあれば up を出す。 */
      fun onFocusLost(): List<VolumeAction>
      val isAnyDown: Boolean
  }
  ```
  `KEYCODE_VOLUME_UP = 24`, `KEYCODE_VOLUME_DOWN = 25`（android.view.KeyEvent の定数。テストでは直値でよいが、実装は `KeyEvent.KEYCODE_VOLUME_UP` を参照）。
- 仕様:
  - `onKeyDown`：音量キーでなければ `(false, [])`。音量キーなら常に consumed=true。`repeatCount == 0` かつ そのキーがまだ押下記録に無ければ、対応ボタンの `Button(btn, down=true)` を出し押下記録に追加。`repeatCount > 0`（リピート）や二重 DOWN は `(true, [])`（消費のみ）。
  - `onKeyUp`：音量キーでなければ `(false, [])`。音量キーなら consumed=true。そのキーが押下記録にあれば `Button(btn, down=false)` を出して記録から削除。無ければ `(true, [])`。
  - `onFocusLost`：押下中の全ボタンに `down=false` を出し、記録をクリア。
  - `upButton`/`downButton` は可変（Phase 5 の設定で入替可能にするため）。

- [ ] **Step 1: 失敗するテスト**

```kotlin
// VolumeButtonMapperTest.kt
package dev.eikichi.mactrackpad.gesture

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// KeyEvent constants are just ints; if Robolectric isn't set up, replace with 24/25 literals.
class VolumeButtonMapperTest {
    private val UP = 24    // KeyEvent.KEYCODE_VOLUME_UP
    private val DOWN = 25  // KeyEvent.KEYCODE_VOLUME_DOWN

    @Test
    fun volumeUpDownMapsToLeftButtonDownUp() {
        val m = VolumeButtonMapper()
        val (c1, a1) = m.onKeyDown(UP, 0)
        assertTrue(c1)
        assertEquals(listOf(VolumeAction.Button("l", true)), a1)
        assertTrue(m.isAnyDown)
        val (c2, a2) = m.onKeyUp(UP)
        assertTrue(c2)
        assertEquals(listOf(VolumeAction.Button("l", false)), a2)
        assertFalse(m.isAnyDown)
    }

    @Test
    fun repeatEventsAreConsumedButEmitNothing() {
        val m = VolumeButtonMapper()
        m.onKeyDown(DOWN, 0)
        val (c, a) = m.onKeyDown(DOWN, 1)
        assertTrue(c)
        assertEquals(emptyList<VolumeAction>(), a)
    }

    @Test
    fun downMapsToRightByDefault() {
        val m = VolumeButtonMapper()
        val (_, a) = m.onKeyDown(DOWN, 0)
        assertEquals(listOf(VolumeAction.Button("r", true)), a)
    }

    @Test
    fun nonVolumeKeysAreNotConsumed() {
        val m = VolumeButtonMapper()
        val (c, a) = m.onKeyDown(66 /* ENTER */, 0)
        assertFalse(c)
        assertEquals(emptyList<VolumeAction>(), a)
    }

    @Test
    fun focusLostReleasesHeldButtons() {
        val m = VolumeButtonMapper()
        m.onKeyDown(UP, 0)
        val a = m.onFocusLost()
        assertEquals(listOf(VolumeAction.Button("l", false)), a)
        assertFalse(m.isAnyDown)
    }

    @Test
    fun swappedAssignment() {
        val m = VolumeButtonMapper(upButton = "r", downButton = "l")
        assertEquals(listOf(VolumeAction.Button("r", true)), m.onKeyDown(UP, 0).second)
    }
}
```

注意：`android.view.KeyEvent` 定数は JVM ユニットテストでは実際には不要（テストは直値 24/25 を使う）。上記テストは `KeyEvent` を import していないので Robolectric 不要。`@RunWith` と Robolectric の行は使わないので**書かない**こと（上のサンプルから import と RunWith を除く）。実装側だけ `KeyEvent.KEYCODE_VOLUME_UP/DOWN` を参照する（android.jar はコンパイル時に存在する）。

- [ ] **Step 2: 失敗確認** — `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -12`

- [ ] **Step 3: 実装**

```kotlin
package dev.eikichi.mactrackpad.gesture

import android.view.KeyEvent

sealed interface VolumeAction {
    data class Button(val button: String, val down: Boolean) : VolumeAction
}

/**
 * Pure mapping of hardware volume KeyEvents to mouse-button actions. The Activity feeds
 * dispatchKeyEvent here; when this returns consumed=true it must swallow the event so the
 * system volume does not change. Only active while the app has focus.
 */
class VolumeButtonMapper(
    var upButton: String = "l",
    var downButton: String = "r",
) {
    private val down = HashMap<Int, String>() // keyCode → button currently held

    val isAnyDown: Boolean get() = down.isNotEmpty()

    private fun buttonFor(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> upButton
        KeyEvent.KEYCODE_VOLUME_DOWN -> downButton
        else -> null
    }

    fun onKeyDown(keyCode: Int, repeatCount: Int): Pair<Boolean, List<VolumeAction>> {
        val b = buttonFor(keyCode) ?: return false to emptyList()
        if (repeatCount == 0 && !down.containsKey(keyCode)) {
            down[keyCode] = b
            return true to listOf(VolumeAction.Button(b, true))
        }
        return true to emptyList()
    }

    fun onKeyUp(keyCode: Int): Pair<Boolean, List<VolumeAction>> {
        val b = buttonFor(keyCode) ?: return false to emptyList()
        val held = down.remove(keyCode)
        return if (held != null) true to listOf(VolumeAction.Button(held, false))
        else true to emptyList()
    }

    fun onFocusLost(): List<VolumeAction> {
        if (down.isEmpty()) return emptyList()
        val out = down.values.map { VolumeAction.Button(it, false) }
        down.clear()
        return out
    }
}
```

- [ ] **Step 4: テスト通過確認**（VolumeButtonMapper 6 本）

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -6`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapper.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapperTest.kt
git commit -m "feat(android): pure VolumeButtonMapper for hardware volume-key clicks"
```

---

### Task 6: UI 統合（scroll/fling/drag/right-click の送信、ボリューム横取り、ハプティクス）

`TrackpadScreen` で新アクションを送信し、慣性コルーチンを回し、`MainActivity` でボリュームキーを横取りする。実機で全ジェスチャを確認する。

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt`

**Interfaces:**
- Consumes: `GestureInterpreter`（新アクション）、`ScrollInertia`、`VolumeButtonMapper`、`Message.Scr/Btn/Click`、`ConnectionManager.send`。
- 仕様（TrackpadScreen）:
  - アクション処理を拡張：
    - `Move` → 既存どおり `onMove`（感度・dp 換算）。
    - `Click` → `onSend(Message.Click(button, count))` ＋ ハプティクス（左右とも `HapticFeedbackType.LongPress` でよい。右クリックは少し強めにしたい場合は同じで可）。
    - `Scroll(dx,dy)` → スクロールも px→dp 換算（Move と同じ係数 `sensitivity / density.density`）して `onSend(Message.Scr(dx*k, dy*k))`。慣性が動作中なら `inertia.stop()`（新しいタッチが来たら慣性を止める）。
    - `ButtonDown(b)`/`ButtonUp(b)` → `onSend(Message.Btn(b, "d"/"u"))`。ButtonDown 時にハプティクス。
    - `Fling(vx,vy)` → `inertia.start(vx*k, vy*k)` し、慣性コルーチンを起動（`LaunchedEffect` ではなく、`rememberCoroutineScope` で `while (inertia.isActive) { inertia.tick()?.let { onSend(Message.Scr(it.first, it.second)) }; delay(16) }`）。多重起動しないよう `Job` を1つ保持して再起動時にキャンセル。
  - タッチ開始（`changedToDown`）時に慣性が動作中なら止める（指を置いたら慣性キャンセル）。
  - `suppressTaps`：ボリュームボタン押下中はタップ（クリック）を無効化する。`TrackpadScreen` は外部から `suppressTaps: Boolean`（State）を受け取り、`GestureInterpreter` にそれを渡す方法が要る。**簡潔化のため**、`GestureInterpreter` に `var suppressTaps: Boolean = false` を追加し、`onUp` の左/右クリック生成箇所で `!suppressTaps` を条件に加える（Move/Scroll/Drag は出す）。`TrackpadScreen` は composition 時に `interpreter.suppressTaps = suppressTaps` を毎回反映。
- 仕様（MainActivity）:
  - `VolumeButtonMapper` を1つ保持（ViewModel か Activity フィールド）。`ConnectionManager.send` に届くよう、ViewModel 経由でアクションを送る。
  - `override fun dispatchKeyEvent(event: KeyEvent): Boolean`：
    - トラックパッド画面表示中（ペアリング済み）かつ接続時のみ横取り。`event.action == ACTION_DOWN` → `mapper.onKeyDown(event.keyCode, event.repeatCount)`、`ACTION_UP` → `mapper.onKeyUp(event.keyCode)`。返った actions を `Btn` にして `vm.connection.send(...)`。consumed=true なら `return true`（音量変更抑止）。
    - consumed=false なら `super.dispatchKeyEvent(event)`。
    - ペアリング前・未接続時は横取りしない（`super` に流す）＝通常音量。
  - `override fun onWindowFocusChanged(hasFocus: Boolean)`：`false` のとき `mapper.onFocusLost()` の各アクションを `Btn up` として送り、`interpreter` 側の suppressTaps も解除。フォアグラウンド復帰時は何もしない。
  - `suppressTaps` の状態を Compose に渡す：`MainActivity` に `mutableStateOf(false)` を持ち、`mapper.isAnyDown` の変化に合わせて更新、`TrackpadScreen(suppressTaps = ...)` に渡す。ボリューム down 送信時に true、up/focusLost で false。

  実装の単純化案：`AppViewModel` に `val volumeMapper = VolumeButtonMapper()` と `var suppressTaps by mutableStateOf(false)`（Compose State）を置き、`fun onVolumeKey(down: Boolean, keyCode: Int, repeat: Int): Boolean` を用意して MainActivity から呼ぶ。ViewModel 内で `connection.send(Message.Btn(...))` と `suppressTaps` 更新を行い、consumed を返す。MainActivity は `dispatchKeyEvent` でこれを呼ぶだけにする。フォーカス処理も `fun onFocusLost()` を ViewModel に。

- [ ] **Step 1: TrackpadScreen を拡張**（アクション分岐と慣性コルーチン）

`TrackpadScreen` のシグネチャに `suppressTaps: Boolean = false` を追加。`interpreter` の生成後に `interpreter.suppressTaps = suppressTaps` を composition 本体で反映。`rememberCoroutineScope` と `remember { ScrollInertia() }` を用意。アクション処理を上記仕様どおりに実装。`k = sensitivity / density.density` は Move/Scroll/Fling で共通。慣性 Job は `remember { mutableStateOf<Job?>(null) }` で保持し、`Fling` 受信で既存 Job を cancel してから起動、`changedToDown` 検知時に `inertia.stop()` と Job cancel。

（完全なコードは既存 `TrackpadScreen.kt` の pointerInput ループを土台に、`for (a in actions)` の `when` を全アクション対応に拡張する。ButtonDown/ButtonUp/Scroll/Fling を追加し、Move/Click は既存のまま。）

- [ ] **Step 2: MainActivity を拡張**（dispatchKeyEvent, onWindowFocusChanged, suppressTaps 受け渡し）

`AppViewModel` に `volumeMapper`, `suppressTaps`（Compose State）, `onVolumeKey(...)`, `onFocusLost()` を追加。`MainActivity.dispatchKeyEvent`/`onWindowFocusChanged` を実装。`TrackpadScreen(..., suppressTaps = vm.suppressTaps)` を渡す。横取りはペアリング済みかつ `state is Connected` のときのみ。

- [ ] **Step 3: ビルド & ユニットテスト（回帰）**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest :app:assembleDebug 2>&1 | tail -6`
Expected: BUILD SUCCESSFUL、全ユニットテスト通過（新規ロジックのテストは Task 1/3/5 で済み。UI はユニットテスト対象外）。警告なし。

- [ ] **Step 4: 実機で全ジェスチャ確認（手動）**

前提：`cd mac-companion && scripts/bundle-app.sh` → **再ビルドしたので** `tccutil reset Accessibility dev.eikichi.mactrackpad.companion` → `open build/MacTrackpadCompanion.app` → アクセシビリティ再付与 → 再起動。Android は `cd android-app && ./gradlew :app:installDebug`。USB 直結の低遅延で確認するなら `adb reverse tcp:47800 tcp:47800` して手動 IP `127.0.0.1` で接続。

確認：
1. 2本指タップ → 右クリック（コンテキストメニューが出る）
2. 2本指ドラッグ → スクロール。方向がナチュラル（指を下→ページが下に進む＝Magic Trackpad と同じ）か。**逆なら** `EventInjector.swift` の `wheel1/wheel2` の符号を反転してコミット（Task 4 のコメント参照）
3. 速くフリックして離す → 慣性で少し流れて止まる
4. ダブルタップ＋ドラッグ → ウィンドウのタイトルバーで掴んで移動できる
5. 音量UP を押しながら指でなぞる → ドラッグ（範囲選択やウィンドウ移動）。離すと確定。音量が変わらないこと
6. 音量DOWN → 右クリック相当（押下中 right down、離して up）
7. アプリをバックグラウンドにすると音量ボタンが通常の音量調整に戻ること
8. クリック/右クリック/ドラッグ開始時に軽いハプティクス

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt
git commit -m "feat(android): wire scroll/fling/drag/right-click and volume-button clicks into the UI"
```

（`EventInjector.swift` の符号反転が必要だった場合は別コミット `fix(mac): flip scroll direction to natural` で。）

---

### Task 7: 手動テストチェックリストと README 更新

**Files:**
- Modify: `docs/manual-testing.md`
- Modify: `README.md`

- [ ] **Step 1: manual-testing.md に Phase 2 セクションを追記**

```bash
cat >> docs/manual-testing.md <<'EOF'

## Phase 2: ジェスチャ一式 + ボリュームボタンクリック

- [ ] 2本指タップで右クリック（コンテキストメニューが出る）
- [ ] 2本指ドラッグでスクロール。方向が Magic Trackpad と同じナチュラル方向
- [ ] 速く2本指フリックして離すと慣性で少し流れて止まる
- [ ] 指を置くと慣性スクロールが即止まる
- [ ] ダブルタップ＋ドラッグでウィンドウのタイトルバーを掴んで移動できる
- [ ] 音量UPを押しながら指でなぞるとドラッグ（押下中は左ボタン保持、離すと確定）
- [ ] 音量UP/DOWN 押下中は端末の音量が変化しない
- [ ] 音量DOWN で右クリック相当の操作ができる
- [ ] アプリをバックグラウンドにすると音量ボタンが通常の音量調整に戻る
- [ ] クリック・右クリック・ドラッグ開始時に軽いハプティクスがある
- [ ] ボリュームボタン押下中はタップによるクリックが誤発火しない
EOF
```

- [ ] **Step 2: README の進捗を更新**

`README.md` の進捗セクションで Phase 2 を `[x]` にする（`- [ ] Phase 2: ...` を `- [x] Phase 2: ...` に置換）。

- [ ] **Step 3: Commit**

```bash
git add docs/manual-testing.md README.md
git commit -m "docs: phase 2 manual test checklist and progress update"
```

---

## Self-Review（作成時に実施）

- **Spec coverage（Phase 2 範囲）**: 右クリック（2本指タップ）✔ Task1、スクロール（2本指ドラッグ）✔ Task1+4、慣性 ✔ Task3+6、ダブルタップ＋ドラッグ ✔ Task2、ボリュームボタンクリック（UP=左/DOWN=右、押下中down・離すup、repeat抑止、フォーカス喪失で解除、フォアグラウンド限定、押下中タップ無効）✔ Task5+6、ハプティクス ✔ Task6。ピンチズームは Phase 6（対象外）。感度/方向反転/割当入替の設定UIは Phase 5（デフォルト値のみ）。
- **Type consistency**: `TrackpadAction` に `Scroll/ButtonDown/ButtonUp/Fling` を追加し全 Task で同名使用。`VolumeAction.Button(button, down)`、`VolumeButtonMapper.onKeyDown/onKeyUp/onFocusLost` を Task5→Task6 で一致。`Message.Scr(dx,dy)`/`Btn(b,s)`/`Click(b,n)` は Phase 1 既存。`ScrollInertia.start/tick/stop/isActive` を Task3→Task6 で一致。
- **既知の判断点**:
  - スクロール方向の符号は実機で最終確定（Task4/Task6 にコメントと手順を明記）。
  - `GestureInterpreter.suppressTaps` は可変フィールドで UI から反映（純粋性は保つ＝入力にのみ依存）。
  - 1本指→2本指へ移行する瞬間に、既に送った Move は取り消さない（実機で問題があれば Phase 5 で「2本指確定までの短い保留」を検討）。
  - Fling 速度は最後の onMove の重心デルタからの近似。実機で敏感すぎ/鈍すぎなら `MIN_FLING_PX_PER_S` と `ScrollInertia.decayPerSecond` を調整。
