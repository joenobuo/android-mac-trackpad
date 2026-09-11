# Android → Mac Studio 無線トラックパッド / キーボード 設計書

日付: 2026-09-12
状態: 承認済み（brainstorming 完了）

## 1. ゴール

- Android 端末の画面をトラックパッドとして使い、同一 LAN 上の Mac Studio (Apple Silicon, macOS 14+) のカーソルを操作する
- Android のシステム IME（フリック入力）で確定したテキストを Mac に注入する
- Android から Wake-on-LAN で Mac を起こし、ディスプレイスリープも解除する
- Android の物理ボリュームボタンでクリック（押下中 mouseDown、解放で mouseUp）

LAN 内利用のみ。TLS は使わない（README に明記）。

## 2. リポジトリ構成（monorepo）

```
android-mac-trackpad/
├── protocol/
│   ├── PROTOCOL.md              # メッセージ定義（唯一の正）
│   └── fixtures/*.json          # 両側のユニットテストで共有するサンプル
├── mac-companion/               # Swift Package
│   ├── Package.swift
│   ├── Sources/TrackpadCore/    # ライブラリ（swift test 対象）
│   ├── Sources/TrackpadCompanion/ # 実行ターゲット（SwiftUI メニューバー）
│   ├── Tests/TrackpadCoreTests/
│   └── scripts/bundle-app.sh    # .app 化 + Info.plist + ad-hoc 署名
├── android-app/                 # Gradle (Kotlin DSL)、単一モジュール app/
├── docs/
│   ├── manual-testing.md
│   └── superpowers/{specs,plans}/
└── README.md
```

### 2.1 mac-companion のプロジェクト形式（決定）

Swift Package + `.app` バンドル化スクリプト。Accessibility 権限 (TCC) はバンドル ID を持つ `.app` に紐づくため、`scripts/bundle-app.sh` が固定バンドル ID (`dev.eikichi.mactrackpad.companion`) の `Info.plist` を付けて ad-hoc 署名する。`LSUIElement=true`（Dock 非表示）。Xcode プロジェクトは作らない（必要なら `Package.swift` を Xcode で開く）。

## 3. プロトコル

トランスポート: WebSocket (TCP)。1 テキストフレーム = 1 JSON オブジェクト。`t` がメッセージタイプ。UDP は将来のストレッチ（計測後に判断）。

| 方向 | `t` | ペイロード | 説明 |
|---|---|---|---|
| A→M | `hello` | `{v:1, deviceId, name, token?}` | 接続直後に必ず送る。`token` 無しならペアリング要求 |
| M→A | `pairPin` | `{}` | Mac 画面に 6 桁 PIN を表示中。入力待ち |
| A→M | `pair` | `{pin}` | PIN 送信 |
| M→A | `paired` | `{token, macAddr, hostName}` | ペアリング成功。Android は永続化 |
| M→A | `ready` | `{hostName}` | 認証成功、操作受付開始 |
| M→A | `err` | `{code, msg}` | `badToken` / `badPin` / `pinExpired` / `busy` |
| A→M | `mv` | `{dx, dy}` | 相対移動（dp 単位の Float）。送信側で 8ms にコアレス |
| A→M | `btn` | `{b:"l"\|"r", s:"d"\|"u"}` | ボタン押下/解放（ボリュームキー・ダブルタップドラッグ用） |
| A→M | `click` | `{b:"l"\|"r", n:1\|2}` | クリック（n = クリック回数） |
| A→M | `scr` | `{dx, dy}` | スクロール量（慣性分も同じメッセージ） |
| A→M | `zoom` | `{s}` | 倍率差分（ストレッチ） |
| A→M | `txt` | `{s}` | Unicode 文字列注入 |
| A→M | `key` | `{k, mod:[...]}` | 特殊キー/文字キー + 修飾。`k`: `enter, backspace, delete, tab, esc, up, down, left, right, space` または 1 文字 (`a`, `c`, `v` …)。`mod`: `cmd, ctrl, opt, shift` |
| A→M | `wakeDisplay` | `{}` | ディスプレイスリープ解除 |
| 両方 | `ping` / `pong` | `{}` | 5 秒間隔、2 回連続欠落で切断扱い |

- Bonjour: サービス種別 `_mactrackpad._tcp`、TXT `v=1`, `id=<Mac の永続 UUID>`
- 認証トークン: 32 バイト乱数の hex。Mac は SHA-256 ハッシュのみ保存
- PIN: 6 桁乱数、生成から 5 分または 3 回失敗で失効。同時に 1 セッションのみペアリング可（他は `busy`）
- 感度は **Android 側のみ**の設定（dx, dy に掛けて送る）。Mac 側は加速カーブの ON/OFF のみ
- スクロール方向反転は Android 側設定

