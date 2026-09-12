# Shortcut Rail Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** トラックパッド画面の端スワイプで出る「ショートカット帯」を追加し、修飾キーの長押しホールド（Mac 側で押し続け）と、音量ボタンの ⌘Tab モードを実装する。

**Architecture:** プロトコルに `mod`（修飾キー押下/解放）を 1 種追加。Mac 側は `TextInjector` にホールド中フラグを持たせ、`key` 注入時に合成する。Android 側は純粋クラス `ShortcutRailState`（sticky / held の 2 集合）に判断を集約し、Compose の `ShortcutRail` はそれを描くだけにする。帯のオープン判定は `TrackpadScreen` のパッド Box に内側の `pointerInput` を 1 枚足して先取りし、`GestureInterpreter` は変更しない。

**Tech Stack:** Kotlin / Jetpack Compose (Material3) / kotlinx.serialization / DataStore、Swift Package (XCTest) / CoreGraphics CGEvent。

**Spec:** `docs/superpowers/specs/2026-09-13-shortcut-rail-design.md`

## Global Constraints

- 既存の `KeyboardPanel` は変更しない。
- `GestureInterpreter` は変更しない。
- `mod` は WebSocket のみ。UDP には流さない。
- プロトコルフィクスチャ数は 18 → 20（`mod_down.json`, `mod_up.json`）。両側のテストのカウントを更新する。
- 修飾キー名は既存どおり `cmd` / `ctrl` / `opt` / `shift`。
- 長押し判定は Compose 既定（`combinedClickable` の `onLongClick`、ViewConfiguration の 400ms）。
- テストコマンド: Android `cd android-app && ./gradlew :app:testDebugUnitTest`、Mac `cd mac-companion && swift test`、Mac ビルド `swift build`。
- コミットメッセージ末尾に必ず付ける:
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JfyZCAejPeSyMX3NTzfJTU
  ```

## File Structure

| ファイル | 責務 |
|---|---|
| `protocol/PROTOCOL.md`, `protocol/fixtures/mod_down.json`, `protocol/fixtures/mod_up.json` | `mod` の定義とサンプル |
| `android-app/.../protocol/Message.kt` | `Message.Mod` |
| `android-app/.../text/ShortcutRailState.kt` (新規) | sticky / held の純粋ロジック |
| `android-app/.../gesture/VolumeButtonMapper.kt` | `VolumeMode` と `VolumeAction.Shortcut` |
| `android-app/.../settings/Settings.kt` | `railSide`, `volumeMode` |
| `android-app/.../AppViewModel.kt` | 音量モード反映、`holdReleaseRequests` |
| `android-app/.../ui/ShortcutRail.kt` (新規) | 帯の描画。状態は引数で受ける |
| `android-app/.../ui/TrackpadScreen.kt` | エッジ判定、オーバーレイ、安全弁 |
| `android-app/.../ui/SettingsScreen.kt` | 「ショートカット帯」セクション |
| `android-app/.../ui/TrackpadChrome.kt` | `PadHint` に 1 項目 |
| `android-app/.../MainActivity.kt` | 新 props の配線 |
| `mac-companion/Sources/TrackpadCore/Message.swift` | `.mod` |
| `mac-companion/Sources/TrackpadCore/KeyMap.swift` | `ModifierKey` 表 |
| `mac-companion/Sources/TrackpadCore/SessionStateMachine.swift` | `.mod` を `.inject` |
| `mac-companion/Sources/TrackpadCompanion/TextInjector.swift` | `held`, `hold`, `releaseHeld`, `press` 合成 |
| `mac-companion/Sources/TrackpadCompanion/EventInjector.swift` | `.mod` 委譲、`@` レイアウト解決、`releaseAll` |
| `README.md`, `docs/manual-testing.md` | 注記と手動テスト |

---

### Task 1: プロトコル `mod` と Android `Message.Mod`

**Files:**
- Modify: `protocol/PROTOCOL.md`
- Create: `protocol/fixtures/mod_down.json`, `protocol/fixtures/mod_up.json`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt`
- Test: `android-app/app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt`

**Interfaces:**
- Produces: `Message.Mod(val m: String, val s: String)`（`@SerialName("mod")`）。`m` は `cmd|ctrl|opt|shift`、`s` は `d|u`。

- [ ] **Step 1: フィクスチャと PROTOCOL.md**

```bash
printf '{"t":"mod","m":"cmd","s":"d"}\n' > protocol/fixtures/mod_down.json
printf '{"t":"mod","m":"shift","s":"u"}\n' > protocol/fixtures/mod_up.json
```

`protocol/PROTOCOL.md` の表で `key` 行の直後に追記:

```markdown
| A→M | mod | m:"cmd"\|"ctrl"\|"opt"\|"shift", s:"d"\|"u" | 修飾キーを押したまま (d) / 解放 (u)。以降の `key` に合成される。同じ状態への重複は無視。セッション close で Mac が全解放。WebSocket のみ |
```

- [ ] **Step 2: 失敗するテスト**

`MessageTest.kt` の `assertEquals(18, files.size)` を `assertEquals(20, files.size)` に変え、クラス末尾にテストを追加:

```kotlin
    @Test
    fun modDecodesFromFixtures() {
        assertEquals(Message.Mod("cmd", "d"), Wire.decode(File(fixtures, "mod_down.json").readText()))
        assertEquals(Message.Mod("shift", "u"), Wire.decode(File(fixtures, "mod_up.json").readText()))
        val obj = Wire.json.parseToJsonElement(Wire.encode(Message.Mod("opt", "d"))) as JsonObject
        assertEquals(setOf("t", "m", "s"), obj.keys)
    }
```

- [ ] **Step 3: 失敗を確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '*MessageTest*'`
Expected: FAIL（`Unresolved reference: Mod` のコンパイルエラー）

- [ ] **Step 4: 実装**

`Message.kt` の `Key` 定義の直後に追加:

```kotlin
    /** Hold (s="d") or release (s="u") a modifier: m is cmd | ctrl | opt | shift. */
    @Serializable @SerialName("mod") data class Mod(val m: String, val s: String) : Message()
