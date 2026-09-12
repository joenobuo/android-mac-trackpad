# Phase 5: 設定画面・再接続の堅牢化・ログイン項目・安定署名 実装計画

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Android に設定画面（感度・スクロール反転・タップでクリック・ボリューム割当入替・テキスト送信モード・ペアリング情報と解除）を追加して永続化し、接続の切断からの復帰をネットワーク変化・フォアグラウンド復帰・IP 変動に強くする。Mac は再ビルドでアクセシビリティ権限が外れない署名にし、ログイン時起動を選べるようにする。

**Architecture:** Android 側は純粋ロジックを `ReconnectPolicy`（失敗回数からバックオフ遅延と「Bonjour で再解決するか」を決める）と `GestureInterpreter.tapToClick` に閉じ、`SettingsRepository`（DataStore）で設定を `Flow<Settings>` として供給する。`ConnectionManager` は `ReconnectPolicy` と注入された `resolveHost` を使って IP 変動に追従し、`kick()` でネットワーク復帰・フォアグラウンド復帰時に即再接続する。Bonjour 再解決は Phase 4 の `AndroidWakeOps.discoverHost` を `net/HostResolver` に切り出して両者で共有する。UI は `SettingsScreen` を追加し `MainActivity` が `showSettings` で画面を切り替える（ナビゲーションライブラリは入れない）。Mac 側は `bundle-app.sh` が自己署名の Code Signing 証明書 `MacTrackpad Dev` があればそれで署名（TCC は証明書に紐づくため cdhash が変わっても権限が残る）、無ければ従来の ad-hoc。メニューに `SMAppService.mainApp` のログイン項目トグルを追加する。

**Tech Stack:** Kotlin 2.3 / Compose material3 / DataStore Preferences / Coroutines / OkHttp（Android）。Swift 6 / ServiceManagement `SMAppService`（macOS 13+）/ `codesign` + `security`（Mac）。プロトコル変更なし。

**Spec:** `docs/superpowers/specs/2026-09-12-android-mac-trackpad-design.md`（§3 「感度は Android 側のみ」「スクロール方向反転は Android 側設定」、§4.2 App「ログイン時に起動 (`SMAppService.mainApp`)」、§5.2 `net/ConnectionManager` 指数バックオフ、`ui/SettingsScreen`、§8 Phase 5、§9 リスク）。署名は memory `adhoc-tcc-accessibility` の「Phase 5 で安定署名にする」方針。

## Global Constraints

- ブランチは `main` から切る（SDD スキルが worktree/branch を用意）。マージ先は `main`。
- プロトコル変更なし。`Message` 型は変更しない。
- 既存の公開シグネチャは壊さない。`TrackpadScreen` / `KeyboardPanel` は引数を末尾にデフォルト付きで追加、または既存引数の意味を変えずに追加する。`GestureInterpreter(tapTimeoutMs, tapSlopPx, doubleTapWindowMs)` のコンストラクタは維持し、`tapToClick` は `var`（デフォルト `true`）として追加。
- 設定のキーとデフォルト（DataStore 名 `settings`）：`sensitivity: Float = 1.0`（範囲 0.5〜3.0）、`scrollInvert: Boolean = false`、`tapToClick: Boolean = true`、`volumeSwap: Boolean = false`（true で UP=右 / DOWN=左）、`textSendMode: String = "LIVE"`（`"LIVE"` / `"BATCH"`）。
- 感度は `mv` と `scr` の両方に掛ける（現状どおり `sensitivity / density`）。スクロール反転は `Scr` と慣性 `Fling` の両方に符号反転。
- `tapToClick=false` のとき 1 本指タップの左クリックと 2 本指タップの右クリックを**両方**出さない。ダブルタップ＋ドラッグ（ドラッグロック）はそのまま使える（`lastTapUpTime` は更新する）。
- 再接続ポリシー：バックオフは 1s → 2s → 4s → 8s → 上限 10s（既存と同じ）。**5 回連続失敗ごと**に Bonjour で `hostName` を再解決し、IP が変わっていれば `PairingRepository.updateHost` して新 IP へ、バックオフを 1s に戻す。`kick()`（ネットワーク復帰・`onStart`）は保留中の再接続待ちを打ち切って即座に再接続し、バックオフを 1s に戻す。成功時は失敗回数とバックオフをリセット。`badToken` / `badVersion` / `protocol` 後は再接続しない（既存どおり）。
- ネットワーク監視は `ConnectivityManager.registerDefaultNetworkCallback`。`onAvailable` と `onLost` の両方で `kick()`（`onLost` 時は現在のソケットを閉じて即再試行に入る）。
- Mac の署名：`scripts/make-signing-cert.sh` が `MacTrackpad Dev` という自己署名 Code Signing 証明書をログインキーチェーンに作る。`bundle-app.sh` は `security find-identity -v -p codesigning` にその名前があればそれで署名、無ければ `--sign -`（従来）。証明書作成後に一度だけ `tccutil reset Accessibility dev.eikichi.mactrackpad.companion` → 再許可。以後の再ビルドで権限が残ることを実機で確認する。
- ログイン項目は `SMAppService.mainApp.register()` / `unregister()`。トグルの初期値は `SMAppService.mainApp.status == .enabled`。
- Swift/Kotlin ともテスト出力は pristine（警告なし）。
- ビルド/テスト：Mac `cd mac-companion && swift build && swift test`、Android `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest`。実機は `./gradlew :app:installDebug`、Mac は `scripts/bundle-app.sh`。
- コミットメッセージ末尾に付ける：
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JfyZCAejPeSyMX3NTzfJTU
  ```
- **実機テスト時の注意（既知）**：ad-hoc 署名のうちは再ビルドのたびに `tccutil reset Accessibility dev.eikichi.mactrackpad.companion` → `kill -9` で確実に終了 → `open` → PID が変わったことを確認 → 権限付け直し。Phase 5 の署名タスク完了後はこの手順が不要になるはず。

## File Structure（Phase 5 で触るもの）

```
mac-companion/scripts/make-signing-cert.sh          （新規: 自己署名 Code Signing 証明書の作成）
mac-companion/scripts/bundle-app.sh                 （拡張: 証明書があればそれで署名）
mac-companion/Sources/TrackpadCompanion/LoginItem.swift   （新規: SMAppService ラッパ）
mac-companion/Sources/TrackpadCompanion/AppState.swift    （拡張: launchAtLogin）
mac-companion/Sources/TrackpadCompanion/CompanionApp.swift（拡張: トグル）

