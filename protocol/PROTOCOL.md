# Protocol v1

トランスポート: WebSocket (TCP)、ポート 47800。1 テキストフレーム = 1 JSON オブジェクト。`t` がタイプ。
Bonjour: `_mactrackpad._tcp`、TXT `v=1`, `id=<Mac の永続 UUID>`。

A = Android, M = Mac。

| 方向 | t | フィールド | 説明 |
|---|---|---|---|
| A→M | hello | v:int, deviceId:string, name:string, token?:string | 接続直後に送る。token 無しはペアリング要求 |
| M→A | pairPin | — | Mac 画面に PIN 表示中 |
| A→M | pair | pin:string | 6 桁 PIN |
| M→A | paired | token:string, macAddr:string, hostName:string | 永続化する |
| M→A | ready | hostName:string, udpSid?:string, bleId?:string | 認証済み。udpSid があれば UDP チャネル、bleId があれば BLE チャネルが使える |
| M→A | err | code:string, msg:string | badVersion / badToken / badPin / pinExpired / busy / protocol |
| A→M | mv | dx:number, dy:number | 相対移動 (dp) |
| A→M | btn | b:"l"\|"r", s:"d"\|"u" | 押下/解放 |
| A→M | click | b:"l"\|"r", n:int | クリック回数 n |
| A→M | scr | dx:number, dy:number | スクロール |
| A→M | zoom | s:number | 倍率差分 |
| A→M | txt | s:string | Unicode 文字列 |
| A→M | key | k:string, mod:string[] | k: enter,backspace,delete,tab,esc,up,down,left,right,space または 1 文字。mod: cmd,ctrl,opt,shift |
| A→M | mod | m:"cmd"\|"ctrl"\|"opt"\|"shift", s:"d"\|"u" | 修飾キーを押したまま (d) / 解放 (u)。以降の `key` に合成される。同じ状態への重複は無視。セッション close で Mac が全解放。WebSocket のみ |
| A→M | wakeDisplay | — | ディスプレイ復帰 |
| 両方 | ping / pong | — | 5 秒間隔、2 回欠落で切断 |

`err` の後、`badPin` 以外はサーバが接続を閉じる。

**互換性の注意（`mod`）**: 旧バージョンの Mac に新しい Android を組み合わせると、`mod` のデコード失敗は黙って無視されるため、Android 側は押しっぱなし表示になるのに Mac 側には何も適用されず、両方を更新するまで ⌘Tab などが効かない。逆に新しい Mac に旧バージョンの Android を組み合わせても動作に影響はないが、ANSI テーブルに無い文字（例: `@`）に修飾キーを伴う場合、テキスト注入へのフォールバックではなく現在のキーボードレイアウトに対して解決されるようになる。

## UDP チャネル（省略可、v1 互換拡張）

Mac は 47800/udp でも待ち受ける。`ready.udpSid` を受け取った Android は、同じ JSON オブジェクトに `sid: string` を加えたデータグラムを送れる。

| 方向 | t | 追加フィールド | 説明 |
|---|---|---|---|
| A→M | ping | sid | 疎通確認。Mac は送信元へ UDP で `{"t":"pong"}` を返す |
| A→M | mv | sid | カーソル相対移動。WebSocket の `mv` と同じ意味 |
| A→M | scr | sid | スクロール。WebSocket の `scr` と同じ意味 |

- `sid` が認証済みセッションのものでないデータグラムは黙って破棄する。`mv`/`scr`/`ping` 以外も破棄する
- UDP は到達保証が無いので Android は `mv` と `scr` を UDP で送る。以後 2 秒ごとに `ping` を送り、3 回連続で `pong` が無ければ WebSocket に戻し、5 秒ごとの `ping` で復活を検知する
- `udpSid` はセッション close で無効になる。再接続すると新しい `udpSid` が配られる
- `scr` over UDP は本バージョン以降の Mac が前提。古い Mac は `ping` に応答しつつ `scr` を破棄するため、片側だけ更新するとスクロールだけが無反応になる。両側を同時に更新すること

## BLE チャネル（省略可、v1 互換拡張）

Mac は起動中、BLE ペリフェラルとして次のサービスを常時アドバタイズする。ローカル名は `MT-<bleId>`（`bleId` は起動ごとのランダム 8 桁 hex で、`ready.bleId` と同じ値）。

| UUID | 役割 |
|---|---|
| `7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | サービス |
| `7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | inbox: Write Without Response。Android → Mac。中身は UDP チャネルと同じデータグラム（`sid` 付き `ping` / `mv` / `scr` の JSON、1 書き込み = 1 データグラム） |
| `7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | outbox: Notify。Mac → Android。`ping` への応答 `{"t":"pong"}` のみ |
| `7a4d0004-5f2e-4b0a-9c0d-3f1e2d3c4b5a` | ident: Read。Mac → Android。`bleId` の UTF-8 文字列。接続後にこれを読んで `ready.bleId` と照合する |

- Android は WebSocket 認証で `ready.bleId` を受け取ってから、サービス UUID でスキャンする（legacy と拡張広告の両方。macOS は拡張広告で出し、ローカル名を含めない）。広告にローカル名があれば `MT-<bleId>` と一致するものだけに繋ぎ、無ければ繋いでから `ident` を読んで照合し、違えば切って次を探す。ボンディングはしない
- 認証は UDP と同じ `sid`。`sid` が無効なデータグラムは黙って破棄する
- Android は接続後に MTU 247 を要求する。データグラムは 100 バイト未満なので分割しない
- ハートビートは UDP と同じ（2 秒ごとの `ping`、3 回無応答で Down）。段の切替は `docs/superpowers/specs/2026-09-15-transport-ladder-design.md` §4 のラダーに従う