```

- [ ] **Step 5: 成功を確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '*MessageTest*'`
Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add protocol android-app/app/src/main/java/dev/eikichi/mactrackpad/protocol/Message.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/protocol/MessageTest.kt
git commit -m "feat(protocol): add mod message for held modifiers"
```

---

### Task 2: Mac `Message.mod` と状態機械

**Files:**
- Modify: `mac-companion/Sources/TrackpadCore/Message.swift`
- Modify: `mac-companion/Sources/TrackpadCore/SessionStateMachine.swift:89`
- Test: `mac-companion/Tests/TrackpadCoreTests/MessageTests.swift`, `mac-companion/Tests/TrackpadCoreTests/SessionStateMachineTests.swift`

**Interfaces:**
- Produces: `Message.mod(m: String, state: ButtonState)`（`ButtonState` は既存の `.down = "d"` / `.up = "u"`）。

- [ ] **Step 1: 失敗するテスト**

`MessageTests.swift`: `XCTAssertEqual(names.count, 18)` を `20` に。クラス末尾に追加:

```swift
    func testModDecodes() throws {
        XCTAssertEqual(try Message.decode(try Fixtures.load("mod_down")), .mod(m: "cmd", state: .down))
        XCTAssertEqual(try Message.decode(try Fixtures.load("mod_up")), .mod(m: "shift", state: .up))
    }
```

`SessionStateMachineTests.swift` の `testAuthenticatedForwardsInputEvents` 内、`click` の行の直後に追加:

```swift
        XCTAssertEqual(sm.handle(.received(.mod(m: "cmd", state: .down))), [.inject(.mod(m: "cmd", state: .down))])
```

- [ ] **Step 2: 失敗を確認**

Run: `cd mac-companion && swift test --filter 'MessageTests|SessionStateMachineTests'`
Expected: コンパイルエラー（`mod` が無い）

- [ ] **Step 3: 実装**

`Message.swift`:
- enum に `case mod(m: String, state: ButtonState)` を `key` の直後に追加。
- `Keys` に `m` を追加: `case t, v, deviceId, name, token, pin, macAddr, hostName, udpSid, code, msg, dx, dy, b, s, n, k, mod, m`
- decode の `case "key":` の直後:
  ```swift
        case "mod": self = .mod(m: try c.decode(String.self, forKey: .m), state: try c.decode(ButtonState.self, forKey: .s))
  ```
- encode の `case let .key` の直後:
  ```swift
        case let .mod(m, s): try c.encode("mod", forKey: .t); try c.encode(m, forKey: .m); try c.encode(s, forKey: .s)
  ```

`SessionStateMachine.swift:89` を:

```swift
            case .mv, .btn, .click, .scr, .zoom, .txt, .key, .mod, .wakeDisplay: return [.inject(msg)]
```

- [ ] **Step 4: 成功を確認**

Run: `cd mac-companion && swift test`
Expected: 全 PASS（`UdpGateTests` は `mod` を UDP で受け取らないので影響なし。`UdpGate` は `mv/scr/ping` 以外を drop する既存実装のまま）

- [ ] **Step 5: Commit**

```bash
git add mac-companion/Sources/TrackpadCore mac-companion/Tests
git commit -m "feat(mac): decode mod message and forward to injector"
```

---

### Task 3: Mac 側ホールド注入

**Files:**
- Modify: `mac-companion/Sources/TrackpadCore/KeyMap.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/TextInjector.swift:55-93`
- Modify: `mac-companion/Sources/TrackpadCompanion/EventInjector.swift:51-70, 142-147`
- Test: `mac-companion/Tests/TrackpadCoreTests/KeyMapTests.swift`

**Interfaces:**
- Produces: `KeyMap.ModifierKey { name, code, flag }`、`KeyMap.modifierKeys: [ModifierKey]`（cmd, shift, opt, ctrl の順）、`KeyMap.modifierKey(named:) -> ModifierKey?`
- Produces: `TextInjector.hold(_ name: String, down: Bool)`, `TextInjector.releaseHeld()`, `TextInjector.hasHeld: Bool`

- [ ] **Step 1: KeyMap の失敗するテスト**

`KeyMapTests.swift` クラス末尾に追加:

```swift
    func testModifierKeyTable() {
        XCTAssertEqual(KeyMap.modifierKey(named: "cmd"), KeyMap.ModifierKey(name: "cmd", code: 55, flag: .maskCommand))
        XCTAssertEqual(KeyMap.modifierKey(named: "shift")?.code, 56)
        XCTAssertEqual(KeyMap.modifierKey(named: "opt")?.code, 58)
        XCTAssertEqual(KeyMap.modifierKey(named: "ctrl")?.code, 59)
        XCTAssertNil(KeyMap.modifierKey(named: "fn"))
        XCTAssertEqual(KeyMap.modifierKeys.map(\.name), ["cmd", "shift", "opt", "ctrl"])
        XCTAssertEqual(KeyMap.flags(for: ["ctrl", "opt"]), [.maskControl, .maskAlternate])
    }
```

- [ ] **Step 2: 失敗を確認**

Run: `cd mac-companion && swift test --filter KeyMapTests`
Expected: コンパイルエラー

- [ ] **Step 3: KeyMap 実装**

`KeyMap.swift` の `flags(for:)` を置き換え、`ModifierKey` を追加:

```swift
    /// Modifier name (protocol) → virtual key code posted via flagsChanged, and its CGEventFlags mask.
    public struct ModifierKey: Equatable, Sendable {
        public let name: String
        public let code: UInt16
        public let flag: CGEventFlags
        public init(name: String, code: UInt16, flag: CGEventFlags) { self.name = name; self.code = code; self.flag = flag }
    }

    /// Order matters: it's the order flagsChanged events are asserted in `TextInjector.press`.
    public static let modifierKeys: [ModifierKey] = [
        ModifierKey(name: "cmd", code: 55, flag: .maskCommand),
        ModifierKey(name: "shift", code: 56, flag: .maskShift),
        ModifierKey(name: "opt", code: 58, flag: .maskAlternate),
        ModifierKey(name: "ctrl", code: 59, flag: .maskControl),
    ]

    public static func modifierKey(named name: String) -> ModifierKey? {
        modifierKeys.first { $0.name == name }
    }

    public static func flags(for mod: [String]) -> CGEventFlags {
        var f: CGEventFlags = []
        for m in mod { if let k = modifierKey(named: m) { f.insert(k.flag) } }
        return f
    }
```

- [ ] **Step 4: KeyMap テスト成功を確認**

Run: `cd mac-companion && swift test --filter KeyMapTests`
Expected: PASS

- [ ] **Step 5: TextInjector にホールドを実装**

`TextInjector.swift` の `// MARK: keys` から `press` の終わりまで（`modifierOrder` 定義を含む 56〜93 行付近）を次に置き換える:

```swift
    // MARK: keys

    /// Modifiers currently held down on behalf of the phone (`mod` messages). Merged into every
    /// key stroke's flags, and released on session close via `releaseHeld()`.
    private(set) var held: CGEventFlags = []
    var hasHeld: Bool { !held.isEmpty }

    private func postFlagsChanged(virtualKey: UInt16, flags: CGEventFlags, keyDown: Bool) {
        guard let ev = CGEvent(keyboardEventSource: nil, virtualKey: virtualKey, keyDown: keyDown) else { return }
        ev.type = .flagsChanged
        ev.flags = flags
        ev.post(tap: .cghidEventTap)
    }

    /// Press (down=true) or release a modifier and keep it that way. Idempotent: a repeated
    /// down/up for the same modifier posts nothing. Unknown names are logged and ignored.
    func hold(_ name: String, down: Bool) {
        guard let m = KeyMap.modifierKey(named: name) else {
            NSLog("TextInjector: unknown modifier %@", name); return
        }
        if held.contains(m.flag) == down { return }
        if down { held.insert(m.flag) } else { held.remove(m.flag) }
        postFlagsChanged(virtualKey: m.code, flags: held, keyDown: down)
    }

    /// Release every held modifier (session closed, another device took over, …).
    func releaseHeld() {
        for m in KeyMap.modifierKeys.reversed() where held.contains(m.flag) {
            held.remove(m.flag)
            postFlagsChanged(virtualKey: m.code, flags: held, keyDown: false)
        }
    }

    func press(_ stroke: KeyStroke) {
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: false) else { return }
        let flags = stroke.flags.union(held)
        down.flags = flags
        up.flags = flags

        // Modifiers present in `stroke.flags` are also asserted via flagsChanged events, since a
        // keyDown/keyUp's `.flags` field alone doesn't update the system's persistent modifier
        // state — without this, a modifier used for a shortcut can appear "stuck" for subsequent
        // unrelated clicks/keys until a real physical modifier press/release resyncs it.
        // Modifiers already held via `hold()` are left alone so they stay down after the stroke.
        let transient = KeyMap.modifierKeys.filter { stroke.flags.contains($0.flag) && !held.contains($0.flag) }
        var accumulated = held
        for m in transient {
            accumulated.insert(m.flag)
            postFlagsChanged(virtualKey: m.code, flags: accumulated, keyDown: true)
        }

        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)

        for m in transient.reversed() {
            accumulated.remove(m.flag)
            postFlagsChanged(virtualKey: m.code, flags: accumulated, keyDown: false)
        }
    }
```

（旧 `modifierOrder` は削除する。他に参照が無いことは `grep -rn modifierOrder mac-companion/Sources` で確認。）

- [ ] **Step 6: EventInjector で `.mod` と `@` フォールバック、releaseAll**

`EventInjector.swift` の `handle` 内 `case let .key(k, mod):` ブロックを次に置き換え、直後に `.mod` を追加:

```swift
        case let .key(k, mod):
            // A bare single character (no modifier, nothing held) is injected as text so it lands
            // regardless of the Mac's IME state. With a held modifier (⌘ held → "@") it must be a
            // real key stroke so the shortcut fires.
            if mod.isEmpty, k.count == 1, !text.hasHeld {
                await text.inject(text: k)
            } else if let stroke = KeyMap.resolve(k: k, mod: mod) {
                text.press(stroke)
            } else if k.count == 1, let ch = k.first, let (code, shift) = TextInjector.keyCode(for: ch) {
                // Not on the ANSI table (e.g. "@" on JIS) — resolve against the active layout so
                // ⌘@ reaches the key macOS binds "Move focus to next window" to.
                var f = KeyMap.flags(for: mod)
                if shift { f.insert(.maskShift) }
                text.press(KeyStroke(keyCode: code, flags: f))
            } else if k.count == 1 {
                // A non-ASCII single character sent alongside a modifier (e.g. Android's key chip
                // routing "あ" through `key {k, mod:["cmd"]}`) has no key on the layout — fall back
                // to text injection rather than silently dropping the character. The modifier is
                // lost, but at least the character lands.
                await text.inject(text: k)
            } else {
                NSLog("EventInjector: unresolvable key %@ mod %@", k, mod.joined(separator: ","))
            }
        case let .mod(m, state):
            text.hold(m, down: state == .down)
```

`releaseAll()` を:

```swift
    func releaseAll() {
        if leftDown { handleMouse(.btn(button: .left, state: .up)) }
        if rightDown { handleMouse(.btn(button: .right, state: .up)) }
        text.releaseHeld()
        position = nil
        text.restoreInputSourceNow()
    }
```

- [ ] **Step 7: ビルドとテスト**

Run: `cd mac-companion && swift build && swift test`
Expected: ビルド成功、全 PASS

- [ ] **Step 8: Commit**

```bash
git add mac-companion
git commit -m "feat(mac): hold modifiers from mod messages and merge into key strokes"
```

---

