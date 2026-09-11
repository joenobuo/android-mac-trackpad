# 手動テストチェックリスト

各フェーズ完了時に実機で確認する。Mac 側: `cd mac-companion && scripts/bundle-app.sh && open build/MacTrackpadCompanion.app`。Android 側: `cd android-app && ./gradlew :app:installDebug`。

## Phase 1: 疎通

- [ ] Mac アプリ初回起動でアクセシビリティ権限のダイアログが出る。許可して再起動するとダイアログが出ない
- [ ] `dns-sd -B _mactrackpad._tcp local.` に Mac が 1 件出る
- [ ] メニューバーに「待受中 (ポート 47800)」
- [ ] Android の検出一覧に Mac 名と IP が出る（Wi-Fi 同一セグメント）
- [ ] 「接続」→ Mac メニューに 6 桁 PIN が出る → Android で入力 → トラックパッド画面へ
- [ ] 間違った PIN を 1 回入れると「badPin: wrong pin」が出て再入力できる。3 回で切断される
- [ ] 1 本指でなぞるとカーソルが滑らかに動く（極端な遅延・飛びがない）
- [ ] タップで左クリックが入る（Finder のアイコン選択）。タップ時に軽い振動
- [ ] 画面端まで動かしてもカーソルが画面外に消えない
- [ ] アプリを再起動すると PIN なしで自動接続される
- [ ] Mac アプリを終了 → Android が「未接続（再接続中）」→ Mac アプリ起動で自動復帰
- [ ] Mac メニューで端末を「解除」→ Android が badToken で切断され、ペアリング画面に戻る
- [ ] 手動 IP 入力でも接続できる
- [ ] 操作中に Android の画面が消灯しない
- [ ] macOS 15 以降: 初回起動時に「ローカルネットワーク」の許可ダイアログが出た場合は許可する。許可しないと Bonjour で見つからない（システム設定 → プライバシーとセキュリティ → ローカルネットワーク で後から ON にできる）
