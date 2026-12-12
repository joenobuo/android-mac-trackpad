# Protocol v1

トランスポート: WebSocket (TCP)、ポート 47800。1 テキストフレーム = 1 JSON オブジェクト。`t` がタイプ。
Bonjour: `_mactrackpad._tcp`、TXT `v=1`, `id=<Mac の永続 UUID>`。

A = Android, M = Mac。

| 方向 | t | フィールド | 説明 |
|---|---|---|---|
| A→M | hello | v:int, deviceId:string, name:string, token?:string, probe?:bool | 接続直後に送る。token 無しはペアリング要求 |
| M→A | pairPin | — | Mac 画面に PIN 表示中 |
| A→M | pair | pin:string | 6 桁 PIN |
| M→A | paired | token:string, macAddr:string, hostName:string, udpSid?:string, bleId?:string, ordered?:bool, packed?:bool | 初回認証成功。永続化するのは token・macAddr・hostName |
| M→A | ready | hostName:string, udpSid?:string, bleId?:string, ordered?:bool, packed?:bool | 認証済み。udpSid があれば UDP チャネル、bleId があれば BLE チャネルが使える |
| M→A | err | code:string, msg:string | badVersion / badToken / badPin / pinExpired / busy / protocol |
| A→M | motion | epoch:int, seq:int, x:number, y:number, ms?:int, b?:string, s?:string, n?:int | 順序付き移動。ボタン付きは WebSocket 専用 |
| A→M | mv | dx:number, dy:number | 相対移動 (dp) |
| A→M | btn | b:"l"\|"r", s:"d"\|"u" | 押下/解放 |
| A→M | click | b:"l"\|"r", n:int | クリック回数 n |
| A→M | scr | dx:number, dy:number | スクロール |
| A→M | zoom | s:number | 倍率差分 |
| A→M | txt | s:string | Unicode 文字列 |
| A→M | key | k:string, mod:string[] | k: enter,backspace,delete,tab,esc,up,down,left,right,space または 1 文字。mod: cmd,ctrl,opt,shift |
| A→M | mod | m:"cmd"\|"ctrl"\|"opt"\|"shift", s:"d"\|"u" | 修飾キーを押したまま (d) / 解放 (u)。以降の `key` に合成される。同じ状態への重複は無視。セッション close で Mac がその接続の保持分を解放。WebSocket のみ |
| A→M | wakeDisplay | — | ディスプレイ復帰 |
| 両方 | ping / pong | — | 5 秒間隔、2 回欠落で切断 |

`err` の後、`badPin` 以外はサーバが接続を閉じる。

**互換性の注意（`mod`）**: 旧バージョンの Mac に新しい Android を組み合わせると、`mod` のデコード失敗は黙って無視されるため、Android 側は押しっぱなし表示になるのに Mac 側には何も適用されず、両方を更新するまで ⌘Tab などが効かない。逆に新しい Mac に旧バージョンの Android を組み合わせても動作に影響はないが、ANSI テーブルに無い文字（例: `@`）に修飾キーを伴う場合、テキスト注入へのフォールバックではなく現在のキーボードレイアウトに対して解決されるようになる。

## 初回認証と操作順序

- 初回の `paired` と再接続の `ready` は同じ経路情報を渡す。認証成功につきどちらか 1 件だけを送る。端末は毎回、新しいセッションとして初期化する。
- `ordered: true` を受けた Android は `mv` / `btn` / `click` を `motion` に置き換える。未対応の Mac には、未送信の移動をボタン直前に WebSocket で送る。旧 Android の従来形式も受け付ける。
- 接続ごとに `epoch` は 0 開始。各区間の `seq` は 1 から増え、`x` と `y` は区間内の累積移動量（dp、Mac の加速処理前）。経路が変わっても維持する。移動のみのときはボタン関連フィールドを省略する。
- ボタンイベントは必ず WebSocket で送る。押下・解放は `b` と `s`、クリックは `b` と `n` を指定し、同じフレームに未送信分も含めた区間の最終累積値を載せる。その後 `epoch` を 1 増やし、累積値と連番をリセットする。
- Mac は古い区間や重複・逆順の連番を無視し、受信済み累積値との差分だけ移動してからボタンを処理する。次の区間の移動が先着したら最新の 1 件だけ保留する。BLE の送信待ちも最新の累積値で置換する。

- `ms` は移動の最終サンプルを取得した端末の uptime（ミリ秒）。Mac は同一区間の差分のみを加速計算に使う。省略時や長い休止後は従来の 8 ms 相当とする。

## スリープ復帰

操作中は同じ WebSocket に `wakeDisplay` と `ping` を順に送り、対応する `pong` を最大 1.5 秒待つ。未接続または応答がなければ WoL とトークン付きの `hello(probe=true)` を使う。確認専用接続は `ready` に高速経路情報を含めず、通常の接続表示や保持中の入力を変更しない。認証後に受け付ける操作は `wakeDisplay` のみ。