### Task 4: `ShortcutRailState`（Android 純粋ロジック）

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/text/ShortcutRailState.kt`
- Test: `android-app/app/src/test/java/dev/eikichi/mactrackpad/text/ShortcutRailStateTest.kt`

**Interfaces:**
- Consumes: `Message.Mod`（Task 1）、`text.Modifier` enum（既存: `CMD("cmd"), CTRL("ctrl"), OPT("opt"), SHIFT("shift")`）
- Produces:
  ```kotlin
  class ShortcutRailState {
      val sticky: Set<Modifier>
      val held: Set<Modifier>
      fun tap(key: String): List<Message>
      fun tapModifier(m: Modifier): List<Message>
      fun longPressModifier(m: Modifier): List<Message>
      fun releaseAll(): List<Message>
  }
  ```

- [ ] **Step 1: 失敗するテスト**

```kotlin
package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutRailStateTest {
    @Test
    fun tapSendsKeyWithStickyThenClearsSticky() {
        val s = ShortcutRailState()
        assertTrue(s.tapModifier(Modifier.CMD).isEmpty())
        assertEquals(setOf(Modifier.CMD), s.sticky)
        assertEquals(listOf(Message.Key("tab", listOf("cmd"))), s.tap("tab"))
        assertTrue(s.sticky.isEmpty())
        assertEquals(listOf(Message.Key("tab", emptyList())), s.tap("tab"))
    }

    @Test
    fun tapModifierTogglesSticky() {
        val s = ShortcutRailState()
        s.tapModifier(Modifier.SHIFT); s.tapModifier(Modifier.SHIFT)
        assertTrue(s.sticky.isEmpty())
    }

    @Test
    fun longPressHoldsAndReleases() {
        val s = ShortcutRailState()
        assertEquals(listOf(Message.Mod("cmd", "d")), s.longPressModifier(Modifier.CMD))
        assertEquals(setOf(Modifier.CMD), s.held)
        // Held modifiers are physically down on the Mac, so they are NOT repeated in key.mod.
        assertEquals(listOf(Message.Key("tab", emptyList())), s.tap("tab"))
        assertEquals(listOf(Message.Mod("cmd", "u")), s.longPressModifier(Modifier.CMD))
        assertTrue(s.held.isEmpty())
    }

    @Test
    fun holdingClearsStickyForSameModifierAndIgnoresTapWhileHeld() {
        val s = ShortcutRailState()
        s.tapModifier(Modifier.CMD)
        s.longPressModifier(Modifier.CMD)
        assertTrue(s.sticky.isEmpty())
        assertTrue(s.tapModifier(Modifier.CMD).isEmpty())
        assertTrue(s.sticky.isEmpty())
        assertEquals(setOf(Modifier.CMD), s.held)
    }

    @Test
    fun stickyAndHeldCombine() {
        val s = ShortcutRailState()
        s.longPressModifier(Modifier.CMD)
        s.tapModifier(Modifier.SHIFT)
        assertEquals(listOf(Message.Key("tab", listOf("shift"))), s.tap("tab"))
    }

    @Test
    fun releaseAllEmitsUpForEachHeldInDeclarationOrderAndIsIdempotent() {
        val s = ShortcutRailState()
        s.longPressModifier(Modifier.SHIFT)
        s.longPressModifier(Modifier.CMD)
        assertEquals(listOf(Message.Mod("cmd", "u"), Message.Mod("shift", "u")), s.releaseAll())
        assertTrue(s.held.isEmpty())
        assertTrue(s.releaseAll().isEmpty())
    }
}
```

- [ ] **Step 2: 失敗を確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '*ShortcutRailStateTest*'`
Expected: コンパイルエラー

- [ ] **Step 3: 実装**

```kotlin
package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import java.util.EnumSet

/**
 * Pure state for the shortcut rail: `sticky` modifiers ride on the next key only (like
 * [KeyPanelState]); `held` modifiers are physically down on the Mac via `mod` messages until
 * long-pressed again or [releaseAll]. The UI mirrors both sets for button colors.
 */
class ShortcutRailState {
    private val stickySet: EnumSet<Modifier> = EnumSet.noneOf(Modifier::class.java)
    private val heldSet: EnumSet<Modifier> = EnumSet.noneOf(Modifier::class.java)

    val sticky: Set<Modifier> get() = stickySet.toSet()
    val held: Set<Modifier> get() = heldSet.toSet()

    /** Press [key] once with the sticky modifiers, then clear them. Held ones are merged by the Mac. */
    fun tap(key: String): List<Message> {
        val mods = stickySet.map { it.wire }
        stickySet.clear()
        return listOf(Message.Key(key, mods))
    }

    /** Toggle a sticky modifier. Ignored while that modifier is held. */
    fun tapModifier(m: Modifier): List<Message> {
        if (m in heldSet) return emptyList()
        if (!stickySet.remove(m)) stickySet.add(m)
        return emptyList()
    }

    /** Toggle hold. Entering hold also drops the sticky flag for the same modifier. */
    fun longPressModifier(m: Modifier): List<Message> {
        return if (heldSet.remove(m)) {
            listOf(Message.Mod(m.wire, "u"))
        } else {
            heldSet.add(m)
            stickySet.remove(m)
            listOf(Message.Mod(m.wire, "d"))
        }
    }

    /** Release every held modifier (rail closed by a safety hook, focus lost, disconnected). */
    fun releaseAll(): List<Message> {
        val out = heldSet.map { Message.Mod(it.wire, "u") }   // EnumSet iterates in declaration order
        heldSet.clear()
        return out
    }
}
```

- [ ] **Step 4: 成功を確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '*ShortcutRailStateTest*'`
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/text/ShortcutRailState.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/text/ShortcutRailStateTest.kt
git commit -m "feat(android): ShortcutRailState with sticky and held modifiers"
```

---

### Task 5: 音量ボタンモード、Settings、ViewModel 配線

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapper.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/settings/Settings.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt:51, 77-99, 125-129`
- Test: `android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapperTest.kt`

**Interfaces:**
- Produces: `enum class VolumeMode { MOUSE, APP_SWITCH }`（`gesture` パッケージ）、`VolumeButtonMapper.mode: VolumeMode`、`VolumeAction.Shortcut(val message: Message)`
- Produces: `Settings.railSide: String = "RIGHT"`（`"RIGHT"|"LEFT"`）、`Settings.volumeMode: String = "MOUSE"`（`"MOUSE"|"APP_SWITCH"`）
- Produces: `AppViewModel.holdReleaseRequests: SharedFlow<Unit>`（ウィンドウフォーカス喪失時に emit）

- [ ] **Step 1: 失敗するテスト**

`VolumeButtonMapperTest.kt` に import `dev.eikichi.mactrackpad.protocol.Message` を追加し、クラス末尾に:

```kotlin
    @Test
    fun appSwitchModeSendsCmdTabOnPressOnly() {
        val m = VolumeButtonMapper().apply { mode = VolumeMode.APP_SWITCH }
        val (c1, a1) = m.onKeyDown(UP, 0)
        assertTrue(c1)
        assertEquals(listOf(VolumeAction.Shortcut(Message.Key("tab", listOf("cmd")))), a1)
        assertFalse(m.isAnyDown)
        val (c2, a2) = m.onKeyDown(UP, 1)
        assertTrue(c2); assertTrue(a2.isEmpty())
        val (c3, a3) = m.onKeyUp(UP)
        assertTrue(c3); assertTrue(a3.isEmpty())
        val (_, a4) = m.onKeyDown(DOWN, 0)
        assertEquals(listOf(VolumeAction.Shortcut(Message.Key("tab", listOf("cmd", "shift")))), a4)
        assertTrue(m.onFocusLost().isEmpty())
    }

    @Test
    fun switchingToAppSwitchWhileHeldReleasesButton() {
        val m = VolumeButtonMapper()
        m.onKeyDown(UP, 0)
        m.mode = VolumeMode.APP_SWITCH
        assertFalse(m.isAnyDown)
    }
