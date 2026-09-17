# トランスポート・ラダー設計(UDP → BLE → WebSocket)

日付: 2026-09-15

## 1. 目的

Wi-Fi の電波が弱い環境でカーソル移動とスクロールが止まる・極端に遅くなる問題を解消する。
現状は UDP が死ぬと WebSocket (TCP) に落ちるが、TCP に落ちたときの遅延が大きく実用に耐えない。

対策は 2 本立て。

1. 遅延が少ない順に段(tier)を並べ、健康状態に応じて自動で降格・昇格する **トランスポート・ラダー** を導入し、Wi-Fi と独立した電波である **BLE** を UDP と WebSocket の間の段として追加する。
2. 最後の砦である **WebSocket (TCP) 経路の遅延を底上げ** する。

番外として、Wake-on-LAN まわりの文言とボタン表示を整理する。

## 2. スコープ

含む:
- Android 側 `TransportLadder`(段の一般化、降格/昇格の状態機械)
- BLE 段(Mac がペリフェラル、Android がセントラル、既存の UDP データグラムをそのまま載せる)
- 設定画面の「Bluetooth を使う」トグルと権限処理
- ヘッダーの現役段インジケータ(UDP / BT / WS)
- WebSocket 経路のバックプレッシャー、フラッシュ間隔、Nagle 無効化
- 「Macを起こす」の文言変更とトップバーのボタン非表示

含まない(将来の段として設計上の席だけ空ける):
- Android を Bluetooth HID マウスとして振る舞わせる段
- Android テザリング / Mac ホットスポットによる「自前 Wi-Fi」段
- Bluetooth Classic RFCOMM
- `mv` の WebSocket フレームをバイナリ化すること

## 3. 段の候補と採用理由

| 経路 | Mac 側で受けられるか | 遅延目安 | 採否 |
|---|---|---|---|
| UDP (Wi-Fi) | ○ 現状 | 数 ms | 採用(第 1 段) |
| BLE(Mac がペリフェラル、CoreBluetooth) | ○ | 15〜30 ms | 採用(第 2 段) |
| WebSocket (TCP) | ○ 現状 | 悪環境で数百 ms〜 | 採用(第 3 段、底上げする) |
| Bluetooth HID(Android がマウス) | ○ OS が直接受ける | 8〜15 ms | 将来。Companion の機能が使えず実装も別物 |
| Bluetooth Classic RFCOMM | △ IOBluetooth 依存 | 10〜20 ms | 不採用 |
| Wi-Fi Aware / Wi-Fi Direct | ✕ Mac 非対応 | | 不採用 |
| テザリング/ホットスポット | ○ だが手動切替 | 数 ms | 将来 |

## 4. トランスポート・ラダー(Android)

### 4.1 構造

- `net/TransportLadder`: `mv` / `scr` の送り先を決める。優先順は `Udp > Ble > WebSocket`。
- 各段は共通インターフェース `MoveTransport` を実装する。
  - `sendMv(dx, dy)` / `sendScr(dx, dy)` / `sendPing()` / `close()`
  - `onActiveChanged(active)` — 段が現役になった/外れたときに呼ばれる。BLE は接続優先度の切替に使う
  - 健康状態は段ごとの `TransportHealth`(`Healthy / Degraded / Down`)が持ち、`TransportLadder.report(tier, state, now)` で報告する
  - `start()` は BLE 側の `BleLink` にだけある(`ConnectionManager` が段ごとのライフサイクルを持つ)
- 既存の `UdpHealth` は段ごとに共通化した `TransportHealth`(ハートビート状態機械)として再利用し、UDP 段と BLE 段の両方で使う。
- WebSocket 段はセッションの本線(認証、キー入力、ジェスチャ)であり続ける。段の一つであると同時に常に存在する土台。WebSocket 自体が切れた場合は従来どおりの再接続処理(`ReconnectPolicy`)で、ラダーはリセットされる。

### 4.2 健康判定

- 各段は 2 秒周期の ping/pong ハートビートを持つ(現状の UDP と同じ)。
- `Down`: pong が連続 3 回欠けた(現状の UDP と同じ)。
- `Degraded`: pong の往復が連続 3 回 150 ms を超えた。
- `Healthy`: それ以外。

### 4.3 降格と昇格

- 現役の段が `Down` または `Degraded` になったら、即座に次に優先度が高い `Healthy` な段へ降格する。すべて非 Healthy なら WebSocket。
- 現役でない上位の段もハートビートを流し続ける(ウォームスタンバイ)。
- 昇格条件: 上位の段が連続 5 回(約 10 秒)`Healthy` を報告し、かつ直近の降格から 10 秒以上経過している。
- 明確化(ブランチ 2 実装時): 一度も降格していない段は最初の Healthy で即昇格する(接続直後 1 秒以内に UDP が付く現状の体験を維持するため)。上記の「連続 5 回 + 10 秒」は降格を経験した段にだけ課す。
- 明確化(ブランチ 2 最終レビュー): `Degraded` は品質の信号であって生死ではないので、落ち先が `WS` しか無い場合は降格しない(`Down` になるまで現役のまま)。BLE 段が Healthy なら `Degraded` でそちらへ降格する。
- 明確化(ブランチ 3 最終レビュー): 降格の落ち先は Healthy な下位段を優先し、無ければ Degraded な下位段、それも無ければ WS(待機中の BLE は LOW_POWER のため Degraded になりがちだが、TCP よりは速い)。昇格は Healthy のみ。
- 降格・昇格のたびに現役段を `StateFlow<ActiveTier>` で公開し、UI とログに出す。