android-app/app/src/main/java/dev/eikichi/mactrackpad/
  gesture/GestureInterpreter.kt         （拡張: tapToClick）
  net/ReconnectPolicy.kt                （新規: 純粋）
  net/HostResolver.kt                   （新規: Bonjour で hostName → IPv4。AndroidWakeOps から抽出）
  net/NetworkMonitor.kt                 （新規: デフォルトネットワーク監視 → kick）
  net/ConnectionManager.kt              （拡張: policy / resolveHost / kick）
  settings/Settings.kt                  （新規: data class + SettingsRepository）
  wake/AndroidWakeOps.kt                （変更: discoverHost が HostResolver を使う）
  ui/SettingsScreen.kt                  （新規）
  ui/TrackpadScreen.kt                  （拡張: 設定ボタン、scrollInvert、tapToClick、textSendMode を渡す）
  ui/KeyboardPanel.kt                   （拡張: mode を外から受け取る）
  AppViewModel.kt                       （拡張: settings、volumeSwap 反映、NetworkMonitor）
  MainActivity.kt                       （拡張: showSettings、設定値の配線、kick）
android-app/app/src/test/java/dev/eikichi/mactrackpad/
  gesture/GestureInterpreterTest.kt     （拡張: tapToClick 2 本）
  net/ReconnectPolicyTest.kt            （新規）
docs/manual-testing.md                  （Phase 5 チェックリスト）
README.md                               （進捗、署名手順）
```

---

### Task 1: 安定署名（Mac、スクリプト）

**Files:**
- Create: `mac-companion/scripts/make-signing-cert.sh`
- Modify: `mac-companion/scripts/bundle-app.sh`
- Modify: `README.md`（「Mac 側ビルド」の説明に署名手順を追加）

**Interfaces:**
- Produces: キーチェーン上の identity `MacTrackpad Dev`。`bundle-app.sh` は環境変数 `SIGN_IDENTITY`（デフォルト `MacTrackpad Dev`）を使い、見つからなければ ad-hoc にフォールバックして `signing: ad-hoc` / `signing: <identity>` を表示する。

- [ ] **Step 1: `make-signing-cert.sh` を作成**

```bash
#!/bin/bash
# Creates a self-signed Code Signing certificate "MacTrackpad Dev" in the login keychain so that
# rebuilds of MacTrackpadCompanion keep their TCC (Accessibility) grant: TCC keys the grant on the
# app's designated requirement (identifier + signing certificate), not on the binary's cdhash.
# Idempotent: exits 0 if the identity already exists. No Apple Developer account needed.
set -euo pipefail
NAME="${1:-MacTrackpad Dev}"
if security find-identity -v -p codesigning 2>/dev/null | grep -q "\"$NAME\""; then
  echo "identity '$NAME' already exists"; exit 0
fi
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
cat > "$TMP/ext.cnf" <<EOF
[req]
distinguished_name = dn
x509_extensions = ext
prompt = no
[dn]
CN = $NAME
[ext]
keyUsage = critical, digitalSignature
extendedKeyUsage = critical, codeSigning
basicConstraints = critical, CA:false
subjectKeyIdentifier = hash
EOF
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -config "$TMP/ext.cnf" \
  -keyout "$TMP/key.pem" -out "$TMP/cert.pem" >/dev/null 2>&1
openssl pkcs12 -export -inkey "$TMP/key.pem" -in "$TMP/cert.pem" -out "$TMP/id.p12" -passout pass:x -name "$NAME"
KEYCHAIN="$HOME/Library/Keychains/login.keychain-db"
security import "$TMP/id.p12" -k "$KEYCHAIN" -P x -T /usr/bin/codesign -T /usr/bin/security >/dev/null
# Trust the cert for code signing (user trust store; a password dialog may appear once).
security add-trusted-cert -r trustRoot -p codeSign -k "$KEYCHAIN" "$TMP/cert.pem"
# Let codesign use the key without a prompt per build.
security set-key-partition-list -S apple-tool:,apple: -s -k "" "$KEYCHAIN" >/dev/null 2>&1 || true
security find-identity -v -p codesigning | grep "$NAME" && echo "created identity '$NAME'"
```

`chmod +x` を忘れない。

- [ ] **Step 2: `bundle-app.sh` の署名行を置き換える**

```bash
SIGN_IDENTITY="${SIGN_IDENTITY:-MacTrackpad Dev}"
if security find-identity -v -p codesigning 2>/dev/null | grep -q "\"$SIGN_IDENTITY\""; then
  codesign --force --sign "$SIGN_IDENTITY" --identifier dev.eikichi.mactrackpad.companion --timestamp=none "$APP"
  echo "signing: $SIGN_IDENTITY"
else
  codesign --force --sign - --identifier dev.eikichi.mactrackpad.companion "$APP"
  echo "signing: ad-hoc (run scripts/make-signing-cert.sh to keep the Accessibility grant across rebuilds)"
fi
```

- [ ] **Step 3: README に手順を追記**（「Mac 側ビルド」の説明の近く、無ければ「## ビルド」節を作る）

```markdown
### Mac 側の署名（初回のみ）

ad-hoc 署名だと再ビルドのたびにアクセシビリティ権限が外れる。最初に一度だけ自己署名の証明書を作っておくと、以後は権限が残る（Apple Developer アカウント不要）。