## UDP チャネル（省略可、v1 互換拡張）

Mac は 47800/udp でも待ち受ける。`paired.udpSid` または `ready.udpSid` を受け取った Android は、同じ JSON オブジェクトに `sid: string` を加えたデータグラムを送れる。

| 方向 | t | 追加フィールド | 説明 |
|---|---|---|---|
| A→M | ping | sid | 疎通確認。Mac は送信元へ UDP で `{"t":"pong"}` を返す |
| A→M | motion | sid | ボタンなしの順序付き移動 |
| A→M | mv | sid | カーソル相対移動。WebSocket の `mv` と同じ意味 |
| A→M | scr | sid | スクロール。WebSocket の `scr` と同じ意味 |

- `sid` が認証済みセッションのものでないデータグラムは黙って破棄する。ボタン付きの `motion` や表にない操作も破棄する
- UDP は到達保証が無いので Android は移動とスクロールを UDP で送る。以後 2 秒ごとに `ping` を送り、3 回連続で `pong` が無ければ BLE または WebSocket に切り替え、5 秒ごとの `ping` で復活を検知する
- `udpSid` はセッション close で無効になる。再接続すると新しい `udpSid` が配られる
- `scr` over UDP は本バージョン以降の Mac が前提。古い Mac は `ping` に応答しつつ `scr` を破棄するため、片側だけ更新するとスクロールだけが無反応になる。両側を同時に更新すること

### 固定長データグラム

`ordered` と `packed` がともに true で、`udpSid` が小文字の 32 桁 hex の場合に UDP と BLE で使える。未対応時は JSON を使う。ping、pong と WebSocket は常に JSON。整数・浮動小数点数はすべてビッグエンディアン。

| 種別 | 先頭 4 バイト（hex） | 続くフィールド（順番どおり） | 合計 |
|---|---|---|---|
| 移動 | 4d 54 01 01 | sid 16 バイト、epoch・seq・ms 各 Int64、x・y 各 Float64 | 60 バイト |
| スクロール | 4d 54 01 02 | sid 16 バイト、dx・dy 各 Float32 | 28 バイト |

- sid は hex をバイト列に戻した値。ms の 0 は省略を表す。不正な長さ・種別・sid・非有限値を破棄する。共有サンプルは `fixtures/packed_*.hex`。
- UDP と BLE を併用する場合、UDP へ送ったボタンなしの移動の一部を同じ epoch・seq のまま BLE へも送る（約 12 ms ごとに最新 1 件）。Mac は両経路で同じ受信状態を共有する。差分のスクロールは主経路だけで送る。

## BLE チャネル（省略可、v1 互換拡張）

Mac は起動中、BLE ペリフェラルとして次のサービスを常時アドバタイズする。ローカル名は `MT-<bleId>`（`bleId` は起動ごとのランダム 8 桁 hex で、`paired.bleId` または `ready.bleId` と同じ値）。

| UUID | 役割 |
|---|---|
| `7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | サービス |
| `7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | inbox: Write Without Response。Android → Mac。中身は UDP チャネルと同じデータグラム（`sid` 付き `ping` / `mv` / ボタンなしの `motion` / `scr` の JSON または上記の固定長形式、1 書き込み = 1 データグラム） |
| `7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | outbox: Notify。Mac → Android。`ping` への応答 `{"t":"pong"}` のみ |
| `7a4d0004-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | ident: Read。Mac → Android。`bleId` の UTF-8 文字列。接続後にこれを読んで `paired.bleId` または `ready.bleId` と照合する |

- Android は WebSocket 認証で `paired.bleId` または `ready.bleId` を受け取ってから、サービス UUID でスキャンする（legacy と拡張広告の両方。macOS は拡張広告で出し、ローカル名を含めない）。広告にローカル名があれば `MT-<bleId>` と一致するものだけに繋ぎ、無ければ繋いでから `ident` を読んで照合し、違えば切って次を探す。ボンディングはしない
- 認証は UDP と同じ `sid`。`sid` が無効なデータグラムは黙って破棄する
- Android は接続後に MTU 247 を要求する。1 データグラムは分割せず、実際の MTU − 3 バイトに収まらなければ接続を再試行する
- スキャン開始から通知購読まで最大 20 秒、購読から最初の pong まで最大 6 秒。失敗時は 1・2・4・8・10 秒の間隔で再試行する。設定 OFF とセッション終了で試行と再試行待ちを取り消す。
- 疎通確認後のハートビートは UDP と同じ（2 秒ごとの `ping`、3 回無応答で Down）。段の切替は `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §4 のラダーに従う
