# android-mac-trackpad

Android 端末を Mac Studio の無線トラックパッド兼キーボードとして使うアプリ。

- `mac-companion/` — macOS メニューバー常駐アプリ（Swift Package）
- `android-app/` — Android アプリ（Kotlin / Jetpack Compose）
- `protocol/` — 両者が共有する WebSocket メッセージ定義と fixtures
- `docs/manual-testing.md` — 実機での手動テストチェックリスト

## ビルド

### Mac
```
cd mac-companion
swift test
scripts/bundle-app.sh          # build/MacTrackpadCompanion.app を生成
open build/MacTrackpadCompanion.app
```
初回起動時に「アクセシビリティ」権限を求めるダイアログが出る。システム設定 → プライバシーとセキュリティ → アクセシビリティで MacTrackpadCompanion を ON にして再起動する。

### Mac 側の署名（初回のみ）

ad-hoc 署名だと再ビルドのたびにアクセシビリティ権限が外れる。最初に一度だけ自己署名の証明書を作っておくと、以後は権限が残る（Apple Developer アカウント不要）。

```bash
cd mac-companion && scripts/make-signing-cert.sh      # ログインキーチェーンに "MacTrackpad Dev" を作成（パスワードダイアログが出ることがある）
scripts/bundle-app.sh                                 # "signing: MacTrackpad Dev" と出れば OK
tccutil reset Accessibility dev.eikichi.mactrackpad.companion   # 証明書を変えた直後の一度だけ
open build/MacTrackpadCompanion.app                   # 権限を付け直す。以後の再ビルドでは不要
```

初回の署名でキーチェーンのダイアログが出たら「常に許可」を選ぶ（「許可」だとビルドのたびに聞かれる）。

### Android
```
cd android-app
./gradlew :app:testDebugUnitTest
./gradlew :app:installDebug     # USB or adb over Wi-Fi で接続した実機に入る
```

## セキュリティ
LAN 内利用のみを想定。TLS は使わない。初回接続は Mac 画面の 6 桁 PIN で認証し、以後はトークン。

## テキスト注入モード（Mac 側メニュー「テキスト注入」）

- **入力ソース切替 (ABC)**（デフォルト）: 注入の直前にキーボード入力ソースを ABC に切り替え、Unicode 文字列としてキーイベントを送り、0.3 秒のアイドル後に元の入力ソースへ戻す。日本語 IME がオンでも化けない
- **クリップボード経由**: 文字列をクリップボードに入れて ⌘V を送り、直後に元の文字列を復元する。入力ソース切替で文字が欠けるアプリ向けの代替。画像などテキスト以外のクリップボード内容は復元されない

## ショートカット帯

トップバーの ⌘ ボタンを押すと、パッドの右端に ⌘ ⇧ ⌃ ⌥ / Tab @ Space Esc ← → の帯が出ます。修飾キーは長押しで「押したまま」になり（Mac 側で実際に押下状態）、もう一度長押しで離します。ボタンをもう一度押す、キーボードパネルの開閉、設定画面、アプリが背面に回る、切断、のいずれでも全て解放されます。修飾キーを押したままの間は ⌘ ボタンが強調表示されます。

`@` は Mac の現在のキーボードレイアウトで解決します。JIS 配列では ⌘@ が「次のウインドウを操作対象にする」になります。ABC/US 配列では ⇧2 扱いになるため効きません。

## ピンチズームと UDP について

- ピンチは macOS に公開のピンチ注入 API が無いため ⌘= / ⌘- のキー送信に変換している。ブラウザ・Preview・エディタなど ⌘= に反応するアプリで効く
- カーソル移動は Mac が 47800/udp でも待ち受け、接続時に UDP の疎通確認（ping/pong）が通れば UDP で送る。通らない環境（USB + adb reverse など）では自動で WebSocket に戻る。設定でオフにもできる。UDP は 2 秒ごとのハートビートで監視し、途切れたら自動で WebSocket に戻り、安定して復活したら（10〜15 秒後）UDP に戻る。ヘッダーのピルには今カーソルを運んでいる経路がアイコンで出る: ⚡（色付き）= UDP の高速経路、Bluetooth マーク = Bluetooth 経路（将来）、⚡（薄い灰色）= 通常の WebSocket 接続で運んでいる
- WebSocket に落ちている間は、送信キューが詰まっていれば `mv` / `scr` を溜めて合算し、空いた時点で 1 件だけ送る（16 ms 周期）。電波が悪いときにカーソルが「過去の動きを再生」しないための処置。Mac・Android の両側で Nagle を無効化している。Android 側は送信バッファも 4 KB に絞り、回線が詰まったことを数フレームで検知できるようにしている

## Bluetooth 経路（Wi-Fi が弱いときの予備）

- 設定の「Bluetooth を使う」を ON にすると、Mac と Bluetooth LE で直接つながり、Wi-Fi の UDP が使えない間はカーソル移動とスクロールを Bluetooth で運ぶ（ヘッダーに Bluetooth マーク）。キー入力やジェスチャは Wi-Fi のまま
- 初回 ON 時に Android の Bluetooth 権限を求める。Mac 側は初回起動時に Bluetooth の使用許可ダイアログが出る（システム設定 → プライバシーとセキュリティ → Bluetooth で後から ON にできる）
- Mac は起動中ずっと `MT-xxxxxxxx` という名前でアドバタイズする。ペアリング（ボンディング）はしない。認証は Wi-Fi 側で配られる sid で行う
- 待機中の電池消費はほぼ無い。Bluetooth で運んでいる間も画面の消費に比べて数 % 程度
- 順序: UDP → Bluetooth → WebSocket。上位が安定して復活したら（10〜15 秒後）上位に戻る

## Wake-on-LAN の前提
- システム設定 → エネルギー → 「ネットワークアクセスによるスリープ解除」を ON
- Mac Studio は有線 Ethernet を推奨（Wi-Fi 経由の WoL は Apple Silicon で不安定とされる）。ただし Wi-Fi のみの環境でも動作確認済み（2026-09-12、Mac Studio + 5GHz Wi-Fi: マジックパケットで DarkWake → 認証プローブ → wakeDisplay で FullWake、タップから約 4 秒）。スリープ突入自体に 1 分程度かかることがある
- Mac の IP はルータの DHCP 予約などで固定することを推奨
- 起こす操作はクイック設定タイル「Mac：スリープ復帰」から（アプリ内のボタンはトップバーが窮屈になったため一旦非表示。`TrackpadChrome.kt` の `SHOW_WAKE_BUTTON` で戻せる）。成功判定は WebSocket 認証完了で、最大 30 秒で諦める

## 進捗
- [x] Phase 1: Bonjour 検出 → PIN ペアリング → カーソル移動と左クリック
- [x] Phase 2: ジェスチャ一式 + ボリュームボタンクリック
- [x] Phase 3: キーボード（システム IME 経由 + 特殊キー）
- [x] Phase 4: Wake-on-LAN + ディスプレイ復帰
- [x] Phase 5: 設定画面、再接続の堅牢化、ログイン項目、安定署名
- [x] Phase 6: ピンチズーム、UDP 移動（自前フリックは見送り：システム IME で十分）