```bash
cd mac-companion && scripts/make-signing-cert.sh      # ログインキーチェーンに "MacTrackpad Dev" を作成（パスワードダイアログが出ることがある）
scripts/bundle-app.sh                                 # "signing: MacTrackpad Dev" と出れば OK
tccutil reset Accessibility dev.eikichi.mactrackpad.companion   # 証明書を変えた直後の一度だけ
open build/MacTrackpadCompanion.app                   # 権限を付け直す。以後の再ビルドでは不要
```
```

- [ ] **Step 4: 動作確認（ビルドのみ。証明書作成は実機テスト Task 7 で人間が行う）**

Run: `cd mac-companion && bash -n scripts/make-signing-cert.sh && scripts/bundle-app.sh 2>&1 | tail -2`
Expected: 構文 OK、`signing: ad-hoc (...)`（この時点では証明書が無いため）、`built build/MacTrackpadCompanion.app`

- [ ] **Step 5: コミット**

```bash
git add mac-companion/scripts/make-signing-cert.sh mac-companion/scripts/bundle-app.sh README.md
git commit -m "build(mac): sign with a self-signed 'MacTrackpad Dev' identity when present so TCC grants survive rebuilds"
```

---

### Task 2: ログイン時に起動（Mac）

**Files:**
- Create: `mac-companion/Sources/TrackpadCompanion/LoginItem.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/AppState.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/CompanionApp.swift`

**Interfaces:**
- Produces:
  ```swift
  enum LoginItem {
      @MainActor static var isEnabled: Bool { get }           // SMAppService.mainApp.status == .enabled
      @MainActor static func set(_ on: Bool) throws           // register / unregister
  }
  ```
  `AppState`: `@Published var launchAtLogin: Bool`（初期値 `LoginItem.isEnabled`）と `@Published var loginItemError: String?`。`didSet` で `LoginItem.set` を試み、失敗したら値を戻して `loginItemError` にメッセージ。
  メニュー：`Toggle("ログイン時に起動", isOn: $state.launchAtLogin)`、エラーがあればその下に赤字 `Text`。

- [ ] **Step 1: `LoginItem.swift`**

```swift
import ServiceManagement

/// Login-item registration via SMAppService (macOS 13+). The app must run from a bundle.
enum LoginItem {
    @MainActor
    static var isEnabled: Bool { SMAppService.mainApp.status == .enabled }

    @MainActor
    static func set(_ on: Bool) throws {
        if on { try SMAppService.mainApp.register() } else { try SMAppService.mainApp.unregister() }
    }
}
```

- [ ] **Step 2: `AppState.swift` に追加**（`textInjectionMode` の直後）

```swift
    @Published var launchAtLogin: Bool = LoginItem.isEnabled {
        didSet {
            guard launchAtLogin != oldValue else { return }
            do { try LoginItem.set(launchAtLogin); loginItemError = nil }
            catch {
                loginItemError = "ログイン項目の変更に失敗: \(error.localizedDescription)"
                launchAtLogin = oldValue
            }
        }
    }
    @Published var loginItemError: String?
```

- [ ] **Step 3: `CompanionApp.swift` のメニューに追加**（テキスト注入 Picker の直後）

```swift
        Toggle("ログイン時に起動", isOn: $state.launchAtLogin)
        if let e = state.loginItemError { Text(e).font(.caption).foregroundStyle(.red) }
```

- [ ] **Step 4: ビルドとテスト**

Run: `cd mac-companion && swift build 2>&1 | grep -ciE "warning|error"; swift test 2>&1 | grep -E "Executed [0-9]+ tests" | tail -1`
Expected: `0` と `Executed 38 tests, with 0 failures`

- [ ] **Step 5: コミット**

```bash
git add mac-companion/Sources/TrackpadCompanion/LoginItem.swift mac-companion/Sources/TrackpadCompanion/AppState.swift mac-companion/Sources/TrackpadCompanion/CompanionApp.swift
git commit -m "feat(mac): launch-at-login toggle via SMAppService"
```

---

### Task 3: `GestureInterpreter.tapToClick` と `ReconnectPolicy`（Android、純粋）

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt`
- Modify: `android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt`
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ReconnectPolicy.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/net/ReconnectPolicyTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  // GestureInterpreter
  /** When false, quick taps emit no Click (left or right). Drag lock keeps working. */
  var tapToClick: Boolean = true

  // ReconnectPolicy
  data class ReconnectDecision(val delayMs: Long, val rediscover: Boolean)
  class ReconnectPolicy(
      private val initialMs: Long = 1_000,
      private val maxMs: Long = 10_000,
      private val rediscoverEvery: Int = 5,
  ) {
      val failures: Int
      /** 失敗を 1 回記録し、次の試行までの遅延と「今回 Bonjour 再解決するか」を返す。 */
      fun onFailure(): ReconnectDecision
      /** 接続成功。失敗回数とバックオフをリセット。 */
      fun onSuccess()
      /** kick() / 新ホスト判明時：バックオフをリセット（失敗回数は保持）。 */
      fun resetBackoff()
  }
  ```
- 仕様：`onFailure()` の遅延は 1 回目 1000、2 回目 2000、3 回目 4000、4 回目 8000、5 回目以降 10000（`min(prev*2, max)`）。`rediscover` は `failures % rediscoverEvery == 0` のとき true。`resetBackoff()` 後の次の `onFailure()` は 1000 から。

- [ ] **Step 1: 失敗するテストを書く**

`GestureInterpreterTest.kt` に追記：

```kotlin
    @Test
    fun tapToClickOffSuppressesLeftClick() {
        val g = gi().apply { tapToClick = false }
        g.onDown(0, 100f, 100f, 0)
        assertEquals(emptyList<TrackpadAction>(), g.onUp(0, 101f, 100f, 50))
    }

    @Test
    fun tapToClickOffSuppressesRightClickButKeepsDragLock() {
        val g = giDrag().apply { tapToClick = false }
        g.onDown(0, 100f, 100f, 0)
        g.onDown(1, 140f, 100f, 10)
        g.onUp(0, 100f, 100f, 60)
        assertEquals(emptyList<TrackpadAction>(), g.onUp(1, 140f, 100f, 70).filterIsInstance<TrackpadAction.Click>())
        // double tap + drag still starts a drag
        g.onDown(0, 100f, 100f, 200)
        g.onUp(0, 100f, 100f, 250)
        g.onDown(0, 100f, 100f, 300)
        val a = g.onMove(0, 130f, 100f, 350)
        assertTrue(a.any { it is TrackpadAction.ButtonDown })
    }
