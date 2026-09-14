# ショートカット帯（Shortcut Rail）設計書

日付: 2026-09-13
状態: 承認済み（brainstorming 完了）

> **2026-09-14 変更**: §2.1 の端スワイプは実機（Xperia）で Android の「戻る」ジェスチャー／OEM のサイドジェスチャーと競合し、`systemGestureExclusion` でも解消しなかったため廃止。帯はトップバーの ⌘ ボタン（トグル）で開閉する。ボタンは帯が開いている間、および修飾キーをホールド中に強調表示される。ハンドル線は削除。同日、音量ボタンの「アプリ切替」モード（§2.5）と設定の「ショートカット帯」セクション（§2.6、帯を出す側）は不便だったため削除。帯は右端固定、音量ボタンはマウスボタン専用に戻した。
前提: `2026-09-12-android-mac-trackpad-design.md` の Phase 1〜6 が main にマージ済み。

## 1. ゴール

ソファでの動画・ブラウジング中に ⌘Tab / ⌘@ などの切替系ショートカットを、キーボードパネルを開かずに片手で気軽に使えるようにする。

- 既存のキーボードパネル（修飾キーチップ + テキスト入力）は一切変更しない
- トラックパッド画面の常設物を増やさない（薄いエッジハンドルのみ）
- 修飾キーを「押したまま」にできる（⌘ をホールドして Tab を連打 → アプリスイッチャーを巡回）

### やらないこと（YAGNI）

巡回モード専用 UI、自動確定タイマー、帯の並び編集、マクロ（複数キー連続）、Mac 側の前面アプリ通知、音量ボタンでのホールド。

## 2. UX

### 2.1 エッジハンドル

- パッド右端（設定で左端）の垂直中央に、幅 4dp・高さ 48dp の縦線。色は `PadHint` と同じ低コントラスト（onSurfaceVariant α0.55）。
- パッド端 16dp 以内で押下を開始し、内側へ 24dp 以上動かすと帯が開く。この判定は `GestureInterpreter` より前段（帯用の pointerInput レイヤー）で行い、条件を満たした時点で以降のイベントを消費する。条件を満たさない（端で押したが動かない、上下に動いた等）場合は通常のトラックパッド操作として `GestureInterpreter` に渡す。
- 帯が開いている間は、帯の外側（パッド面）をタップすると閉じる。ホールド中の修飾キーがある間は閉じない（帯外タップは無視）。
- 帯が開いている間、パッド面へのポインタ操作は帯外タップ判定にのみ使い、カーソル移動等は送らない。

### 2.2 帯（ShortcutRail）

- パッド上に重なる幅 72dp の縦 1 列カード。`surfaceContainerHigh`、角丸 20dp、開閉はスライドアニメーション。
- ボタン 10 個（上から）: **⌘ ⇧ ⌃ ⌥** | **Tab @ Space Esc ← →**
  - 修飾 4 つは「ホールド対象」、残り 6 つは「押す対象」
  - 選定理由: ⌘Tab / ⌘⇧Tab / ⌘@ の切替、⌘Space の Spotlight、Esc で切替中止、←→ はスイッチャー内移動と ⌃←→ のデスクトップ切替
- 各ボタンは 48dp 角、押す対象は `surfaceContainerHighest`、修飾キーは状態で色が変わる（下記）。

### 2.3 操作

| 操作 | 対象 | 挙動 | 送信 |
|---|---|---|---|
| タップ | 押す対象 | そのキーを 1 回押す。スティッキー修飾があれば乗せて消費 | `key k mod=[sticky…]` |
| タップ | 修飾キー | スティッキー切替（次の 1 キーだけ乗る）。ホールド中の修飾をタップした場合は無視 | なし |
| 長押し (≥400ms) | 修飾キー | ホールド切替。ホールド ON でスティッキーだった場合はスティッキーを解除 | `mod m s=d` / `mod m s=u` |
| 長押し | 押す対象 | タップと同じ | 同上 |

- 修飾キーの見た目: 通常 = `surfaceContainerHighest`、スティッキー = `secondaryContainer`、ホールド = `primaryContainer` + 太字。
- ホールド中はハンドル線も `primary` 色にしてホールド状態を帯を閉じていても示す。
- ホールド中に別の修飾を長押しすれば複数ホールド可。
- ホールド中の修飾は Mac 側で物理的に押されている状態なので、`key` の `mod` にはスティッキー分のみを載せる（ホールド分は Mac が合成）。
- タップ・長押し確定時にハプティクス（既存と同じ `LongPress`）。

### 2.4 安全弁（ホールド全解除）

以下のいずれかで Android は全ホールドを `mod s=u` で解除し、帯の表示も戻す。