```

（2 つ目のテストは `mode` セッターで押下中ボタンを忘れることを確認する。解放メッセージは `onFocusLost` 経由と同じ扱いにせず、モード切替は設定画面でしか起きない = 既に `onVolumeFocusLost` で解放済みなので、ここでは状態クリアのみ。）

- [ ] **Step 2: 失敗を確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '*VolumeButtonMapperTest*'`
Expected: コンパイルエラー

- [ ] **Step 3: VolumeButtonMapper 実装**

ファイル全体を次に置き換え:

```kotlin
package dev.eikichi.mactrackpad.gesture

import android.view.KeyEvent
import dev.eikichi.mactrackpad.protocol.Message

enum class VolumeMode { MOUSE, APP_SWITCH }

sealed interface VolumeAction {
    data class Button(val button: String, val down: Boolean) : VolumeAction
    /** One-shot key message (APP_SWITCH mode). */
    data class Shortcut(val message: Message) : VolumeAction
}

/**
 * Pure mapping of hardware volume KeyEvents. MOUSE: press/release mouse buttons. APP_SWITCH:
 * volume up = ⌘Tab, volume down = ⌘⇧Tab, fired once per press. The Activity feeds
 * dispatchKeyEvent here; when this returns consumed=true it must swallow the event so the
 * system volume does not change. Only active while the app has focus.
 */
class VolumeButtonMapper(
    var upButton: String = "l",
    var downButton: String = "r",
) {
    private val down = HashMap<Int, String>() // keyCode → button currently held (MOUSE only)

    var mode: VolumeMode = VolumeMode.MOUSE
        set(v) { field = v; down.clear() }

    val isAnyDown: Boolean get() = down.isNotEmpty()

    private fun isVolume(keyCode: Int) = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    private fun buttonFor(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> upButton
        KeyEvent.KEYCODE_VOLUME_DOWN -> downButton
        else -> null
    }

    private fun shortcutFor(keyCode: Int): Message = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> Message.Key("tab", listOf("cmd"))
        else -> Message.Key("tab", listOf("cmd", "shift"))
    }

    fun onKeyDown(keyCode: Int, repeatCount: Int): Pair<Boolean, List<VolumeAction>> {
        if (!isVolume(keyCode)) return false to emptyList()
        if (mode == VolumeMode.APP_SWITCH) {
            return true to if (repeatCount == 0) listOf(VolumeAction.Shortcut(shortcutFor(keyCode))) else emptyList()
        }
        val b = buttonFor(keyCode)!!
        if (repeatCount == 0 && !down.containsKey(keyCode)) {
            down[keyCode] = b
            return true to listOf(VolumeAction.Button(b, true))
        }
        return true to emptyList()
    }

    fun onKeyUp(keyCode: Int): Pair<Boolean, List<VolumeAction>> {
        if (!isVolume(keyCode)) return false to emptyList()
        val held = down.remove(keyCode)
        return if (held != null) true to listOf(VolumeAction.Button(held, false))
        else true to emptyList()
    }

    fun onFocusLost(): List<VolumeAction> {
        if (down.isEmpty()) return emptyList()
        val out = down.values.map { VolumeAction.Button(it, false) }
        down.clear()
        return out
    }
}
```

- [ ] **Step 4: テスト成功を確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests '*VolumeButtonMapperTest*'`
Expected: PASS（既存テストも含めて）

- [ ] **Step 5: Settings に 2 キー追加**

`Settings.kt`:
- data class に `val railSide: String = "RIGHT",` と `val volumeMode: String = "MOUSE",` を `udpMove` の後に追加。
- `K` に `val railSide = stringPreferencesKey("railSide")`、`val volumeMode = stringPreferencesKey("volumeMode")`。
- `toSettings()` 内、`rawMode` の隣に:
  ```kotlin
        val rawSide = this[K.railSide] ?: defaults.railSide
        val rawVolume = this[K.volumeMode] ?: defaults.volumeMode
  ```
  コンストラクタ引数に:
  ```kotlin
            railSide = if (rawSide == "RIGHT" || rawSide == "LEFT") rawSide else "RIGHT",
            volumeMode = if (rawVolume == "MOUSE" || rawVolume == "APP_SWITCH") rawVolume else "MOUSE",
  ```
- `update` の末尾に `p[K.railSide] = s.railSide` と `p[K.volumeMode] = s.volumeMode`。

- [ ] **Step 6: AppViewModel 配線**

`AppViewModel.kt`:
- import 追加: `dev.eikichi.mactrackpad.gesture.VolumeMode`, `kotlinx.coroutines.flow.MutableSharedFlow`, `kotlinx.coroutines.flow.SharedFlow`, `kotlinx.coroutines.flow.asSharedFlow`
- `val volumeMapper = VolumeButtonMapper()` の直後:
  ```kotlin
    /** Emitted when the window loses focus so the trackpad screen releases held modifiers. */
    private val _holdReleaseRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val holdReleaseRequests: SharedFlow<Unit> = _holdReleaseRequests.asSharedFlow()
  ```
- `send(actions)` の `when` に:
  ```kotlin
            is VolumeAction.Shortcut -> connection.send(a.message)
  ```
- `onVolumeFocusLost()` の末尾に `_holdReleaseRequests.tryEmit(Unit)`。
- settings を collect している箇所（`volumeMapper.upButton = ...` の隣、125〜129 行付近）に:
  ```kotlin
                volumeMapper.mode = runCatching { VolumeMode.valueOf(it.volumeMode) }.getOrDefault(VolumeMode.MOUSE)
  ```

- [ ] **Step 7: 全ユニットテストとコンパイル**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest`
Expected: PASS

- [ ] **Step 8: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapper.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/settings/Settings.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/AppViewModel.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/gesture/VolumeButtonMapperTest.kt
git commit -m "feat(android): volume APP_SWITCH mode, rail settings, hold-release signal"
```

---

### Task 6: `ShortcutRail` コンポーザブルとトラックパッド画面への統合

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/ShortcutRail.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt:72-83`