```

`assertTrue` の import が無ければ追加。

`ReconnectPolicyTest.kt`：

```kotlin
package dev.eikichi.mactrackpad.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPolicyTest {
    @Test
    fun backoffDoublesAndCaps() {
        val p = ReconnectPolicy()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 10000L, 10000L), List(6) { p.onFailure().delayMs })
    }

    @Test
    fun rediscoverEveryFifthFailure() {
        val p = ReconnectPolicy()
        val flags = List(10) { p.onFailure().rediscover }
        assertEquals(listOf(false, false, false, false, true, false, false, false, false, true), flags)
    }

    @Test
    fun successResetsEverything() {
        val p = ReconnectPolicy()
        repeat(4) { p.onFailure() }
        p.onSuccess()
        assertEquals(0, p.failures)
        val d = p.onFailure()
        assertEquals(1000L, d.delayMs)
        assertFalse(d.rediscover)
    }

    @Test
    fun resetBackoffKeepsFailureCount() {
        val p = ReconnectPolicy()
        repeat(4) { p.onFailure() }
        p.resetBackoff()
        val d = p.onFailure()
        assertEquals(1000L, d.delayMs)
        assertTrue(d.rediscover)          // 5th failure still triggers rediscovery
        assertEquals(5, p.failures)
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.gesture.GestureInterpreterTest' --tests 'dev.eikichi.mactrackpad.net.ReconnectPolicyTest' 2>&1 | tail -20`
Expected: コンパイルエラー

- [ ] **Step 3: 実装**

`GestureInterpreter.kt`：`suppressTaps` の直後にフィールドを追加し、2 箇所の Click 発行条件を変える。

```kotlin
    /** Setting (Magic Trackpad "Tap to click"). When false, quick taps emit no Click at all;
     * double-tap-and-drag still works because the tap timestamp is still recorded. */
    var tapToClick: Boolean = true
```

```kotlin
                if (!suppressTaps && tapToClick) out += TrackpadAction.Click("l", 1)
```

```kotlin
                if (twoFingerTapQualifies && !suppressTaps && tapToClick) out += TrackpadAction.Click("r", 1)
```

`ReconnectPolicy.kt`：

```kotlin
package dev.eikichi.mactrackpad.net

import kotlin.math.min

data class ReconnectDecision(val delayMs: Long, val rediscover: Boolean)

/**
 * Reconnect schedule: exponential backoff 1s→10s, and every [rediscoverEvery] consecutive
 * failures a hint to re-resolve the Mac's IP via Bonjour (DHCP may have moved it). Pure.
 */
class ReconnectPolicy(
    private val initialMs: Long = 1_000,
    private val maxMs: Long = 10_000,
    private val rediscoverEvery: Int = 5,
) {
    var failures: Int = 0
        private set
    private var nextMs: Long = initialMs

    fun onFailure(): ReconnectDecision {
        failures++
        val delay = nextMs
        nextMs = min(nextMs * 2, maxMs)
        return ReconnectDecision(delay, failures % rediscoverEvery == 0)
    }

    fun onSuccess() { failures = 0; nextMs = initialMs }

    fun resetBackoff() { nextMs = initialMs }
}
```

- [ ] **Step 4: テストが通ることを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL（GestureInterpreterTest 25 本、ReconnectPolicyTest 4 本を含む）

- [ ] **Step 5: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/GestureInterpreter.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/GestureInterpreterTest.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ReconnectPolicy.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/net/ReconnectPolicyTest.kt
git commit -m "feat(android): tapToClick setting and ReconnectPolicy with periodic rediscovery"
```

---

### Task 4: `SettingsRepository` / `HostResolver` / `NetworkMonitor` / `ConnectionManager` 堅牢化（Android）

手動テスト対象（ネットワーク・DataStore）。`assembleDebug` と既存テストが緑であること。

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/settings/Settings.kt`
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/HostResolver.kt`
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/NetworkMonitor.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/wake/AndroidWakeOps.kt`

**Interfaces:**
- Consumes: Task 3 `ReconnectPolicy`。既存 `PairingRepository.updateHost(host, port)`、`Discovery`。
- Produces:
  ```kotlin
  // settings/Settings.kt
  data class Settings(
      val sensitivity: Float = 1.0f,
      val scrollInvert: Boolean = false,
      val tapToClick: Boolean = true,
      val volumeSwap: Boolean = false,
      val textSendMode: String = "LIVE",
  )
  class SettingsRepository(context: Context) {
      val settings: Flow<Settings>
      suspend fun update(transform: (Settings) -> Settings)
  }

  // net/HostResolver.kt
  class HostResolver(private val context: Context) {
      /** Bonjour で serviceName == hostName の Mac を探し IPv4 を返す。timeout で null。 */
      suspend fun resolve(hostName: String, timeoutMs: Long): String?
  }

  // net/NetworkMonitor.kt
  class NetworkMonitor(context: Context, private val onChange: (available: Boolean) -> Unit) {
      fun start(); fun stop()
  }

  // ConnectionManager（追加分）
  class ConnectionManager(
      scope, repo, deviceName, injectedConn = null,
      private val resolveHost: (suspend (hostName: String) -> String?)? = null,   // 末尾に追加
  )
  /** Drop any pending backoff wait and reconnect now (network came back / app foregrounded). */
  fun kick()
  ```
- `ConnectionManager` の変更点：
  - `backoffMs` を `private val policy = ReconnectPolicy()` に置き換える。`onReady` で `policy.onSuccess()`。
  - `scheduleReconnect()`：`val d = policy.onFailure()`。`d.rediscover && resolveHost != null` なら、`delay(d.delayMs)` の**前**に `repo.pairing.first()?.hostName` を使って `resolveHost(hostName)` を呼び（3 秒タイムアウトは `HostResolver` 側）、非 null かつ `target.first` と異なれば `target = Triple(newHost, port, token)`、`repo.updateHost(newHost, port)`、`policy.resetBackoff()`、その後 `delay(1000)` で `open()`。同じか null なら `delay(d.delayMs)` → `open()`。
  - `kick()`：`scope.launch(conn) { if (userDisconnected || target?.third == null) return@launch; if (_state.value is ConnectionState.Connected) return@launch; reconnectJob?.cancel(); policy.resetBackoff(); open() }`。`Connecting` 中に呼ばれた場合も `open()` で現在のソケットを cancel して張り直す（`open()` は既にそうしている）。
  - `onNetworkLost()`：`scope.launch(conn) { socket?.cancel() }`（`onFailure` 経由で `closed()` → 通常の再接続へ）。
- `HostResolver.resolve` は `AndroidWakeOps.discoverHost` の本体（`Discovery` 生成 → `start` → `services.first { ... }` → `ipv4LiteralOrNull` → `finally stop`）をそのまま移す。`AndroidWakeOps.discoverHost` は `HostResolver(context).resolve(pairing.hostName, timeoutMs)` を呼ぶだけにし、`ipv4LiteralOrNull` は `HostResolver` に移す。
- `NetworkMonitor`：`ConnectivityManager.registerDefaultNetworkCallback(callback)`、`onAvailable` → `onChange(true)`、`onLost` → `onChange(false)`。`stop()` で `unregisterNetworkCallback`（二重解除は `runCatching`）。

- [ ] **Step 1: `settings/Settings.kt`**

```kotlin
package dev.eikichi.mactrackpad.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore("settings")

data class Settings(
    val sensitivity: Float = 1.0f,
    val scrollInvert: Boolean = false,
    val tapToClick: Boolean = true,
    val volumeSwap: Boolean = false,
    val textSendMode: String = "LIVE",
) {
    companion object {
        const val SENSITIVITY_MIN = 0.5f
        const val SENSITIVITY_MAX = 3.0f
    }
}

class SettingsRepository(private val context: Context) {
    private object K {
        val sensitivity = floatPreferencesKey("sensitivity")
        val scrollInvert = booleanPreferencesKey("scrollInvert")
        val tapToClick = booleanPreferencesKey("tapToClick")
        val volumeSwap = booleanPreferencesKey("volumeSwap")
        val textSendMode = stringPreferencesKey("textSendMode")
    }

    val settings: Flow<Settings> = context.settingsStore.data.map { p ->
        Settings(
            sensitivity = (p[K.sensitivity] ?: 1.0f).coerceIn(Settings.SENSITIVITY_MIN, Settings.SENSITIVITY_MAX),
            scrollInvert = p[K.scrollInvert] ?: false,
            tapToClick = p[K.tapToClick] ?: true,
            volumeSwap = p[K.volumeSwap] ?: false,
            textSendMode = p[K.textSendMode] ?: "LIVE",
        )
    }

    suspend fun update(transform: (Settings) -> Settings) {
        context.settingsStore.edit { p ->
            val cur = Settings(
                p[K.sensitivity] ?: 1.0f, p[K.scrollInvert] ?: false, p[K.tapToClick] ?: true,
                p[K.volumeSwap] ?: false, p[K.textSendMode] ?: "LIVE",
            )
            val s = transform(cur)
            p[K.sensitivity] = s.sensitivity.coerceIn(Settings.SENSITIVITY_MIN, Settings.SENSITIVITY_MAX)
            p[K.scrollInvert] = s.scrollInvert
            p[K.tapToClick] = s.tapToClick
            p[K.volumeSwap] = s.volumeSwap
            p[K.textSendMode] = s.textSendMode
        }
    }
}
```

- [ ] **Step 2: `net/HostResolver.kt`**（`AndroidWakeOps` から移植）

```kotlin
package dev.eikichi.mactrackpad.net

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress

/** Re-resolves the paired Mac's current IPv4 via Bonjour (service name == hostName). */
class HostResolver(private val context: Context) {
    suspend fun resolve(hostName: String, timeoutMs: Long): String? {
        val d = Discovery(context)
        d.start()
        return try {
            withTimeoutOrNull(timeoutMs) {
                d.services.first { list -> list.any { it.name == hostName } }
                    .first { it.name == hostName }.host
            }?.let { ipv4LiteralOrNull(it) }
        } finally { d.stop() }
    }

    companion object {
        /** [host] as an IPv4 dotted-quad literal, or null (e.g. an IPv6 literal like NSD can return). */
        fun ipv4LiteralOrNull(host: String): String? =
            runCatching { InetAddress.getByName(host) }.getOrNull()
                ?.takeIf { it is Inet4Address }
                ?.hostAddress
    }
}
```

`AndroidWakeOps.discoverHost` を次に置き換え、不要になった import（`Discovery`, `first`, `withTimeoutOrNull`, `Inet4Address`）と `ipv4LiteralOrNull` を削除：

```kotlin
    override suspend fun discoverHost(timeoutMs: Long): String? =
        HostResolver(context).resolve(pairing.hostName, timeoutMs)
```

- [ ] **Step 3: `net/NetworkMonitor.kt`**

```kotlin
package dev.eikichi.mactrackpad.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network

/** Reports default-network availability so the connection can reconnect without waiting for backoff. */
class NetworkMonitor(context: Context, private val onChange: (available: Boolean) -> Unit) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { onChange(true) }
            override fun onLost(network: Network) { onChange(false) }
        }
        callback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onFailure { callback = null }
    }

    fun stop() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }
}
```

- [ ] **Step 4: `ConnectionManager.kt` を拡張**

コンストラクタ末尾に `private val resolveHost: (suspend (hostName: String) -> String?)? = null` を追加。`private var backoffMs = 1000L` を削除し `private val policy = ReconnectPolicy()` を追加。`onReady` の `backoffMs = 1000` を `policy.onSuccess()` に。`scheduleReconnect` を置き換え、`kick` / `onNetworkLost` を追加：

```kotlin
    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch(conn) {
            val d = policy.onFailure()
            var delayMs = d.delayMs
            if (d.rediscover && resolveHost != null) {
                val (host, port, token) = target ?: return@launch
                val hostName = repo.pairing.first()?.hostName
                val found = hostName?.let { runCatching { resolveHost.invoke(it) }.getOrNull() }
                if (found != null && found != host) {
                    Log.i(TAG, "rediscovered $hostName at $found (was $host)")
                    target = Triple(found, port, token)
                    repo.updateHost(found, port)
                    policy.resetBackoff()
                    delayMs = 1000
                }
            }
            delay(delayMs)
            if (!userDisconnected) open()
        }
    }

    /** Network came back or the app returned to the foreground: skip the backoff and reconnect now. */
    fun kick() {
        scope.launch(conn) {
            if (userDisconnected || target?.third == null) return@launch
            if (_state.value is ConnectionState.Connected) return@launch
            reconnectJob?.cancel()
            policy.resetBackoff()
            open()
        }
    }

    /** Default network lost: drop the socket so the normal failure → reconnect path runs. */
    fun onNetworkLost() {
        scope.launch(conn) { socket?.cancel() }
    }
```

`import kotlinx.coroutines.flow.first` を追加。`kotlin.math.min` の import が未使用になれば削除。

- [ ] **Step 5: ビルドとテスト**

Run: `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest -q 2>&1 | grep -iE "warning|error|FAIL"; echo "exit=${PIPESTATUS[0]}"`
Expected: 出力なし、`exit=0`

- [ ] **Step 6: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/settings/Settings.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/HostResolver.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/NetworkMonitor.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/net/ConnectionManager.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/wake/AndroidWakeOps.kt
git commit -m "feat(android): settings store, Bonjour host re-resolution on repeated failures, network-aware reconnect"
```

---

### Task 5: 設定画面と配線（Android UI）

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/SettingsScreen.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/KeyboardPanel.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt`

**Interfaces:**
- Consumes: Task 3 `tapToClick`、Task 4 `Settings` / `SettingsRepository` / `NetworkMonitor` / `HostResolver` / `ConnectionManager.kick` / `onNetworkLost`。
- Produces:
  ```kotlin
  @Composable fun SettingsScreen(
      settings: Settings,
      pairing: Pairing,
      onUpdate: ((Settings) -> Settings) -> Unit,
      onUnpair: () -> Unit,
      onBack: () -> Unit,
  )
  // TrackpadScreen 末尾に追加
  scrollInvert: Boolean = false,
  tapToClick: Boolean = true,
  textSendMode: SendMode = SendMode.LIVE,
  onTextSendModeChange: (SendMode) -> Unit = {},
  onOpenSettings: () -> Unit = {},
  // KeyboardPanel
  @Composable fun KeyboardPanel(onSend: (Message) -> Unit, modifier: Modifier = Modifier,
                                mode: SendMode = SendMode.LIVE, onModeChange: (SendMode) -> Unit = {})
  // AppViewModel
  val settingsRepo: SettingsRepository
  val settings: StateFlow<Settings>          // stateIn(Eagerly, Settings())
  fun updateSettings(transform: (Settings) -> Settings)
  fun onForeground()                          // connection.kick()
  ```
- 動作：
  - `TrackpadScreen` ヘッダ：`IconButton(Icons.Default.Settings)` をキーボードボタンの右に追加し、**「ペアリング解除」ボタンはヘッダから外して設定画面に移す**（`onUnpair` 引数は残すが未使用にはせず、設定画面経由で呼ぶため `TrackpadScreen` では使わなくなる → 引数は残して `@Suppress("UNUSED_PARAMETER")` はしない。代わりにヘッダの「ペアリング解除」を削除し、`onUnpair` は `MainActivity` から `SettingsScreen` に渡す。`TrackpadScreen` の `onUnpair` 引数は互換のため残し、内部では使わない旨のコメントを付ける）。
  - `TrackpadScreen`：`interpreter.tapToClick = tapToClick` を `suppressTaps` 反映の隣で毎回代入。`Scroll` と `Fling` で `val s = if (scrollInvert) -1f else 1f` を掛ける（`Scr(a.dx*k*s, a.dy*k*s)`、`inertia.start(a.vx*k*s, a.vy*k*s)`）。`KeyboardPanel(onSend, modifier, mode = textSendMode, onModeChange = onTextSendModeChange)`。
  - `KeyboardPanel`：`rememberSaveable` の `mode` を削除し、引数 `mode` と `onModeChange` を使う。BATCH→LIVE の `clearField()` は `onModeChange` を呼ぶ前に行う（`LaunchedEffect(mode)` で `mode == LIVE` になったら `clearField()` でも可。ここでは前者：`onClick = { if (m == LIVE && mode == BATCH) clearField(); onModeChange(m) }`）。
  - `AppViewModel`：`settingsRepo = SettingsRepository(app)`、`settings = settingsRepo.settings.stateIn(viewModelScope, Eagerly, Settings())`、`updateSettings` は `viewModelScope.launch { settingsRepo.update(transform) }`。`init` で `settings.collect { volumeMapper.upButton = if (it.volumeSwap) "r" else "l"; volumeMapper.downButton = if (it.volumeSwap) "l" else "r" }`。`connection` の生成に `resolveHost = { name -> HostResolver(app).resolve(name, 3_000) }` を渡す。`networkMonitor = NetworkMonitor(app) { up -> if (up) connection.kick() else connection.onNetworkLost() }` を `init` で `start()`、`onCleared` で `stop()`。`fun onForeground() = connection.kick()`。
  - `MainActivity`：`var showSettings by rememberSaveable { mutableStateOf(false) }`。`p != null && showSettings` → `SettingsScreen(settings, p, vm::updateSettings, onUnpair = { showSettings = false; vm.unpair() }, onBack = { showSettings = false })`。`BackHandler(showSettings) { showSettings = false }`。`TrackpadScreen` に `sensitivity = settings.sensitivity, scrollInvert = settings.scrollInvert, tapToClick = settings.tapToClick, textSendMode = SendMode.valueOf(settings.textSendMode), onTextSendModeChange = { m -> vm.updateSettings { it.copy(textSendMode = m.name) } }, onOpenSettings = { showSettings = true }`。`onStart` は `vm.autoConnect(); vm.onForeground()`。`canIntercept()` に `&& !settingsOpen` を足す必要があるが Compose の状態を Activity から読むため、`vm` に `var settingsOpen by mutableStateOf(false)` を置き `MainActivity` の `showSettings` と同期する（`LaunchedEffect(showSettings) { vm.settingsOpen = showSettings }`）。
  - `SettingsScreen`：`Scaffold` + `TopAppBar(title "設定", navigationIcon 戻る)`。項目：`感度 ${"%.1f".format(sensitivity)}` の `Slider(valueRange 0.5f..3f, steps 24)`（`onValueChangeFinished` で保存、ドラッグ中はローカル state）、`Switch`「スクロール方向を反転」「タップでクリック」「音量ボタンの左右を入れ替え（UP=右 / DOWN=左）」、`SegmentedButton`「テキスト送信: ライブ / まとめ」、区切り、`ペアリング` セクションに `pairing.hostName` / `${pairing.host}:${pairing.port}` / `MAC ${pairing.macAddr}` と `Button("ペアリング解除")` → `AlertDialog` で確認 → `onUnpair()`。

- [ ] **Step 1: `SettingsScreen.kt`**

```kotlin
package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.net.Pairing
import dev.eikichi.mactrackpad.settings.Settings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: Settings,
    pairing: Pairing,
    onUpdate: ((Settings) -> Settings) -> Unit,
    onUnpair: () -> Unit,
    onBack: () -> Unit,
) {
    var confirmUnpair by remember { mutableStateOf(false) }
    // Slider drags locally; persist on release so DataStore isn't hammered per frame.
    var sensitivity by remember(settings.sensitivity) { mutableFloatStateOf(settings.sensitivity) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("設定") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る") } },
        )
    }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("トラックパッド", style = MaterialTheme.typography.titleMedium)
            Text("感度 ${"%.1f".format(sensitivity)}")
            Slider(
                value = sensitivity,
                onValueChange = { sensitivity = it },
                onValueChangeFinished = { onUpdate { it.copy(sensitivity = sensitivity) } },
                valueRange = Settings.SENSITIVITY_MIN..Settings.SENSITIVITY_MAX,
                steps = 24,
            )
            SettingSwitch("スクロール方向を反転", settings.scrollInvert) { v -> onUpdate { it.copy(scrollInvert = v) } }
            SettingSwitch("タップでクリック", settings.tapToClick) { v -> onUpdate { it.copy(tapToClick = v) } }
            SettingSwitch("音量ボタンの左右を入れ替え（UP=右 / DOWN=左）", settings.volumeSwap) { v -> onUpdate { it.copy(volumeSwap = v) } }

            HorizontalDivider()
            Text("テキスト送信", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SendMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = settings.textSendMode == m.name,
                        onClick = { onUpdate { it.copy(textSendMode = m.name) } },
                        shape = SegmentedButtonDefaults.itemShape(i, SendMode.entries.size),
                    ) { Text(if (m == SendMode.LIVE) "ライブ" else "まとめ") }
                }
            }

            HorizontalDivider()
            Text("ペアリング", style = MaterialTheme.typography.titleMedium)
            Text(pairing.hostName)
            Text("${pairing.host}:${pairing.port}", style = MaterialTheme.typography.bodySmall)
            Text("MAC ${pairing.macAddr}", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { confirmUnpair = true }) { Text("ペアリング解除") }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("ペアリングを解除しますか？") },
            text = { Text("Mac 側にも解除が通知され、再度 PIN でのペアリングが必要になります。") },
            confirmButton = { TextButton(onClick = { confirmUnpair = false; onUnpair() }) { Text("解除") } },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("キャンセル") } },
        )
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
```

- [ ] **Step 2: `KeyboardPanel.kt` の mode を外出し**

シグネチャを `fun KeyboardPanel(onSend: (Message) -> Unit, modifier: Modifier = Modifier, mode: SendMode = SendMode.LIVE, onModeChange: (SendMode) -> Unit = {})` に変え、`var mode by rememberSaveable { ... }` を削除。セグメントの `onClick` を `{ if (m == SendMode.LIVE && mode == SendMode.BATCH) clearField(); onModeChange(m) }` に。`rememberSaveable` の import が未使用になれば削除。

- [ ] **Step 3: `TrackpadScreen.kt`**

引数末尾に `scrollInvert`, `tapToClick`, `textSendMode`, `onTextSendModeChange`, `onOpenSettings` を追加（上記 Interfaces）。`interpreter.suppressTaps = suppressTaps` の次行に `interpreter.tapToClick = tapToClick`。ヘッダの `TextButton(onClick = onUnpair) { Text("ペアリング解除") }` を `IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, contentDescription = "設定") }` に置き換え（`import androidx.compose.material.icons.filled.Settings`）。`onUnpair` 引数はシグネチャ互換のため残し、コメント `// kept for signature compatibility; unpair now lives in SettingsScreen` を付ける。`Scroll` / `Fling` の分岐に `val s = if (scrollInvert) -1f else 1f` を入れて掛ける。`KeyboardPanel(onSend = onSend, modifier = ..., mode = textSendMode, onModeChange = onTextSendModeChange)`。

- [ ] **Step 4: `AppViewModel.kt`**

```kotlin
// 追加 import
import dev.eikichi.mactrackpad.net.HostResolver
import dev.eikichi.mactrackpad.net.NetworkMonitor
import dev.eikichi.mactrackpad.settings.Settings
import dev.eikichi.mactrackpad.settings.SettingsRepository

    val settingsRepo = SettingsRepository(app)
    val settings: StateFlow<Settings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    /** Mirrors MainActivity's settings screen visibility so volume keys pass through there. */
    var settingsOpen by mutableStateOf(false)

    fun updateSettings(transform: (Settings) -> Settings) { viewModelScope.launch { settingsRepo.update(transform) } }
    fun onForeground() = connection.kick()
```

`connection` の生成を `ConnectionManager(viewModelScope, repo, "...", resolveHost = { name -> HostResolver(app).resolve(name, 3_000) })` に。`private val networkMonitor = NetworkMonitor(app) { up -> if (up) connection.kick() else connection.onNetworkLost() }` を宣言し、`init` の先頭で `networkMonitor.start()`、`init` に `viewModelScope.launch { settings.collect { volumeMapper.upButton = if (it.volumeSwap) "r" else "l"; volumeMapper.downButton = if (it.volumeSwap) "l" else "r" } }`、`onCleared` に `networkMonitor.stop()`。

- [ ] **Step 5: `MainActivity.kt`**

```kotlin
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.eikichi.mactrackpad.ui.SendMode
import dev.eikichi.mactrackpad.ui.SettingsScreen

                    val settings by vm.settings.collectAsStateWithLifecycle()
                    var showSettings by rememberSaveable { mutableStateOf(false) }
                    LaunchedEffect(showSettings) { vm.settingsOpen = showSettings }
                    BackHandler(enabled = showSettings) { showSettings = false }
                    val p = pairing
                    when {
                        p == null -> PairingScreen(/* 既存 */)
                        showSettings -> SettingsScreen(
                            settings = settings, pairing = p, onUpdate = vm::updateSettings,
                            onUnpair = { showSettings = false; vm.unpair() }, onBack = { showSettings = false },
                        )
                        else -> TrackpadScreen(
                            /* 既存引数 */,
                            sensitivity = settings.sensitivity,
                            scrollInvert = settings.scrollInvert,
                            tapToClick = settings.tapToClick,
                            textSendMode = SendMode.valueOf(settings.textSendMode),
                            onTextSendModeChange = { m -> vm.updateSettings { it.copy(textSendMode = m.name) } },
                            onOpenSettings = { showSettings = true },
                        )
                    }
```

`onStart` に `vm.onForeground()` を追加。`canIntercept()` に `&& !vm.settingsOpen` を追加。

- [ ] **Step 6: ビルドとテスト**

Run: `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest -q 2>&1 | grep -iE "warning|error|FAIL"; echo "exit=${PIPESTATUS[0]}"`
Expected: 出力なし、`exit=0`

- [ ] **Step 7: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/
git commit -m "feat(android): settings screen with persisted sensitivity/scroll/tap/volume/text options; foreground and network kicks"
```

---

### Task 6: 手動テストチェックリストと進捗更新

**Files:**
- Modify: `docs/manual-testing.md`
- Modify: `README.md`

- [ ] **Step 1: `docs/manual-testing.md` に追記**（Phase 4 節の後）

```markdown
## Phase 5: 設定画面・再接続の堅牢化・ログイン項目・安定署名

### 署名（最初にやる）
- [ ] `cd mac-companion && scripts/make-signing-cert.sh` → `security find-identity -v -p codesigning` に "MacTrackpad Dev" が出る
- [ ] `scripts/bundle-app.sh` が `signing: MacTrackpad Dev` と表示する
- [ ] `tccutil reset Accessibility dev.eikichi.mactrackpad.companion` → `kill -9` で終了 → `open` → 権限を付け直す → カーソルが動く
- [ ] **ソースを 1 行変えて再ビルド → `kill -9` → `open` → 権限を付け直さずにカーソルが動く**（これが Phase 5 の主目的）

### ログイン項目（Mac）
- [ ] メニューの「ログイン時に起動」を ON → システム設定 → 一般 → ログイン項目 に MacTrackpadCompanion が出る。OFF で消える
- [ ] 失敗した場合はメニューに赤字でエラーが出る

### 設定画面（Android）
- [ ] ヘッダの歯車で設定画面が開き、戻るボタン／端末の戻る操作でトラックパッドに戻る
- [ ] 感度スライダーを 3.0 にするとカーソルが速く、0.5 で遅くなる。アプリを再起動しても値が残る
- [ ] 「スクロール方向を反転」で 2 本指スクロールと慣性の向きが逆になる
- [ ] 「タップでクリック」OFF でタップしても左右クリックが出ない。ダブルタップ＋ドラッグは引き続き使える
- [ ] 「音量ボタンの左右を入れ替え」で UP=右クリック / DOWN=左クリックになる
- [ ] テキスト送信モードを「まとめ」にするとキーボードパネルが「まとめ」で開く。パネル側で切り替えると設定にも反映される
- [ ] 設定画面を開いている間は音量ボタンで端末の音量が変わる（クリックに取られない）
- [ ] 「ペアリング解除」→ 確認ダイアログ → 解除でペアリング画面に戻り、Mac 側の一覧からも消える

### 再接続の堅牢化（Android）
- [ ] 接続中に Android の Wi-Fi を OFF → 「未接続（再接続中）」→ Wi-Fi ON で数秒以内に「● <Mac名>」に戻る（バックオフ 10 秒を待たない）
- [ ] アプリをバックグラウンドにして Mac アプリを再起動 → アプリに戻った瞬間に再接続が始まる
- [ ] Mac の IP を変える（ルーターの DHCP リースを変えるか、Mac を別の Wi-Fi/有線に切り替える）→ 5 回失敗後（約 15〜30 秒）に Bonjour で新 IP を見つけて接続し、設定画面の IP 表示が新しい値になる
- [ ] `badToken`（Mac 側で解除）後は再接続を試みない（従来どおり）
```

- [ ] **Step 2: `README.md` の進捗を更新**

`- [ ] Phase 5: 設定画面、再接続の堅牢化、ログイン項目` を `- [x] Phase 5: 設定画面、再接続の堅牢化、ログイン項目、安定署名` に。

- [ ] **Step 3: コミット**

```bash
git add docs/manual-testing.md README.md
git commit -m "docs: phase 5 manual test checklist and progress update"
```

---

### Task 7: 実機テストと調整（人間と協働）

- [ ] **Step 1: 署名の準備**（人間）：`cd mac-companion && scripts/make-signing-cert.sh`（キーチェーンのパスワードダイアログが出たら許可）
- [ ] **Step 2: ビルドとインストール**

```bash
cd mac-companion && scripts/bundle-app.sh && tccutil reset Accessibility dev.eikichi.mactrackpad.companion
kill -9 $(pgrep -x MacTrackpadCompanion); open build/MacTrackpadCompanion.app   # 権限を付け直す
cd ../android-app && ./gradlew :app:installDebug && adb reverse tcp:47800 tcp:47800
```

- [ ] **Step 3: `docs/manual-testing.md` Phase 5 の項目を上から確認**（署名の再ビルド確認を最初に）
- [ ] **Step 4: 署名で権限が残らない場合の切り分け**
  - `codesign -dvv build/MacTrackpadCompanion.app` の `Authority=MacTrackpad Dev` を確認
  - `codesign -d -r- build/MacTrackpadCompanion.app` の designated requirement に `certificate leaf` が入っているか確認。`identifier "..." and certificate leaf = H"..."` なら TCC は証明書に紐づく
  - それでも外れるなら `security add-trusted-cert` の信頼設定を「キーチェーンアクセス」で確認（コード署名: 常に信頼）
- [ ] **Step 5: マージ**

```bash
git checkout main && git merge --no-ff <phase5-branch> -m "Merge phase 5: settings, reconnect robustness, login item, stable signing"
```