- 帯を閉じる操作は禁止しているため対象外。ただし **キーボードパネルの開閉**、**設定画面へ遷移**、**Activity の onWindowFocusChanged(false)**（既存の音量ボタン解放と同じフック）、**接続断**（Connected 以外へ遷移）で解除。
- Mac 側もセッション close 時に `releaseAll()` でホールド中の修飾を flagsChanged up で解放する。
- 同一修飾に対する `mod d` の重複、未ホールドへの `mod u` は両側とも無害（冪等）。

### 2.5 音量ボタン

設定「音量ボタンの役割」を排他 2 択にする。

- **マウスボタン**（既定、現状どおり。左右入替スイッチはこのモード時のみ表示）
- **アプリ切替**: 音量↑ = `key tab mod=[cmd]`、音量↓ = `key tab mod=[cmd,shift]` を押下時に 1 ショット。長押しリピートは無視。帯とは独立し、ホールドとも連動しない。

### 2.6 設定画面

「ショートカット帯」セクションを追加。

- 帯の位置: 右 / 左（SegmentedButton）
- 音量ボタンの役割: マウスボタン / アプリ切替（SegmentedButton）。「音量ボタンの左右を入れ替え」はマウスボタン時のみ表示。

## 3. プロトコル追加（v1 互換拡張）

`protocol/PROTOCOL.md` に追記:

| 方向 | t | フィールド | 説明 |
|---|---|---|---|
| A→M | mod | m:"cmd"\|"ctrl"\|"opt"\|"shift", s:"d"\|"u" | 修飾キーを押し下げ / 解放したままにする。以降の `key` に合成される。セッション close で全解放 |

- WebSocket のみ（UDP には流さない）。
- 未知の `m` / `s` は Mac 側で protocol エラーにせず破棄（ログのみ）。
- `protocol/fixtures/` に `mod-down.json`, `mod-up.json` を追加し、両側のデコードテストで使う。

## 4. Mac 側

- `TrackpadCore/Message.swift`: `case mod(m: String, down: Bool)` を追加、Codable 対応。
- `TrackpadCore/KeyMap.swift`: `flags(for: [String])` を再利用。修飾名 → 仮想キーコード（55/56/58/59）の対応を `KeyMap.modifierKeyCode(_:)` として公開し、`TextInjector.modifierOrder` と一本化。
- `TextInjector`:
  - `held: CGEventFlags` を持つ。`hold(mod, down)` で flagsChanged を post し `held` を更新。既に同じ状態なら何もしない。
  - `press(_ stroke)` は `stroke.flags ∪ held` を keyDown/keyUp の `.flags` に載せる。flagsChanged の一時 assert / release は **`held` に含まれない修飾についてのみ**行う（ホールド中の修飾を一時 release で落とさないため）。
  - `releaseHeld()` で全て flagsChanged up。`EventInjector.releaseAll()` から呼ぶ。
- `EventInjector.handle`: `.mod` を `text.hold` に委譲。`.key` で「単一文字・修飾なし」をテキスト注入している分岐は、`held` が空でない場合はキーストロークとして扱う（⌘ ホールド中の `@` が文字入力にならないように）。
- `SessionStateMachine`: 認証済み状態で `.mod` を `.inject` に流す（`.key` と同じ扱い）。
- `@` の解決: 既存の `KeyMap.resolve` は ANSI 固定表なので `@` が無い。`resolve` が失敗した単一文字は `TextInjector.keyCode(for:)`（現在のレイアウトで `UCKeyTranslate`）にフォールバックする。JIS レイアウトでは `@` が kVK_ANSI_LeftBracket(33) に解決され、macOS の「次のウインドウを操作対象にする」(⌘@) が発火する。ABC レイアウトでは ⇧2 になり期待通りに動かないため、手動テストで JIS 前提を確認し README に注記する。

## 5. Android 側

### 5.1 純粋ロジック（ユニットテスト対象）

`text/ShortcutRailState.kt`（新規、`KeyPanelState` と同じ流儀の純粋クラス）

```kotlin
class ShortcutRailState {
    val sticky: Set<Modifier>
    val held: Set<Modifier>
    fun tap(key: String): List<Message>          // Key(k, sticky.wire) を返しスティッキー消費
    fun tapModifier(m: Modifier): List<Message>  // held に含まれれば空、そうでなければ sticky トグル
    fun longPressModifier(m: Modifier): List<Message> // held トグル、Mod(d|u) を返す。sticky から除去
    fun releaseAll(): List<Message>              // held 全てに Mod(u)
}
```

`protocol/Message.kt`: `@SerialName("mod") data class Mod(val m: String, val s: String)` を追加。