## 4. mac-companion

### 4.1 TrackpadCore（ライブラリ、ユニットテスト対象）

- `Message` — `Codable` enum。`protocol/fixtures` との往復テスト
- `PairingStore` — `~/Library/Application Support/MacTrackpadCompanion/devices.json` に `{deviceId, name, tokenHash, pairedAt}` を保存。PIN 生成/検証（期限・試行回数）、トークン検証。ファイル I/O はプロトコル注入でテスト
- `SessionStateMachine` — 接続ごとの状態 `awaitingHello → pairing → authenticated`（または `closed`）。純粋関数で遷移とレスポンスを返す
- `PointerMath` — 加速カーブ、サブピクセル残差の持ち越し（小さな dx を捨てない）
- `KeyMap` — `key.k` / `mod` → macOS 仮想キーコードと `CGEventFlags`
- `MacAddress` — `getifaddrs` (`AF_LINK`) から Ethernet MAC を取得。`en0` を優先、無ければ最初の有線 IF

### 4.2 TrackpadCompanion（実行ターゲット、手動テスト）

- `App` — SwiftUI `MenuBarExtra`。メニュー: 状態（待受中/接続中 端末名）、PIN 表示、ペアリング済み端末一覧と解除、加速カーブ ON/OFF、テキスト注入モード切替、ログイン時に起動 (`SMAppService.mainApp`)、終了
- `AccessibilityGate` — 起動時 `AXIsProcessTrustedWithOptions`。未許可ならシステム設定への導線ダイアログ
- `Server` (actor) — `NWListener` WebSocket + Bonjour 広告。接続ごとに `Session` (actor) を生成し `SessionStateMachine` を駆動。アプリ層 `ping`/`pong` で生存確認
- `EventInjector` (`@MainActor`) — `CGEvent` 注入。`btn` d/u を `leftMouseDown/Up` 等に対応。**ボタン押下中の `mv` は `leftMouseDragged`/`rightMouseDragged` として注入**。`scr` は `CGEvent(scrollWheelEvent2Source:)` のピクセル単位
- `TextInjector` — 2 モード（設定で切替）
  - **A. 入力ソース切替（デフォルト）**: `TISSelectInputSource` で ABC を選択 → 短い待ち → `CGEventKeyboardSetUnicodeString` でチャンク注入 → 元の入力ソースへ戻す
  - **B. クリップボード**: `NSPasteboard` の内容を退避 → 文字列を書込 → Cmd+V 注入 → 短い待ち後に復元
- `DisplayWaker` — `IOPMAssertionDeclareUserActivity` + ±1px のマウス移動

## 5. android-app

パッケージ `dev.eikichi.mactrackpad`。minSdk 26、targetSdk 最新安定版。Compose、Coroutines、OkHttp (WebSocket)、kotlinx.serialization、DataStore。

### 5.1 純粋ロジック（JVM ユニットテスト対象）

- `protocol/Message.kt` — `@Serializable` sealed class。`protocol/fixtures` 往復テスト
- `gesture/GestureInterpreter` — タッチ列 → `TrackpadAction` の純粋ステートマシン。`MotionEvent` は薄いアダプタで変換
  - 1 本指ドラッグ: Move
  - 1 本指タップ（200ms 以内・移動 10dp 以内）: 左クリック
  - 2 本指タップ: 右クリック
  - 2 本指ドラッグ: スクロール（重心の移動）。指を離した時の速度から減衰させて慣性 `scr` を数フレーム出す
  - ダブルタップ＋ドラッグ: `btn l d` → Move… → `btn l u`
  - ピンチ: Zoom（ストレッチ）
  - 外部フラグ `suppressTaps`（ボリュームボタン押下中）が真のときはタップ判定を行わず Move のみ
- `gesture/VolumeButtonMapper` —
  - `ACTION_DOWN` かつ `repeatCount == 0` のみ `btn d`。リピートは消費して無視
  - `ACTION_UP` で `btn u`
  - `onFocusLost()` で押下中ボタンがあれば `btn u` を発行してからパススルーに戻す
  - 割当（UP=左/DOWN=右）は設定で入替