### 4.4 UI

- ヘッダーの UDP インジケータを現役段の 3 値表示(`UDP` / `BT` / `WS`)に置き換える。

## 5. BLE 段

### 5.1 Mac 側 `BleServer`(`TrackpadCompanion/BleServer.swift`)

- `CBPeripheralManager` を使い、Companion 起動中は 1 つのサービスを常時アドバタイズする。
- 特性は 2 つ。
  - `inbox`(Write Without Response): Android → Mac。中身は既存の UDP データグラム(`mv` / `scr` / `ping`、sid 付き)をバイト列のまま載せる。
  - `outbox`(Notify): Mac → Android。`pong` を返す。
- デコードと注入は `TrackpadCore/UdpGate` を共用する。BLE 専用の解釈コードは作らない。`UdpGate` の入口を「バイト列 + 応答コールバック」の形に共通化する。
- BLE 接続が切れてもアドバタイズを続ける。
- `Info.plist` に `NSBluetoothAlwaysUsageDescription` を追加(`scripts/bundle-app.sh` で生成している場合はそこに追加)。

### 5.2 相手の特定

- Mac は起動時にランダムな短い ID(`bleId`)を生成し、アドバタイズのローカル名に含める。
- WebSocket の `ready` メッセージに `bleId` を追加する(`protocol/` の定義と fixtures を更新。省略可能フィールド)。
- Android は WebSocket 認証完了後に、その `bleId` を持つ端末だけをスキャンして接続する。
- 実機で判明: macOS は拡張広告(BLE 5)で出し、ローカル名を含めない。Android は拡張広告もスキャンし、名前が無い場合は接続後に `ident` キャラクタリスティック(`bleId`)で照合する。

### 5.3 認証

- BLE のボンディング(OS のペアリング画面)は使わない。
- データグラムに `udpSid` が含まれ、かつ現在のセッションの sid と一致しなければ Mac は捨てる(UDP と同じ)。
- sid は WebSocket 認証済みセッションでのみ配布される。BLE は LAN より届く範囲が広いため、sid は `UUID` 由来の乱数(hex 32 桁、実効約 122 bit)。確認済み(ブランチ 3)。BLE は暗号化もボンディングもしないので、電波が届く範囲の盗聴者は最初の `ping` から sid を得て `mv`/`scr` を注入できる。影響はカーソル移動とスクロールに限られる(`UdpGate` がそれ以外を捨てる)ことを承知の上での設計。

### 5.4 接続パラメータ

- 接続後に MTU 247 を要求する。
- 待機中は `CONNECTION_PRIORITY_LOW_POWER`。BLE が現役段になった瞬間に `CONNECTION_PRIORITY_HIGH`、現役でなくなったら `LOW_POWER` に戻す(`MoveTransport.onActiveChanged` 経由)。

### 5.5 ライフサイクル(Android `net/BleChannel`)

- WebSocket セッションが確立し、設定の「Bluetooth を使う」が ON で、権限があるときに開始する。
- WebSocket セッションが終わったら(切断ボタン、アプリ終了、再接続待ち)BLE も切る。
- BLE 接続が切れたら段を `Down` にし、設定が ON の間は 1s→10s の指数バックオフで再接続を試み続ける。
- BLE の pong が 3 回途切れて Down になったら、Android は BLE を切って再接続する(GATT の書き込み完了が来なくなるケースの回復)。

### 5.6 権限と設定

- 設定画面の「UDP を使う」の下に「Bluetooth を使う」トグルを追加。説明文は「ONにするとWi-Fiの電波が弱い時でもスムーズに操作できることがあります」。既定は OFF。
- ON にした時点で Android 12+ の `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` を要求する。拒否、Bluetooth が OFF、BLE 非対応のいずれかなら OFF に戻し、理由を表示する。
- `AndroidManifest.xml` に上記権限を追加(`BLUETOOTH_SCAN` は `neverForLocation`)。

### 5.7 バッテリー

- 待機(接続維持のみ): 約 0.05〜0.2 mA。1 日つなぎっぱなしでも 0.1% 未満。
- 現役中(7.5〜15 ms 間隔): 約 3〜8 mA。画面点灯中の操作(200〜400 mA)に比べ 2〜3%。
- WebSocket セッション終了時に BLE も切るため、未使用時の消費はない。

## 6. WebSocket (TCP) 段の底上げ

### 6.1 原因

