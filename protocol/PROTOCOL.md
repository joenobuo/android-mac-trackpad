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
| M→A | ready | hostName:string | 認証済み |
| M→A | err | code:string, msg:string | badVersion / badToken / badPin / pinExpired / busy / protocol |
| A→M | mv | dx:number, dy:number | 相対移動 (dp) |
| A→M | btn | b:"l"\|"r", s:"d"\|"u" | 押下/解放 |
| A→M | click | b:"l"\|"r", n:int | クリック回数 n |
| A→M | scr | dx:number, dy:number | スクロール |
| A→M | zoom | s:number | 倍率差分 |
| A→M | txt | s:string | Unicode 文字列 |
| A→M | key | k:string, mod:string[] | k: enter,backspace,delete,tab,esc,up,down,left,right,space または 1 文字。mod: cmd,ctrl,opt,shift |
| A→M | wakeDisplay | — | ディスプレイ復帰 |
| 両方 | ping / pong | — | 5 秒間隔、2 回欠落で切断 |

`err` の後、`badPin` 以外はサーバが接続を閉じる。
