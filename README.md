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