- `wake/MagicPacket` — MAC 文字列 → 102 バイト、宛先 3 種（`255.255.255.255`、サブネットブロードキャスト、保存 IP）の列挙
- `text/CommitTracker` — `TextFieldValue` 履歴から確定差分を抽出（composition が null になった時点の追加分）
- `wake/WakeController` — 手順の純粋ロジック（ネットワーク操作はインターフェース注入）

### 5.2 Android 層

- `net/ConnectionManager` — `StateFlow<ConnectionState>`（Disconnected / Discovering / Connecting / Pairing / Connected）。指数バックオフ再接続 (1s→最大 10s)。`mv` は Channel で 8ms 単位に合算
- `net/Discovery` — `NsdManager` で検出。手動 IP:ポート入力も同じ経路
- `wake/WakeController` の実装 —
  1. マジックパケットを 3 宛先へ 3 回送信
  2. 保存 IP へ WebSocket 接続 + `hello` 認証を 1 秒間隔・最大 30 秒ポーリング
  3. 失敗が続く場合は Bonjour 検出で IP を更新して再試行（DHCP 変動対策）
  4. 接続できたら `wakeDisplay`
  5. 30 秒で失敗なら「起こせませんでした。有線接続と省電力設定を確認してください」
- `ui/TrackpadScreen` — 1 画面統合。大部分がトラックパッド、下部に折りたたみパネル（特殊キーツールバー、テキスト入力欄、送信モード切替）。IME 表示中もトラックパッド領域は残る。`KEEP_SCREEN_ON`、クリック時 `HapticFeedback`
  - 特殊キー: Enter, Backspace, Delete, Tab, Esc, 矢印 4 方向, Space, Cmd/Ctrl/Option/Shift（トグル、次のキーに付与）
  - テキスト送信: 「ライブ（確定ごと送信）」と「ためて送信ボタン」
- `ui/SettingsScreen` — 感度、スクロール反転、タップでクリック、ボリューム割当入替、テキスト送信モード、Mac 側注入モードは Mac 側で設定、ペアリング解除
- `ui/PairingScreen` — 検出一覧 / 手動 IP → PIN 入力
- `wake/WakeTileService` — クイック設定タイル「Macを起こす」（ウィジェットではなくタイルを採用）
- `MainActivity.dispatchKeyEvent` → `VolumeButtonMapper`。`onPause`/`onWindowFocusChanged(false)` で `onFocusLost()`

## 6. Wake-on-LAN の前提（README に明記）

- システム設定 → エネルギー → 「ネットワークアクセスによるスリープ解除」ON
- Mac Studio は有線 Ethernet 推奨（Wi-Fi WoL は不安定）
- Mac の IP を DHCP 予約などで固定推奨（Bonjour フォールバックはあるが確実性のため）
- Bonjour Sleep Proxy の有無で「見える/見えない」が変わるため、成功判定は WebSocket 認証完了で行う

## 7. テスト方針

- ユニット (TDD): §4.1 と §5.1 の全コンポーネント。プロトコル fixtures は両側で共有
- 手動: `docs/manual-testing.md` にフェーズ別チェックリスト。各フェーズ末にビルド→インストール→確認の手順を提示
- Mac 側ビルド: `swift build && swift test`、`scripts/bundle-app.sh` で `.app`
- Android: `./gradlew testDebugUnitTest installDebug`

## 8. フェーズ

1. 疎通: monorepo 初期化、protocol、Mac サーバ + Bonjour + PIN ペアリング + `mv`/`click`、Android 検出 + ペアリング + 1 本指移動 + タップ
2. ジェスチャ一式 + ボリュームクリック + ハプティクス
3. テキスト（IME 経由、ライブ/まとめ送信）+ 特殊キーツールバー + Mac 側 TextInjector 2 モード
4. WoL + ディスプレイ復帰 + クイック設定タイル
5. 設定画面の完成、再接続の堅牢化、ログイン項目、ペアリング管理 UI
6. ストレッチ: UDP、自前 12 キーフリック、ピンチズーム

## 9. リスクと逃げ道

| リスク | 対応 |
|---|---|
| 入力ソース切替直後の注入が欠ける | 実機で待ち時間調整。ダメならクリップボードモード |
| OEM のボリューム長押し機能に取られる | `onKeyLongPress` も消費。それでもダメなら設定で機能を無効化可能に |
| Apple Silicon の WoL が効かない | 有線・省電力設定を README 明記。タイムアウトを明示表示 |
| `NWListener` WebSocket の Ping/Pong 制御フレームの癖 | アプリ層 `ping`/`pong` で生存確認 |
| Swift 6 strict concurrency と CGEvent | `EventInjector` を `@MainActor` に固定、Server/Session は actor |