**Interfaces:**
- Consumes: `ShortcutRailState`（Task 4）、`AppViewModel.holdReleaseRequests`、`Settings.railSide`（Task 5）
- Produces: `enum class RailSide { RIGHT, LEFT }`（`ui` パッケージ）、`@Composable fun ShortcutRail(state: ShortcutRailState, onSend: (Message) -> Unit, onStateChanged: () -> Unit, modifier)`、`@Composable fun RailHandle(held: Boolean, modifier)`
- `TrackpadScreen` 新規パラメータ: `railSide: RailSide = RailSide.RIGHT`, `holdReleaseRequests: Flow<Unit> = emptyFlow()`

UI テストは無い（Compose UI は手動テストで確認、Task 7 の manual-testing に記載）。このタスクの検証は `./gradlew :app:assembleDebug` の成功と、可能なら `installDebug` 後の目視。

- [ ] **Step 1: ShortcutRail.kt を作成**

```kotlin
package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardTab
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.SpaceBar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.text.ShortcutRailState
import dev.eikichi.mactrackpad.text.Modifier as KeyMod

enum class RailSide { RIGHT, LEFT }

/** Rail entries: a modifier (tap = sticky, long-press = hold) or a plain key (tap = press once). */
private sealed interface RailItem {
    data class Mod(val m: KeyMod, val label: String) : RailItem
    data class Key(val key: String, val label: String? = null, val icon: ImageVector? = null, val desc: String) : RailItem
}

private val railItems: List<RailItem> = listOf(
    RailItem.Mod(KeyMod.CMD, "⌘"),
    RailItem.Mod(KeyMod.SHIFT, "⇧"),
    RailItem.Mod(KeyMod.CTRL, "⌃"),
    RailItem.Mod(KeyMod.OPT, "⌥"),
    RailItem.Key("tab", icon = Icons.AutoMirrored.Outlined.KeyboardTab, desc = "Tab"),
    RailItem.Key("@", label = "@", desc = "@"),
    RailItem.Key("space", icon = Icons.Outlined.SpaceBar, desc = "Space"),
    RailItem.Key("esc", label = "esc", desc = "Esc"),
    RailItem.Key("left", icon = Icons.Outlined.ChevronLeft, desc = "左"),
    RailItem.Key("right", icon = Icons.Outlined.ChevronRight, desc = "右"),
)

/**
 * Vertical shortcut rail. [state] is owned by the caller (so safety hooks can release holds);
 * call [onStateChanged] after every mutation so the caller recomposes button colors.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShortcutRail(
    state: ShortcutRailState,
    onSend: (Message) -> Unit,
    onStateChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val cs = MaterialTheme.colorScheme

    fun emit(msgs: List<Message>) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        msgs.forEach(onSend)
        onStateChanged()
    }

    Surface(
        modifier = modifier.width(72.dp),
        color = cs.surfaceContainerHigh,
        shape = RoundedCornerShape(20.dp),
        tonalElevation = 3.dp,
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (item in railItems) when (item) {
                is RailItem.Mod -> {
                    val held = item.m in state.held
                    val sticky = item.m in state.sticky
                    val (bg, fg) = when {
                        held -> cs.primaryContainer to cs.onPrimaryContainer
                        sticky -> cs.secondaryContainer to cs.onSecondaryContainer
                        else -> cs.surfaceContainerHighest to cs.onSurface
                    }
                    RailButton(
                        bg = bg,
                        onClick = { emit(state.tapModifier(item.m)) },
                        onLongClick = { emit(state.longPressModifier(item.m)) },
                    ) {
                        Text(
                            item.label,
                            color = fg,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (held) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                }
                is RailItem.Key -> RailButton(
                    bg = cs.surfaceContainerHighest,
                    onClick = { emit(state.tap(item.key)) },
                    onLongClick = { emit(state.tap(item.key)) },
                ) {
                    if (item.icon != null) Icon(item.icon, contentDescription = item.desc, tint = cs.onSurface, modifier = Modifier.size(22.dp))
                    else Text(item.label!!, color = cs.onSurface, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailButton(
    bg: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The thin always-visible edge affordance; turns primary while a modifier is held. */
@Composable
fun RailHandle(held: Boolean, modifier: Modifier = Modifier) {
    val c = if (held) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    Box(modifier.width(4.dp).height(48.dp).clip(RoundedCornerShape(2.dp)).background(c))
}
```

- [ ] **Step 2: TrackpadScreen を拡張**

`TrackpadScreen.kt` に import を追加:

```kotlin
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.pointer.PointerId
import dev.eikichi.mactrackpad.text.ShortcutRailState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.math.abs
```

シグネチャに 2 パラメータ追加（`udpActive` の後）:

```kotlin
    railSide: RailSide = RailSide.RIGHT,
    holdReleaseRequests: Flow<Unit> = emptyFlow(),
```

`var keyboardOpen by rememberSaveable { ... }` の直後に状態と安全弁を追加:

```kotlin
    var railOpen by rememberSaveable { mutableStateOf(false) }
    val rail = remember { ShortcutRailState() }
    // Bumped after every rail mutation so held/sticky colors recompose (ShortcutRailState is plain).
    var railVersion by remember { mutableStateOf(0) }
    val heldAny = remember(railVersion) { rail.held.isNotEmpty() }

    fun releaseHolds() {
        val msgs = rail.releaseAll()
        if (msgs.isNotEmpty()) { msgs.forEach(onSend); railVersion++ }
    }

    // Safety hooks: keyboard toggled, disconnected, or window focus lost → nothing stays held on the Mac.
    LaunchedEffect(keyboardOpen) { releaseHolds() }
    LaunchedEffect(state) { if (state !is ConnectionState.Connected) { releaseHolds(); railOpen = false } }
    LaunchedEffect(holdReleaseRequests) { holdReleaseRequests.collect { releaseHolds() } }
```

`TrackpadTopBar(...)` の `onOpenSettings = onOpenSettings,` を:

```kotlin
            onOpenSettings = { releaseHolds(); railOpen = false; onOpenSettings() },
```

パッドの `Box` 内の既存 `pointerInput(Unit) { ... }` ブロック内で、`for (a in actions) when (a) { ... }` の部分をローカル関数に切り出す。`Column(` の直前（`fun stopInertia()` の後）に:

```kotlin
    fun dispatch(actions: List<TrackpadAction>) {
        for (a in actions) when (a) {
            is TrackpadAction.Move -> {
                val k = sensitivity / density.density
                onMove(a.dx * k, a.dy * k)
            }
            is TrackpadAction.Click -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onSend(Message.Click(a.button, a.count))
            }
            is TrackpadAction.Scroll -> {
                stopInertia()
                val k = sensitivity / density.density
                val s = if (scrollInvert) -1f else 1f
                onSend(Message.Scr(a.dx * k * s, a.dy * k * s))
            }
            is TrackpadAction.ButtonDown -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onSend(Message.Btn(a.button, "d"))
            }
            is TrackpadAction.ButtonUp -> onSend(Message.Btn(a.button, "u"))
            is TrackpadAction.Zoom -> {
                stopInertia()
                onSend(Message.Zoom(a.scale))
            }
            is TrackpadAction.Fling -> {
                val k = sensitivity / density.density
                val s = if (scrollInvert) -1f else 1f
                inertiaJob?.cancel()
                inertia.start(a.vx * k * s, a.vy * k * s)
                inertiaJob = scope.launch {
                    while (inertia.isActive) {
                        inertia.tick()?.let { onSend(Message.Scr(it.first, it.second)) }
                        delay(16)
                    }
                }
            }
        }
    }
```

既存 pointerInput 内の `for (a in actions) when (a) { ... }` 全体を `dispatch(actions)` に置き換える。

パッド `Box` の modifier チェーンで、既存 `.pointerInput(Unit) { ... }` の**後ろ**（内側）にエッジ判定を追加する。Compose の Main パスでは内側の `pointerInput` が先にイベントを受け取り、消費したイベントは外側で `changedToDown()` / `positionChanged()` / `changedToUp()` が false になるので、既存ハンドラは黙って無視する:

```kotlin
                .pointerInput(railSide) {
                    // Edge-swipe to open the rail. A finger that lands within `strip` of the rail
                    // edge is held back (consumed, buffered) until it either travels `open` inward
                    // (→ open rail) or does something else (→ replay buffered events into the
                    // interpreter and stop consuming, so the outer handler takes over seamlessly).
                    val strip = 16.dp.toPx()
                    val open = 24.dp.toPx()
                    awaitPointerEventScope {
                        var pending: PointerId? = null
                        var startX = 0f
                        var startY = 0f
                        val buffered = mutableListOf<Triple<Float, Float, Long>>() // x, y, t (down first)
                        fun replay(id: Int) {
                            buffered.forEachIndexed { i, (x, y, t) ->
                                dispatch(if (i == 0) interpreter.onDown(id, x, y, t) else interpreter.onMove(id, x, y, t))
                            }
                            buffered.clear()
                        }
                        while (true) {
                            val ev = awaitPointerEvent()
                            val t = System.currentTimeMillis()
                            val id = pending
                            if (id == null) {
                                val c = ev.changes.singleOrNull() ?: continue
                                if (!c.changedToDown()) continue
                                val inStrip = if (railSide == RailSide.RIGHT) c.position.x >= size.width - strip else c.position.x <= strip
                                if (!inStrip) continue
                                pending = c.id; startX = c.position.x; startY = c.position.y
                                buffered += Triple(c.position.x, c.position.y, t)
                                c.consume()
                                continue
                            }
                            val c = ev.changes.firstOrNull { it.id == id }
                            val otherFinger = ev.changes.any { it.id != id && it.pressed }
                            if (c == null || otherFinger) {
                                // Hand back: replay what we swallowed, let the outer handler see the rest.
                                replay(id.value.toInt()); pending = null; continue
                            }
                            if (c.changedToUp()) {
                                replay(id.value.toInt())
                                dispatch(interpreter.onUp(id.value.toInt(), c.position.x, c.position.y, t))
                                c.consume(); pending = null; continue
                            }
                            val inward = if (railSide == RailSide.RIGHT) startX - c.position.x else c.position.x - startX
                            val dy = abs(c.position.y - startY)
                            when {
                                inward >= open && inward > dy -> {
                                    c.consume(); buffered.clear(); pending = null
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    railOpen = true
                                }
                                dy >= open || inward <= -open -> {
                                    // Clearly a pad gesture. Replay including this move, then release.
                                    buffered += Triple(c.position.x, c.position.y, t)
                                    replay(id.value.toInt()); c.consume(); pending = null
                                }
                                else -> { buffered += Triple(c.position.x, c.position.y, t); c.consume() }
                            }
                        }
                    }
                },
```

パッド `Box` の中身（`PadHint(...)` の後）に追加:

```kotlin
            RailHandle(
                held = heldAny,
                modifier = Modifier
                    .align(if (railSide == RailSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 6.dp),
            )
            if (railOpen) {
                // Scrim: swallow every pad event while the rail is open; a tap outside closes it
                // unless a modifier is held (closing would orphan the hold).
                Box(
                    Modifier.fillMaxSize().pointerInput(heldAny) {
                        awaitPointerEventScope {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val tapUp = ev.changes.size == 1 && ev.changes[0].changedToUp()
                                ev.changes.forEach { it.consume() }
                                if (tapUp && !heldAny) railOpen = false
                            }
                        }
                    },
                )
            }
            AnimatedVisibility(
                visible = railOpen,
                modifier = Modifier
                    .align(if (railSide == RailSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(8.dp),
                enter = slideInHorizontally { if (railSide == RailSide.RIGHT) it else -it } + fadeIn(),
                exit = slideOutHorizontally { if (railSide == RailSide.RIGHT) it else -it } + fadeOut(),
            ) {
                ShortcutRail(state = rail, onSend = onSend, onStateChanged = { railVersion++ })
            }
```

- [ ] **Step 3: MainActivity で配線**

`MainActivity.kt` の `TrackpadScreen(` 呼び出しに引数追加（`udpActive = udpActive,` の後）:

```kotlin
                            railSide = runCatching { RailSide.valueOf(settings.railSide) }.getOrDefault(RailSide.RIGHT),
                            holdReleaseRequests = vm.holdReleaseRequests,
```

import `dev.eikichi.mactrackpad.ui.RailSide` を追加。

- [ ] **Step 4: ビルド**

Run: `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: 実機/エミュレータで目視（可能な場合）**

Run: `cd android-app && ./gradlew :app:installDebug`
確認: 右端スワイプで帯が出る、端で止めた指はカーソル移動になる、⌘ 長押しで primary 色、帯外タップで閉じる（⌘ ホールド中は閉じない）。

- [ ] **Step 6: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/ShortcutRail.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/MainActivity.kt
git commit -m "feat(android): edge-swipe shortcut rail with held modifiers"
```