`ConnectionManager` の flush ループは 8 ms ごとに `mv` を無条件で OkHttp の送信キューに積む。電波が悪いと TCP 再送で送信が詰まり、キューが無限に伸びる。回復後もキューに溜まった古い移動を順に吐き切るまで、カーソルが過去の動きを再生し続ける。

### 6.2 対策

- **バックプレッシャー**: flush 時に `WebSocket.queueSize()` を見て、未送信バイトが残っていれば送らず `coalescer` に溜め続ける。キューが空いた時点で合算した 1 件だけ送る。テストのため `queueSize` の取得は差し替え可能にする。
- **フラッシュ間隔**: WebSocket が現役段の間だけ 16 ms。UDP / BLE は 8 ms のまま。
- **Nagle 無効化(Mac)**: `Server.swift` の `NWListener` の TCP オプションに `noDelay = true`。Android 側も OkHttp の `socketFactory` で `tcpNoDelay = true` を明示する。Android 側は `sendBufferSize = 4096` も設定する(カーネル送信バッファが数秒分を抱えると `queueSize()` が詰まりを検知できないため。実機計測で判明)。

## 7. 番外: Wake-on-LAN まわり

- クイック設定タイルのラベルを「Macを起こす」から「Mac：スリープ復帰」に変更(`AndroidManifest.xml` の `android:label`、`WakeTileService.LABEL`)。
- トラックパッド画面トップバーの「起こす」ボタン(`ui/TrackpadChrome.kt`)は非表示にする。コードは残し、定数フラグで消す。
- `README.md` と `docs/manual-testing.md` の該当記述を合わせて直す。

## 8. テスト

- Android 単体テスト
  - `TransportLadder` の状態機械: 降格、昇格、ヒステリシス(降格後 10 秒は昇格しない)、`Degraded` 判定。仮想時間で検証。
  - `TransportHealth`: 既存の `UdpHealth` テストを移植し、`Degraded` のケースを追加。
  - WebSocket バックプレッシャー: キューが詰まっている間は合算され、空いた時点で 1 件だけ送られる。
  - `ConnectionManager` の BLE ライフサイクル(`FakeBleLink` + `debugReady`): ready 後の開始、初回 pong で採用、切断時のバックオフ再接続(1s→2s)、古いセッションのリンク拒否、pong 3 回欠けで降格+再接続、設定 OFF と切断でのクローズ
- Mac 単体テスト
  - `UdpGate` が BLE 由来のバイト列を UDP と同じく sid 検証して注入する。
  - `BleServer` は CoreBluetooth 依存を薄く保ち、テストはデコードとルーティングに限定。
- 手動テスト(`docs/manual-testing.md` に追記)
  1. Wi-Fi を切ってもカーソルが BT で動き続ける。ヘッダーが `BT` になる。
  2. Wi-Fi 復帰から 10 秒程度で `UDP` に戻る。
  3. 「Bluetooth を使う」OFF では従来どおり UDP ↔ WS のみ。
  4. 電波を荒らして WS に落ちたとき、カーソルが過去の動きを再生しない。
  5. トグル ON 時の権限要求と、拒否時に OFF に戻ること。
  6. クイック設定タイルの表示名が「Mac：スリープ復帰」、トップバーに「起こす」が無い。

## 9. 変更ファイル(主なもの)

- Android
  - `net/TransportLadder.kt`(新規)
  - `net/BleChannel.kt`(新規)
  - `net/UdpHealth.kt` → `net/TransportHealth.kt`
  - `net/ConnectionManager.kt`(送り先の判断をラダーに委譲、バックプレッシャー、フラッシュ間隔)
  - `settings/Settings.kt`、`ui/SettingsScreen.kt`、`ui/TrackpadChrome.kt`
  - `wake/WakeTileService.kt`、`AndroidManifest.xml`
- Mac
  - `TrackpadCompanion/BleServer.swift`(新規)
  - `TrackpadCompanion/Server.swift`(noDelay、`ready.bleId`)
  - `TrackpadCore/UdpGate.swift`(入口の共通化)
  - `Info.plist` / `scripts/bundle-app.sh`
- protocol: `ready.bleId` の追加と fixtures
- docs: `README.md`、`docs/manual-testing.md`

## 10. 進め方

3 ブランチに分けて順に出す。

1. **TCP 底上げ + 番外編**(§6, §7): 単独で効果があり小さい。
2. **`TransportLadder` への一般化**(§4): 段は UDP と WebSocket の 2 つのまま、挙動を変えずに構造だけ差し替える。
3. **BLE 段の追加**(§5)+ 設定 + 手動テスト。

## 11. リスクと逃げ道

- macOS の CoreBluetooth ペリフェラルが特定環境で不安定な場合: BLE 段は設定で OFF にでき、ラダーは UDP ↔ WS のみで従来どおり動く。
- BLE の Write Without Response が取りこぼす場合: `mv` は差分の合算なので多少の欠落は許容できる。`scr` も同様。
- `Degraded` の閾値(150 ms × 3 回)が環境に合わない場合: 定数として一箇所にまとめ、手動テストの結果で調整する。
