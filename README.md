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

### Android
```
cd android-app
./gradlew :app:testDebugUnitTest
./gradlew :app:installDebug     # USB or adb over Wi-Fi で接続した実機に入る
```

## セキュリティ
LAN 内利用のみを想定。TLS は使わない。初回接続は Mac 画面の 6 桁 PIN で認証し、以後はトークン。

## Wake-on-LAN の前提（Phase 4 で使用）
- システム設定 → エネルギー → 「ネットワークアクセスによるスリープ解除」を ON
- Mac Studio は有線 Ethernet で接続する（Wi-Fi 経由の WoL は Apple Silicon で不安定）
- Mac の IP はルータの DHCP 予約などで固定することを推奨

## 進捗
- [x] Phase 1: Bonjour 検出 → PIN ペアリング → カーソル移動と左クリック
- [x] Phase 2: ジェスチャ一式 + ボリュームボタンクリック
- [ ] Phase 3: キーボード（システム IME 経由 + 特殊キー）
- [ ] Phase 4: Wake-on-LAN + ディスプレイ復帰
- [ ] Phase 5: 設定画面、再接続の堅牢化、ログイン項目
- [ ] Phase 6: UDP、自前フリック、ピンチズーム