---

### Task 7: 設定画面、PadHint、ドキュメント

**Files:**
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/SettingsScreen.kt:107-109, 115-134`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadChrome.kt:143-147`
- Modify: `README.md`, `docs/manual-testing.md`

**Interfaces:**
- Consumes: `Settings.railSide`, `Settings.volumeMode`（Task 5）、`RailSide`（Task 6）、`VolumeMode`（Task 5）

- [ ] **Step 1: 音量スイッチをモード依存にする**

`SettingsScreen.kt` の「音量ボタンの左右を入れ替え」`SettingSwitch` を `if (settings.volumeMode == VolumeMode.MOUSE.name) { ... }` で囲む。import `dev.eikichi.mactrackpad.gesture.VolumeMode` を追加。

- [ ] **Step 2: 「ショートカット帯」グループを追加**

`SettingsGroup("テキスト送信")` の直前に追加:

```kotlin
            SettingsGroup("ショートカット帯") {
                SettingRow(Icons.Outlined.SwapHoriz, "帯を出す側", null) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        RailSide.entries.forEachIndexed { i, s ->
                            SegmentedButton(
                                selected = settings.railSide == s.name,
                                onClick = { onUpdate { it.copy(railSide = s.name) } },
                                shape = SegmentedButtonDefaults.itemShape(i, RailSide.entries.size),
                            ) { Text(if (s == RailSide.RIGHT) "右端" else "左端") }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "パッドの端から内側へスワイプすると出ます。修飾キーは長押しで押したままにできます",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SettingRow(Icons.Outlined.VolumeUp, "音量ボタンの役割", null) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        VolumeMode.entries.forEachIndexed { i, m ->
                            SegmentedButton(
                                selected = settings.volumeMode == m.name,
                                onClick = { onUpdate { it.copy(volumeMode = m.name) } },
                                shape = SegmentedButtonDefaults.itemShape(i, VolumeMode.entries.size),
                            ) { Text(if (m == VolumeMode.MOUSE) "マウスボタン" else "アプリ切替") }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (settings.volumeMode == VolumeMode.MOUSE.name) "押している間クリック。ドラッグにも使えます"
                        else "UP = ⌘Tab / DOWN = ⌘⇧Tab を 1 回送ります",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
```

import に `androidx.compose.material.icons.outlined.SwapHoriz` を追加（`RailSide` は同じ `ui` パッケージ）。

- [ ] **Step 3: PadHint に 1 項目**

`TrackpadChrome.kt` の `PadHint` 内、`HintItem("ピンチ", "ズーム")` の後に:

```kotlin
        HintItem("端スワイプ", "ショートカット")
```

- [ ] **Step 4: ビルド**

Run: `cd android-app && ./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: ドキュメント**

`README.md` の「## ピンチズームと UDP について」の前に追加:

```markdown
## ショートカット帯

トラックパッドの右端（設定で左端）から内側へスワイプすると、⌘ ⇧ ⌃ ⌥ / Tab @ Space Esc ← → の帯が出ます。修飾キーは長押しで「押したまま」になり（Mac 側で実際に押下状態）、もう一度長押しで離します。キーボードパネルの開閉、設定画面、アプリが背面に回る、切断、のいずれでも全て解放されます。

`@` は Mac の現在のキーボードレイアウトで解決します。JIS 配列では ⌘@ が「次のウインドウを操作対象にする」になります。ABC/US 配列では ⇧2 扱いになるため効きません。

設定「音量ボタンの役割」を「アプリ切替」にすると、音量↑ = ⌘Tab、音量↓ = ⌘⇧Tab を 1 回送ります（マウスボタンとしては使えなくなります）。
```

`docs/manual-testing.md` 末尾に追加:

```markdown
## ショートカット帯（両側を更新した状態で）

1. 右端から内側へスワイプ → 帯が出る。帯の外をタップ → 閉じる。右端で指を止めたあと動かす → 通常のカーソル移動になる。右端をタップ → クリックになる
2. ⌘ を長押し（帯のボタンが強調色、ハンドル線が青） → Tab を数回タップ → Mac のアプリスイッチャーが巡回 → ⌘ を長押し → 選択したアプリに切り替わる
3. ⌘ 長押し → ⇧ 長押し → Tab で逆順に巡回
4. ⌘ 長押し → @ タップ → 同一アプリ内のウインドウが切り替わる（JIS 配列の Mac）
5. ⌘ タップ（スティッキー、別の色）→ Space → Spotlight が開き、⌘ の色が戻る
6. ⌘ ホールド中に次を行い、その後 Mac のメモで文字入力が正常（⌘ が残っていない）: キーボードボタンを押す / 設定を開く / ホームに戻る / Mac 側 Companion を終了
7. 設定 → 音量ボタンの役割 = アプリ切替 → 音量↑ で ⌘Tab、音量↓ で ⌘⇧Tab、長押ししても連打されない。「左右を入れ替え」スイッチが消えている
8. 設定 → 帯を出す側 = 左端 → 左端スワイプで出る、右端では出ない
```

- [ ] **Step 6: Commit**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/SettingsScreen.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadChrome.kt README.md docs/manual-testing.md
git commit -m "feat(android): shortcut rail settings, pad hint, docs"
```

---

## Self-Review

- **Spec coverage**: 2.1 エッジハンドル/判定 → Task 6。2.2 帯と 10 ボタン → Task 6。2.3 操作表 → Task 4 + 6。2.4 安全弁（キーボード開閉・設定・フォーカス喪失・切断・Mac close）→ Task 6 + Task 3 の `releaseAll`。2.5 音量 → Task 5。2.6 設定画面 → Task 7。3 プロトコル → Task 1, 2。4 Mac（`@` フォールバック含む）→ Task 3。5 Android → Task 4〜6。6 テスト → 各タスク、手動は Task 7。
- **仕様からの小さな逸脱**: Mac 側で `s` が `d|u` 以外の `mod` は、他メッセージと同じくデコード失敗（protocol エラー）として扱う。未知の `m` は仕様どおり破棄＋ログ。
- **型整合**: `Message.Mod(m, s)` / `Message.mod(m:, state:)`、`ShortcutRailState` の 4 メソッド、`VolumeMode`、`RailSide`、`holdReleaseRequests` の名前はタスク間で一致している。