`gesture/VolumeButtonMapper.kt`: `mode: VolumeMode`（`MOUSE` / `APP_SWITCH`）を追加。`APP_SWITCH` では onKeyDown(repeat=0) で `VolumeAction.Shortcut(Message.Key("tab", mods))` を返し、onKeyUp は消費のみ。`MOUSE` は現状維持。

`settings/Settings.kt`: `railSide: String = "RIGHT"`, `volumeMode: String = "MOUSE"` を追加（不正値は既定値に矯正）。

### 5.2 UI

- `ui/ShortcutRail.kt`（新規）: 帯本体。`ShortcutRailState` を `remember` し、`onSend` にメッセージを流す。ボタンは `combinedClickable(onClick, onLongClick)`。
- `ui/TrackpadScreen.kt`: パッドの `Box` に
  1. エッジハンドル（`Alignment.CenterEnd` / `CenterStart`）
  2. 帯オープン用の pointerInput レイヤー（端 16dp 判定 → 開く）
  3. 帯が開いている間のオーバーレイ（帯外タップで閉じる、ホールド中は無視）
  4. `AnimatedVisibility` で `ShortcutRail`
  を追加。`railOpen` は `rememberSaveable`。
- 安全弁: `ShortcutRail` の状態を `TrackpadScreen` 側で `remember` し、`keyboardOpen` 変化・`onOpenSettings`・`state !is Connected` の `LaunchedEffect` で `releaseAll()` を送る。`MainActivity.onWindowFocusChanged(false)` は `AppViewModel.onFocusLost()` を既に呼んでいるので、そこから ViewModel 経由で解除通知を流す（`releaseHoldsRequests: SharedFlow<Unit>` を追加し `TrackpadScreen` が collect）。
- `ui/SettingsScreen.kt`: セクション追加（2.6）。
- `ui/TrackpadChrome.kt`: `PadHint` に「端スワイプ | ショートカット」を 1 項目追加。

### 5.3 GestureInterpreter との境界

帯オープン判定は `GestureInterpreter` を変更せずに実現する。端 16dp 内で押下開始したポインタは帯レイヤーが「保留」し、24dp 内側へ動いたら帯を開いて消費、それ以外（指を離した / 上下・外側へ 24dp 動いた）の場合は保留していた down/move を `GestureInterpreter` に順番に流す。保留中は 1 本指のみ対象とし、2 本目が触れた時点で保留を解除して全部流す。

## 6. テスト

### ユニット（Android, JVM）

- `ShortcutRailStateTest`: タップで sticky 消費、修飾タップのトグル、長押しで `Mod d/u`、hold 中の修飾タップ無視、hold ON で sticky 解除、`releaseAll` の内容と冪等性。
- `VolumeButtonMapperTest`: `APP_SWITCH` で ↑=⌘Tab、↓=⌘⇧Tab、リピート無視、`MOUSE` は既存テスト通過。
- `WireTest`: `mod` の encode/decode がフィクスチャと一致。
- `SettingsRepositoryTest`: 新キーの既定値と不正値の矯正。

### ユニット（Mac, swift test）

- `MessageTests`: `mod` フィクスチャのデコード、未知の `m` は無害。
- `KeyMapTests`: `modifierKeyCode` の対応、`resolve` 失敗時のフォールバック方針（フォールバック自体は CoreGraphics 依存なので Companion 側で手動確認）。
- `SessionStateMachineTests`: 認証済みで `.mod` → `.inject`、未認証では拒否。

### 手動（`docs/manual-testing.md` に追記）

1. 右端スワイプで帯が開く／帯外タップで閉じる／端で止めた指はカーソル移動になる
2. ⌘ 長押し → Tab 連打でスイッチャーが巡回 → ⌘ 長押しで確定
3. ⌘ 長押し → ⇧ 長押し → Tab で逆順
4. ⌘ 長押し → @ で同一アプリのウインドウ切替（JIS）
5. ⌘ ホールド中にキーボードパネルを開く／設定へ行く／アプリを背面に回す／Mac 側を落とす → Mac の修飾が残らない（メモ帳で文字入力が正常）
6. 音量ボタン「アプリ切替」で ↑=⌘Tab、↓=⌘⇧Tab、長押しで連打されない
7. 帯の左配置

## 7. 実装順（plan で詳細化）

1. プロトコル: `mod` 定義・フィクスチャ・両側 Message 型
2. Mac: `hold` / `releaseHeld` / `press` の合成、`@` フォールバック、状態機械
3. Android 純粋ロジック: `ShortcutRailState`、`VolumeButtonMapper` モード、Settings
4. Android UI: `ShortcutRail`、エッジハンドルとオープン判定、安全弁
5. 設定画面、PadHint、README / manual-testing 追記
