# Phase 3: キーボード（IME テキスト + 特殊キー + Mac 側 TextInjector）実装計画

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Android のシステム IME（フリック入力など）で確定した文字列と、特殊キー/ショートカットを Mac に注入できるようにする。

**Architecture:** Android 側は純粋ロジック `CommitTracker`（`TextFieldValue` の変化から「確定した差分」と「削除」を抽出）と `KeyPanelState`（Cmd/Ctrl/Opt/Shift のスティッキー修飾 + 特殊キー → `key` メッセージ）を UI から分離し、`TrackpadScreen` の下部に折りたたみパネル（特殊キーツールバー・テキスト欄・ライブ/まとめ切替）を追加する。Mac 側は `TrackpadCore` に純粋な `KeyMap`（キー名/1文字 + 修飾 → 仮想キーコード + `CGEventFlags`）と `TextSegmenter`（文字列 → 改行区切り + UTF-16 20 単位チャンク）を置き、`TrackpadCompanion` の `TextInjector`（入力ソース ABC 切替モード / クリップボードモードの 2 モード）と `EventInjector` の `.txt`/`.key` 処理で注入する。

**Tech Stack:** Kotlin 2.3 / Jetpack Compose (material3, `TextFieldValue`) / JUnit4（Android）。Swift 6 / CoreGraphics `CGEvent` keyboard / Carbon `TIS*` API / AppKit `NSPasteboard`（Mac）。プロトコルは Phase 1 の `txt` / `key` をそのまま使う（新メッセージなし）。

**Spec:** `docs/superpowers/specs/2026-09-12-android-mac-trackpad-design.md`（§3 protocol `txt`/`key`、§4.1 KeyMap、§4.2 App メニュー「テキスト注入モード切替」/ TextInjector、§5.1 CommitTracker、§5.2 TrackpadScreen 下部パネル・特殊キー・テキスト送信 2 モード、§9 リスク「入力ソース切替直後の注入が欠ける」）

## Global Constraints

- ブランチは `main` から切る（SDD スキルが worktree/branch を用意）。マージ先は `main`。
- プロトコルに新メッセージは追加しない。`txt {s}` と `key {k, mod:[...]}` のみ使う。`k` は `enter, backspace, delete, tab, esc, up, down, left, right, space` または 1 文字、`mod` は `cmd, ctrl, opt, shift`（`protocol/PROTOCOL.md` のまま）。
- Android/Mac の `Message` 型は変更しない（`Message.Txt(s)`, `Message.Key(k, mod)` / `.txt(String)`, `.key(k:mod:)` は Phase 1 で定義済み、fixtures `protocol/fixtures/txt.json`, `key.json` あり）。
- 既存の公開シグネチャを壊さない：`TrackpadScreen(state, hostName, sensitivity, onMove, onSend, onUnpair, suppressTaps)` は引数を末尾に追加するだけ。`EventInjector.handle(_:)` は **`async` に変更する**（呼び出し側 `Session.run` は既に `await injector.handle(m)` なので互換）。
- Mac 側 TextInjector のデフォルトは **A. 入力ソース切替（ABC）**、代替は **B. クリップボード**。切替はメニューバーの Picker、`UserDefaults` キー `textInjectionMode`（値 `"inputSource"` / `"clipboard"`）。
- 入力ソース切替後の待ち時間は定数 `switchSettleMs = 60`、注入後の入力ソース復帰は **300 ms のアイドル後**（連続送信で毎回切り替えて欠けるのを防ぐ）。実機で欠けるなら定数を伸ばす（§9）。
- `CGEventKeyboardSetUnicodeString` は 1 イベント最大 20 UTF-16 単位でチャンクする。サロゲートペアを分断しない。`\n` は `Enter` キー押下として注入する（Unicode 文字列で改行を送ると Enter にならないアプリがあるため）。
- `key` で `k` が 1 文字かつ `mod` が空の場合は `txt` と同じ経路（Unicode 注入）で扱う（IME 状態に依存せず必ずその文字が入るように）。`mod` 付きの 1 文字は US 配列の仮想キーコードで送る。`KeyMap` が解決できないキーは無視（ログのみ）。
- Android のテキスト送信モードは `ライブ`（確定ごと送信）と `まとめ`（送信ボタン）。Phase 3 では `rememberSaveable` で画面内保持のみ（DataStore 永続化は Phase 5 の設定画面）。
- 修飾キー（Cmd/Ctrl/Opt/Shift）はスティッキー：ON にして次のキー（特殊キー or 1 文字）に付与したら自動 OFF。修飾が ON の間に IME からの確定テキストが来たら、**1 文字ならその文字を `key` として修飾付きで送り**、2 文字以上なら修飾を無視して `txt` で送る（どちらも修飾は解除）。
- テキスト欄にフォーカスがある間もトラックパッド領域は残す（`adjustResize` は Manifest 済み。`Modifier.imePadding()` を使う）。テキスト欄フォーカス中もボリュームボタンは従来通り。
- Swift/Kotlin ともテスト出力は pristine（警告なし）。
- ビルド/テスト：Mac `cd mac-companion && swift build && swift test`、Android `cd android-app && ./gradlew :app:testDebugUnitTest`。実機は `./gradlew :app:installDebug`、Mac は `scripts/bundle-app.sh`。
- コミットメッセージ末尾に付ける：
  ```
  Co-Authored-By: Claude Fable 5.1 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01JfyZCAejPeSyMX3NTzfJTU
  ```
- **実機テスト時の注意（既知）**：mac-companion は ad-hoc 署名のため再ビルドするたびにアクセシビリティ権限が無効化される。再ビルド後は `tccutil reset Accessibility dev.eikichi.mactrackpad.companion` → アプリ再起動 → 権限付け直しが必要。

## File Structure（Phase 3 で触るもの）

```
mac-companion/Sources/TrackpadCore/
  KeyMap.swift                         （新規: キー名/文字+修飾 → KeyStroke(keyCode, flags) 純粋関数）
  TextSegmenter.swift                  （新規: 文字列 → [.text(chunk) | .newline] 純粋関数）
mac-companion/Tests/TrackpadCoreTests/
  KeyMapTests.swift                    （新規）
  TextSegmenterTests.swift             （新規）
mac-companion/Sources/TrackpadCompanion/
  TextInjector.swift                   （新規: @MainActor、2 モード、入力ソース切替・復帰、クリップボード退避/復元）
  EventInjector.swift                  （拡張: handle を async 化、.txt/.key を TextInjector / キーイベントに振り分け）
  AppState.swift                       （拡張: textInjectionMode を UserDefaults 永続化）
  CompanionApp.swift                   （拡張: メニューに「テキスト注入」Picker、Server へモード伝播）
  Server.swift                         （拡張: setTextInjectionMode を EventInjector へ転送）

android-app/app/src/main/java/dev/eikichi/mactrackpad/
  text/CommitTracker.kt                （新規: 純粋。TextFieldValue 変化 → 確定差分/削除、欄クリア判定）
  text/KeyPanelState.kt                （新規: 純粋。スティッキー修飾 + 特殊キー → Message.Key、確定テキストの振り分け）
  ui/KeyboardPanel.kt                  （新規: Compose。ツールバー + テキスト欄 + モード切替）
  ui/TrackpadScreen.kt                 （拡張: ヘッダにキーボード開閉ボタン、下部に KeyboardPanel）
android-app/app/src/test/java/dev/eikichi/mactrackpad/
  text/CommitTrackerTest.kt            （新規）
  text/KeyPanelStateTest.kt            （新規）
docs/manual-testing.md                 （Phase 3 チェックリスト追記）
README.md                              （進捗更新）
```

---

### Task 1: `KeyMap`（Mac、純粋）

キー名 / 1 文字 + 修飾リストを macOS 仮想キーコードと `CGEventFlags` に変換する。US（ANSI）配列固定。

**Files:**
- Create: `mac-companion/Sources/TrackpadCore/KeyMap.swift`
- Create: `mac-companion/Tests/TrackpadCoreTests/KeyMapTests.swift`

**Interfaces:**
- Produces:
  ```swift
  public struct KeyStroke: Equatable, Sendable {
      public let keyCode: UInt16          // CGKeyCode
      public let flags: CGEventFlags
  }
  public enum KeyMap {
      /// nil = 解決できない（未知のキー名、US 配列にない文字）
      public static func resolve(k: String, mod: [String]) -> KeyStroke?
      public static func flags(for mod: [String]) -> CGEventFlags   // 未知の修飾名は無視
  }
  ```
- 仮想キーコード（ANSI）：`enter`=36, `backspace`=51, `delete`=117（Forward Delete）, `tab`=48, `esc`=53, `up`=126, `down`=125, `left`=123, `right`=124, `space`=49。
  文字：a=0 s=1 d=2 f=3 h=4 g=5 z=6 x=7 c=8 v=9 b=11 q=12 w=13 e=14 r=15 y=16 t=17 1=18 2=19 3=20 4=21 6=22 5=23 `=`=24 9=25 7=26 `-`=27 8=28 0=29 `]`=30 o=31 u=32 `[`=33 i=34 p=35 l=37 j=38 `'`=39 k=40 `;`=41 `\`=42 `,`=43 `/`=44 n=45 m=46 `.`=47 `` ` ``=50。大文字 A〜Z は小文字と同じコードで `shift` を付ける。
- 修飾：`cmd`→`.maskCommand`, `ctrl`→`.maskControl`, `opt`→`.maskAlternate`, `shift`→`.maskShift`。

- [ ] **Step 1: 失敗するテストを書く**

```swift
// mac-companion/Tests/TrackpadCoreTests/KeyMapTests.swift
import XCTest
import CoreGraphics
@testable import TrackpadCore

final class KeyMapTests: XCTestCase {
    func testNamedKeys() {
        XCTAssertEqual(KeyMap.resolve(k: "enter", mod: [])?.keyCode, 36)
        XCTAssertEqual(KeyMap.resolve(k: "backspace", mod: [])?.keyCode, 51)
        XCTAssertEqual(KeyMap.resolve(k: "delete", mod: [])?.keyCode, 117)
        XCTAssertEqual(KeyMap.resolve(k: "tab", mod: [])?.keyCode, 48)
        XCTAssertEqual(KeyMap.resolve(k: "esc", mod: [])?.keyCode, 53)
        XCTAssertEqual(KeyMap.resolve(k: "up", mod: [])?.keyCode, 126)
        XCTAssertEqual(KeyMap.resolve(k: "down", mod: [])?.keyCode, 125)
        XCTAssertEqual(KeyMap.resolve(k: "left", mod: [])?.keyCode, 123)
        XCTAssertEqual(KeyMap.resolve(k: "right", mod: [])?.keyCode, 124)
        XCTAssertEqual(KeyMap.resolve(k: "space", mod: [])?.keyCode, 49)
    }

    func testLetterWithCommand() {
        let s = KeyMap.resolve(k: "c", mod: ["cmd"])
        XCTAssertEqual(s?.keyCode, 8)
        XCTAssertEqual(s?.flags, .maskCommand)
    }

    func testUppercaseAddsShift() {
        let s = KeyMap.resolve(k: "A", mod: [])
        XCTAssertEqual(s?.keyCode, 0)
        XCTAssertEqual(s?.flags, .maskShift)
    }

    func testAllModifiersCombine() {
        let f = KeyMap.flags(for: ["cmd", "ctrl", "opt", "shift", "bogus"])
        XCTAssertEqual(f, [.maskCommand, .maskControl, .maskAlternate, .maskShift])
    }

    func testUnknownReturnsNil() {
        XCTAssertNil(KeyMap.resolve(k: "f13", mod: []))
        XCTAssertNil(KeyMap.resolve(k: "あ", mod: ["cmd"]))
        XCTAssertNil(KeyMap.resolve(k: "", mod: []))
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd mac-companion && swift test --filter KeyMapTests`
Expected: コンパイルエラー（`KeyMap` 未定義）

- [ ] **Step 3: 実装**

```swift
// mac-companion/Sources/TrackpadCore/KeyMap.swift
import CoreGraphics

public struct KeyStroke: Equatable, Sendable {
    public let keyCode: UInt16
    public let flags: CGEventFlags
    public init(keyCode: UInt16, flags: CGEventFlags) { self.keyCode = keyCode; self.flags = flags }
}

/// Maps protocol `key` names / single characters + modifier names to ANSI (US) virtual key codes.
public enum KeyMap {
    private static let named: [String: UInt16] = [
        "enter": 36, "backspace": 51, "delete": 117, "tab": 48, "esc": 53,
        "up": 126, "down": 125, "left": 123, "right": 124, "space": 49,
    ]

    private static let chars: [Character: UInt16] = [
        "a": 0, "s": 1, "d": 2, "f": 3, "h": 4, "g": 5, "z": 6, "x": 7, "c": 8, "v": 9,
        "b": 11, "q": 12, "w": 13, "e": 14, "r": 15, "y": 16, "t": 17,
        "1": 18, "2": 19, "3": 20, "4": 21, "6": 22, "5": 23, "=": 24, "9": 25, "7": 26,
        "-": 27, "8": 28, "0": 29, "]": 30, "o": 31, "u": 32, "[": 33, "i": 34, "p": 35,
        "l": 37, "j": 38, "'": 39, "k": 40, ";": 41, "\\": 42, ",": 43, "/": 44,
        "n": 45, "m": 46, ".": 47, "`": 50,
    ]

    public static func flags(for mod: [String]) -> CGEventFlags {
        var f: CGEventFlags = []
        for m in mod {
            switch m {
            case "cmd": f.insert(.maskCommand)
            case "ctrl": f.insert(.maskControl)
            case "opt": f.insert(.maskAlternate)
            case "shift": f.insert(.maskShift)
            default: break
            }
        }
        return f
    }

    public static func resolve(k: String, mod: [String]) -> KeyStroke? {
        var f = flags(for: mod)
        if let code = named[k] { return KeyStroke(keyCode: code, flags: f) }
        guard k.count == 1, let ch = k.first else { return nil }
        if ch.isUppercase, let code = chars[Character(ch.lowercased())] {
            f.insert(.maskShift)
            return KeyStroke(keyCode: code, flags: f)
        }
        guard let code = chars[ch] else { return nil }
        return KeyStroke(keyCode: code, flags: f)
    }
}
```

- [ ] **Step 4: テストが通ることを確認**

Run: `cd mac-companion && swift test --filter KeyMapTests`
Expected: 5 tests PASS、警告なし

- [ ] **Step 5: コミット**

```bash
git add mac-companion/Sources/TrackpadCore/KeyMap.swift mac-companion/Tests/TrackpadCoreTests/KeyMapTests.swift
git commit -m "feat(mac): KeyMap resolves key names and characters to virtual key codes"
```

---

### Task 2: `TextSegmenter`（Mac、純粋）

注入する文字列を「改行」と「最大 20 UTF-16 単位のテキストチャンク」に分ける。サロゲートペア（絵文字など）を分断しない。

**Files:**
- Create: `mac-companion/Sources/TrackpadCore/TextSegmenter.swift`
- Create: `mac-companion/Tests/TrackpadCoreTests/TextSegmenterTests.swift`

**Interfaces:**
- Produces:
  ```swift
  public enum TextSegment: Equatable, Sendable { case text(String), newline }
  public enum TextSegmenter {
      public static let maxUnits = 20
      /// "\r\n" と "\r" は "\n" と同じく .newline。空文字列は []。
      public static func segments(_ s: String, maxUnits: Int = maxUnits) -> [TextSegment]
  }
  ```

- [ ] **Step 1: 失敗するテストを書く**

```swift
// mac-companion/Tests/TrackpadCoreTests/TextSegmenterTests.swift
import XCTest
@testable import TrackpadCore

final class TextSegmenterTests: XCTestCase {
    func testShortStringIsOneChunk() {
        XCTAssertEqual(TextSegmenter.segments("こんにちは"), [.text("こんにちは")])
    }

    func testEmptyIsEmpty() {
        XCTAssertEqual(TextSegmenter.segments(""), [])
    }

    func testNewlinesBecomeSegments() {
        XCTAssertEqual(TextSegmenter.segments("a\nb\r\nc\r"),
                       [.text("a"), .newline, .text("b"), .newline, .text("c"), .newline])
    }

    func testChunksByUtf16Units() {
        let s = String(repeating: "x", count: 45)
        let segs = TextSegmenter.segments(s)
        XCTAssertEqual(segs.count, 3)
        XCTAssertEqual(segs[0], .text(String(repeating: "x", count: 20)))
        XCTAssertEqual(segs[2], .text(String(repeating: "x", count: 5)))
    }

    func testSurrogatePairsAreNotSplit() {
        // 😀 is 2 UTF-16 units. 19 'x' + 😀 = 21 units → the emoji must move to the next chunk.
        let s = String(repeating: "x", count: 19) + "😀"
        let segs = TextSegmenter.segments(s)
        XCTAssertEqual(segs, [.text(String(repeating: "x", count: 19)), .text("😀")])
    }

    func testSegmentsRoundTrip() {
        let s = "line1\nline2 with 絵文字😀 and more text than twenty units\n"
        let joined = TextSegmenter.segments(s).map { seg -> String in
            if case let .text(t) = seg { return t } else { return "\n" }
        }.joined()
        XCTAssertEqual(joined, s)
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd mac-companion && swift test --filter TextSegmenterTests`
Expected: コンパイルエラー（`TextSegmenter` 未定義）

- [ ] **Step 3: 実装**

```swift
// mac-companion/Sources/TrackpadCore/TextSegmenter.swift
public enum TextSegment: Equatable, Sendable {
    case text(String)
    case newline
}

/// Splits a string into newline markers and text chunks small enough for one
/// `CGEventKeyboardSetUnicodeString` call. Chunks never split a surrogate pair.
public enum TextSegmenter {
    public static let maxUnits = 20

    public static func segments(_ s: String, maxUnits: Int = maxUnits) -> [TextSegment] {
        var out: [TextSegment] = []
        var chunk = String.UnicodeScalarView()
        var units = 0

        func flush() {
            if !chunk.isEmpty { out.append(.text(String(chunk))); chunk = .init(); units = 0 }
        }

        var scalars = s.unicodeScalars.makeIterator()
        var pending: Unicode.Scalar? = scalars.next()
        while let sc = pending {
            pending = scalars.next()
            if sc == "\r" {
                flush(); out.append(.newline)
                if pending == "\n" { pending = scalars.next() }   // treat CRLF as one newline
                continue
            }
            if sc == "\n" { flush(); out.append(.newline); continue }
            let w = sc.utf16.count
            if units + w > maxUnits { flush() }
            chunk.append(sc)
            units += w
        }
        flush()
        return out
    }
}
```

- [ ] **Step 4: テストが通ることを確認**

Run: `cd mac-companion && swift test --filter TextSegmenterTests`
Expected: 6 tests PASS、警告なし

- [ ] **Step 5: コミット**

```bash
git add mac-companion/Sources/TrackpadCore/TextSegmenter.swift mac-companion/Tests/TrackpadCoreTests/TextSegmenterTests.swift
git commit -m "feat(mac): TextSegmenter splits injected text into newline and 20-unit chunks"
```

---

### Task 3: `TextInjector`（Mac、2 モード）+ `EventInjector` の `.txt`/`.key` 対応 + メニュー切替

手動テスト対象（CGEvent / TIS / NSPasteboard は単体テスト不可）。ビルドが通り、`swift test` が pristine であることを確認する。

**Files:**
- Create: `mac-companion/Sources/TrackpadCompanion/TextInjector.swift`
- Modify: `mac-companion/Sources/TrackpadCompanion/EventInjector.swift`（`handle` を `async` に、`default` 分岐を `.txt`/`.key` 処理に）
- Modify: `mac-companion/Sources/TrackpadCompanion/AppState.swift`（`textInjectionMode`）
- Modify: `mac-companion/Sources/TrackpadCompanion/CompanionApp.swift`（Picker、`onChange` で Server へ）
- Modify: `mac-companion/Sources/TrackpadCompanion/Server.swift`（`setTextInjectionMode`）

**Interfaces:**
- Produces:
  ```swift
  enum TextInjectionMode: String, CaseIterable, Identifiable {
      case inputSource, clipboard
      var id: String { rawValue }
      var label: String   // "入力ソース切替 (ABC)" / "クリップボード経由"
  }
  @MainActor final class TextInjector {
      var mode: TextInjectionMode
      init(mode: TextInjectionMode)
      func inject(text: String) async          // TextSegmenter で分割し、.text はモード別注入、.newline は Enter キー
      func press(_ stroke: KeyStroke)          // keyDown + keyUp を CGEvent で post
      func restoreInputSourceNow()             // セッション終了時などに即時復帰
  }
  ```
  `EventInjector`:
  ```swift
  init(accelerationEnabled: Bool, textMode: TextInjectionMode)
  func setTextInjectionMode(_ m: TextInjectionMode)
  func handle(_ msg: Message) async
  func releaseAll()                            // 同期のまま（内部で同期ヘルパを呼ぶ）
  ```
  `Server`: `func setTextInjectionMode(_ m: TextInjectionMode)`（既存 `setAcceleration` と同じ形で MainActor へ転送）。
- Consumes: Task 1 `KeyMap.resolve` / `KeyStroke`、Task 2 `TextSegmenter.segments`。

- [ ] **Step 1: `Server.swift` の `setAcceleration` の実装形を確認する**

Run: `grep -n "setAcceleration" -A4 mac-companion/Sources/TrackpadCompanion/Server.swift`
Expected: `EventInjector` を保持していて `Task { @MainActor in injector.setAcceleration(on) }` のような転送がある。同じ形で `setTextInjectionMode` を追加する（Step 5）。`EventInjector(accelerationEnabled:)` の生成箇所も控えておく（Step 4 で `textMode:` を足す）。

- [ ] **Step 2: `TextInjector.swift` を作成**

```swift
// mac-companion/Sources/TrackpadCompanion/TextInjector.swift
import AppKit
import Carbon.HIToolbox
import CoreGraphics
import TrackpadCore

enum TextInjectionMode: String, CaseIterable, Identifiable {
    case inputSource, clipboard
    var id: String { rawValue }
    var label: String {
        switch self {
        case .inputSource: return "入力ソース切替 (ABC)"
        case .clipboard: return "クリップボード経由"
        }
    }
}

/// Injects Unicode text and key strokes. Text goes through one of two strategies:
///  A. switch the keyboard input source to ABC, post `CGEventKeyboardSetUnicodeString` chunks,
///     switch back after a short idle (so rapid live sends don't flap the input source);
///  B. put the text on the pasteboard, press Cmd+V, restore the previous string contents.
@MainActor
final class TextInjector {
    var mode: TextInjectionMode
    /// Time to let the input source switch settle before posting text.
    static let switchSettleMs = 60
    /// Idle time after the last injection before the original input source is restored.
    static let restoreIdleMs = 300
    /// Time after Cmd+V before the pasteboard is restored.
    static let pasteSettleMs = 150

    private var savedSource: TISInputSource?
    private var restoreTask: Task<Void, Never>?

    init(mode: TextInjectionMode) { self.mode = mode }

    // MARK: keys

    func press(_ stroke: KeyStroke) {
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: stroke.keyCode, keyDown: false) else { return }
        down.flags = stroke.flags
        up.flags = stroke.flags
        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)
    }

    // MARK: text

    func inject(text: String) async {
        let segments = TextSegmenter.segments(text)
        guard !segments.isEmpty else { return }
        switch mode {
        case .inputSource: await injectViaInputSource(segments)
        case .clipboard: await injectViaClipboard(segments)
        }
    }

    private func postUnicode(_ chunk: String) {
        let units = Array(chunk.utf16)
        guard let down = CGEvent(keyboardEventSource: nil, virtualKey: 0, keyDown: true),
              let up = CGEvent(keyboardEventSource: nil, virtualKey: 0, keyDown: false) else { return }
        units.withUnsafeBufferPointer { buf in
            down.keyboardSetUnicodeString(stringLength: buf.count, unicodeString: buf.baseAddress)
            up.keyboardSetUnicodeString(stringLength: buf.count, unicodeString: buf.baseAddress)
        }
        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)
    }

    private func pressEnter() { press(KeyStroke(keyCode: 36, flags: [])) }

    // MARK: A. input source switch

    private static func abcSource() -> TISInputSource? {
        for id in ["com.apple.keylayout.ABC", "com.apple.keylayout.US"] {
            let props: [CFString: Any] = [kTISPropertyInputSourceID: id]
            if let list = TISCreateInputSourceList(props as CFDictionary, false)?.takeRetainedValue() as? [TISInputSource],
               let src = list.first { return src }
        }
        return nil
    }

    private static func isAsciiLayout(_ src: TISInputSource) -> Bool {
        guard let ptr = TISGetInputSourceProperty(src, kTISPropertyInputSourceType) else { return false }
        let type = Unmanaged<CFString>.fromOpaque(ptr).takeUnretainedValue() as String
        return type == (kTISTypeKeyboardLayout as String)
    }

    private func injectViaInputSource(_ segments: [TextSegment]) async {
        restoreTask?.cancel()
        restoreTask = nil
        if savedSource == nil,
           let current = TISCopyCurrentKeyboardInputSource()?.takeRetainedValue(),
           !Self.isAsciiLayout(current),
           let abc = Self.abcSource() {
            savedSource = current
            TISSelectInputSource(abc)
            try? await Task.sleep(for: .milliseconds(Self.switchSettleMs))
        }
        for seg in segments {
            switch seg {
            case .text(let t): postUnicode(t)
            case .newline: pressEnter()
            }
        }
        scheduleRestore()
    }

    private func scheduleRestore() {
        guard savedSource != nil else { return }
        restoreTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(Self.restoreIdleMs))
            if Task.isCancelled { return }
            self?.restoreInputSourceNow()
        }
    }

    func restoreInputSourceNow() {
        restoreTask?.cancel()
        restoreTask = nil
        if let s = savedSource { TISSelectInputSource(s); savedSource = nil }
    }

    // MARK: B. clipboard

    private func injectViaClipboard(_ segments: [TextSegment]) async {
        let pb = NSPasteboard.general
        for seg in segments {
            switch seg {
            case .newline: pressEnter()
            case .text(let t):
                let previous = pb.string(forType: .string)
                pb.clearContents()
                pb.setString(t, forType: .string)
                press(KeyStroke(keyCode: 9, flags: .maskCommand))   // Cmd+V
                try? await Task.sleep(for: .milliseconds(Self.pasteSettleMs))
                pb.clearContents()
                if let previous { pb.setString(previous, forType: .string) }
            }
        }
    }
}
```

- [ ] **Step 3: `EventInjector.swift` を拡張**

`handle` を `async` にし、`default` 分岐を置き換える。`releaseAll` は `handle` を await せずに済むよう、マウス系を同期ヘルパ `handleMouse` に分離する。

```swift
// EventInjector.swift の変更点（該当箇所を置換）
@MainActor
final class EventInjector {
    private var math: PointerMath
    private let text: TextInjector
    // ... 既存のフィールド ...

    init(accelerationEnabled: Bool, textMode: TextInjectionMode) {
        math = PointerMath(accelerationEnabled: accelerationEnabled)
        text = TextInjector(mode: textMode)
    }

    func setAcceleration(_ on: Bool) { math.accelerationEnabled = on }
    func setTextInjectionMode(_ m: TextInjectionMode) { text.mode = m }

    func handle(_ msg: Message) async {
        switch msg {
        case let .txt(s):
            await text.inject(text: s)
        case let .key(k, mod):
            // A bare single character is injected as text so it lands regardless of the Mac's IME state.
            if mod.isEmpty, k.count == 1 {
                await text.inject(text: k)
            } else if let stroke = KeyMap.resolve(k: k, mod: mod) {
                text.press(stroke)
            } else {
                NSLog("EventInjector: unresolvable key %@ mod %@", k, mod.joined(separator: ","))
            }
        default:
            handleMouse(msg)
        }
    }

    /// Mouse/scroll injection (synchronous; also used by `releaseAll`).
    private func handleMouse(_ msg: Message) {
        switch msg {
        case let .mv(dx, dy): /* 既存の .mv 本体をそのまま */
        case let .click(button, count): /* 既存 */
        case let .btn(button, state): /* 既存 */
        case let .scr(dx, dy): /* 既存 */
        default: break // zoom/wakeDisplay arrive in later phases
        }
    }

    func releaseAll() {
        if leftDown { handleMouse(.btn(button: .left, state: .up)) }
        if rightDown { handleMouse(.btn(button: .right, state: .up)) }
        position = nil
        text.restoreInputSourceNow()
    }
}
```

「既存」と書いた分岐は現在の `handle` の中身を **そのまま** `handleMouse` に移す（コードを変えない）。`import Foundation` が無ければ `NSLog` のために追加（AppKit import 済みなので不要）。

- [ ] **Step 4: `AppState.swift` にモードを追加**

```swift
// AppState.swift の accelerationEnabled の直後に追加
    @Published var textInjectionMode: TextInjectionMode =
        TextInjectionMode(rawValue: UserDefaults.standard.string(forKey: "textInjectionMode") ?? "") ?? .inputSource {
        didSet { UserDefaults.standard.set(textInjectionMode.rawValue, forKey: "textInjectionMode") }
    }
```

- [ ] **Step 5: `Server.swift` を拡張**

`EventInjector(accelerationEnabled: ...)` の生成に `textMode: state.textInjectionMode` を追加し、`setAcceleration` と同じ形で以下を追加：

```swift
    func setTextInjectionMode(_ m: TextInjectionMode) {
        Task { @MainActor in self.injector.setTextInjectionMode(m) }
    }
```

（`injector` の保持の仕方が `setAcceleration` と同じであることを Step 1 の grep で確認したうえで、同じ書き方に揃える。）

- [ ] **Step 6: `CompanionApp.swift` にメニュー Picker を追加**

```swift
// CompanionApp.body の MenuBarExtra 内
            MenuContent(state: delegate.state)
                .onChange(of: delegate.state.accelerationEnabled) { _, on in delegate.server?.setAcceleration(on) }
                .onChange(of: delegate.state.textInjectionMode) { _, m in delegate.server?.setTextInjectionMode(m) }

// MenuContent.body の「カーソル加速」Toggle の直後
        Picker("テキスト注入", selection: $state.textInjectionMode) {
            ForEach(TextInjectionMode.allCases) { m in Text(m.label).tag(m) }
        }
```

- [ ] **Step 7: ビルドとテストが pristine で通ることを確認**

Run: `cd mac-companion && swift build 2>&1 | tail -5 && swift test 2>&1 | tail -5`
Expected: `Build complete!`、全テスト PASS、warning 0 件。Swift 6 strict concurrency で `TISInputSource` の Sendable 警告が出る場合は `savedSource` を `@MainActor` クラス内に閉じているので `nonisolated(unsafe)` は不要のはず。出たら `TISInputSource` を保持せず `kTISPropertyInputSourceID` の文字列を保存し、復帰時に `abcSource()` と同じ検索で再取得する方式に変える。

- [ ] **Step 8: コミット**

```bash
git add mac-companion/Sources/TrackpadCompanion/
git commit -m "feat(mac): inject txt/key via TextInjector (ABC input-source switch or clipboard)"
```

---

### Task 4: `CommitTracker`（Android、純粋）

`TextFieldValue` の変化（text と composition 範囲）から、Mac へ送るイベント列と「テキスト欄をクリアしてよいか」を計算する。ライブモード専用。

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/text/CommitTracker.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/text/CommitTrackerTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  sealed interface TextEvent {
      data class Text(val s: String) : TextEvent
      data class Backspace(val count: Int) : TextEvent
  }
  data class CommitResult(val events: List<TextEvent>, val clearField: Boolean)

  class CommitTracker {
      /**
       * text: 現在の欄の全文。compositionStart: IME 変換中の範囲の開始（変換中でなければ null）。
       * 「確定済み部分」= 変換範囲より前（変換中でなければ全文）。前回より伸びた分を Text、
       * 縮んだ分を Backspace として返す。変換中でなく欄が空でないとき clearField=true。
       */
      fun onChange(text: String, compositionStart: Int?): CommitResult
      /** 欄をクリアした後に呼ぶ（送信済み長さを 0 に戻す）。 */
      fun reset()
  }
  ```
- 仕様：内部に `sent: Int`（今の欄のうち Mac へ送った確定文字数、`String.length` = UTF-16 単位）を持つ。
  - `stable = if (compositionStart != null) text.substring(0, compositionStart) else text`
  - `stable.length > sent` → `Text(stable.substring(sent))`
  - `stable.length < sent` → `Backspace(sent - stable.length)`（送った確定文字を消した = Mac 側も消す）
  - 共通接頭辞が崩れている場合（`stable` の先頭 `min(sent, stable.length)` 文字が前回送った内容と違う）：前回送った内容を保持していないと判定できないので、`sentText: String` を保持して比較し、崩れていたら `Backspace(sent - commonPrefix)` + `Text(stable.substring(commonPrefix))` を返す。
  - `clearField = compositionStart == null && text.isNotEmpty()`。呼び出し側はこれを見て欄を空にし `reset()` を呼ぶ。
  - サロゲートペアの途中で `Backspace` を数えない：`count` は **コードポイント数**で数える（Mac の Backspace は 1 回で絵文字 1 つ消える）。

- [ ] **Step 1: 失敗するテストを書く**

```kotlin
// android-app/app/src/test/java/dev/eikichi/mactrackpad/text/CommitTrackerTest.kt
package dev.eikichi.mactrackpad.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommitTrackerTest {
    @Test
    fun composingTextIsNotSent() {
        val t = CommitTracker()
        val r = t.onChange("こんにちは", compositionStart = 0)
        assertEquals(emptyList<TextEvent>(), r.events)
        assertFalse(r.clearField)
    }

    @Test
    fun commitSendsTextAndAsksToClear() {
        val t = CommitTracker()
        t.onChange("こんにちは", compositionStart = 0)
        val r = t.onChange("こんにちは", compositionStart = null)
        assertEquals(listOf(TextEvent.Text("こんにちは")), r.events)
        assertTrue(r.clearField)
    }

    @Test
    fun commitFollowedByNewCompositionSendsOnlyStablePart() {
        val t = CommitTracker()
        t.onChange("こんにちは", compositionStart = 0)
        // IME committed "こんにちは" and immediately started composing "せ" in the same value
        val r = t.onChange("こんにちはせ", compositionStart = 5)
        assertEquals(listOf(TextEvent.Text("こんにちは")), r.events)
        assertFalse(r.clearField)
        // committing the rest sends only the new part
        val r2 = t.onChange("こんにちは世界", compositionStart = null)
        assertEquals(listOf(TextEvent.Text("世界")), r2.events)
        assertTrue(r2.clearField)
    }

    @Test
    fun resetForgetsSentLength() {
        val t = CommitTracker()
        t.onChange("ab", compositionStart = null)
        t.reset()
        val r = t.onChange("cd", compositionStart = null)
        assertEquals(listOf(TextEvent.Text("cd")), r.events)
    }

    @Test
    fun deletingSentTextEmitsBackspaces() {
        val t = CommitTracker()
        t.onChange("abc", compositionStart = 3)   // "abc" stable? no: composition covers nothing before 3
        // stable = "abc" (composition starts at 3, so everything before is committed)
        val r = t.onChange("a", compositionStart = null)
        assertEquals(listOf(TextEvent.Backspace(2)), r.events)
        assertTrue(r.clearField)
    }

    @Test
    fun backspaceCountsCodePoints() {
        val t = CommitTracker()
        t.onChange("a😀", compositionStart = null)   // sends "a😀"
        val r = t.onChange("", compositionStart = null)
        assertEquals(listOf(TextEvent.Backspace(2)), r.events)
        assertFalse(r.clearField)
    }

    @Test
    fun replacedPrefixIsCorrectedWithBackspaceThenText() {
        val t = CommitTracker()
        t.onChange("abc", compositionStart = null)
        val r = t.onChange("abX", compositionStart = null)
        assertEquals(listOf(TextEvent.Backspace(1), TextEvent.Text("X")), r.events)
    }

    @Test
    fun noChangeEmitsNothing() {
        val t = CommitTracker()
        t.onChange("abc", compositionStart = null)
        val r = t.onChange("abc", compositionStart = null)
        assertEquals(emptyList<TextEvent>(), r.events)
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.text.CommitTrackerTest' 2>&1 | tail -20`
Expected: コンパイルエラー（`CommitTracker` 未定義）

- [ ] **Step 3: 実装**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/text/CommitTracker.kt
package dev.eikichi.mactrackpad.text

sealed interface TextEvent {
    data class Text(val s: String) : TextEvent
    data class Backspace(val count: Int) : TextEvent
}

data class CommitResult(val events: List<TextEvent>, val clearField: Boolean)

/**
 * Turns successive text-field values (text + IME composition start) into the events needed to
 * mirror the committed part of the field on the Mac. Pure; `String.length` is in UTF-16 units,
 * backspace counts are in code points (one Mac backspace removes one code point/emoji).
 */
class CommitTracker {
    private var sentText: String = ""

    fun onChange(text: String, compositionStart: Int?): CommitResult {
        val stable = if (compositionStart != null) text.substring(0, compositionStart.coerceIn(0, text.length)) else text
        val common = commonPrefixLength(sentText, stable)
        val events = mutableListOf<TextEvent>()
        if (common < sentText.length) {
            val removed = sentText.substring(common)
            events += TextEvent.Backspace(removed.codePointCount(0, removed.length))
        }
        if (common < stable.length) events += TextEvent.Text(stable.substring(common))
        sentText = stable
        return CommitResult(events, clearField = compositionStart == null && text.isNotEmpty())
    }

    fun reset() { sentText = "" }

    private fun commonPrefixLength(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        // Don't split a surrogate pair.
        if (i in 1 until n && Character.isHighSurrogate(a[i - 1])) i--
        return i
    }
}
```

- [ ] **Step 4: テストが通ることを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.text.CommitTrackerTest' 2>&1 | tail -20`
Expected: BUILD SUCCESSFUL、8 tests PASS

- [ ] **Step 5: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/text/CommitTracker.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/text/CommitTrackerTest.kt
git commit -m "feat(android): CommitTracker extracts committed IME text and deletions"
```

---

### Task 5: `KeyPanelState`（Android、純粋）

スティッキー修飾キーと特殊キー押下、確定テキストの振り分けを行う純粋ステート。

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/text/KeyPanelState.kt`
- Create: `android-app/app/src/test/java/dev/eikichi/mactrackpad/text/KeyPanelStateTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  enum class Modifier(val wire: String) { CMD("cmd"), CTRL("ctrl"), OPT("opt"), SHIFT("shift") }

  class KeyPanelState {
      val active: Set<Modifier>                                  // 現在 ON の修飾（読み取り用）
      fun toggle(m: Modifier)                                    // ON/OFF 反転
      fun press(k: String): Message.Key                          // 特殊キー名 or 1 文字。active を mod に付けて返し、active をクリア
      /** 確定テキスト or txt を送るときの振り分け。修飾 ON かつ 1 コードポイントなら Key、それ以外は Txt。どちらも修飾をクリア。 */
      fun text(s: String): Message
      fun backspace(count: Int): List<Message.Key>               // Key("backspace") × count（修飾は付けない・クリアしない）
  }
  ```
- `mod` の順序は `cmd, ctrl, opt, shift` の enum 順に固定（テストしやすさのため）。

- [ ] **Step 1: 失敗するテストを書く**

```kotlin
// android-app/app/src/test/java/dev/eikichi/mactrackpad/text/KeyPanelStateTest.kt
package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyPanelStateTest {
    @Test
    fun pressWithoutModifiers() {
        val s = KeyPanelState()
        assertEquals(Message.Key("enter", emptyList()), s.press("enter"))
    }

    @Test
    fun stickyModifiersApplyOnceThenClear() {
        val s = KeyPanelState()
        s.toggle(Modifier.CMD)
        s.toggle(Modifier.SHIFT)
        assertEquals(setOf(Modifier.CMD, Modifier.SHIFT), s.active)
        assertEquals(Message.Key("z", listOf("cmd", "shift")), s.press("z"))
        assertTrue(s.active.isEmpty())
        assertEquals(Message.Key("z", emptyList()), s.press("z"))
    }

    @Test
    fun toggleTwiceTurnsOff() {
        val s = KeyPanelState()
        s.toggle(Modifier.CTRL); s.toggle(Modifier.CTRL)
        assertTrue(s.active.isEmpty())
    }

    @Test
    fun textWithoutModifiersIsTxt() {
        val s = KeyPanelState()
        assertEquals(Message.Txt("こんにちは"), s.text("こんにちは"))
    }

    @Test
    fun singleCharTextWithModifierBecomesKey() {
        val s = KeyPanelState()
        s.toggle(Modifier.CMD)
        assertEquals(Message.Key("c", listOf("cmd")), s.text("c"))
        assertTrue(s.active.isEmpty())
    }

    @Test
    fun multiCharTextWithModifierDropsModifier() {
        val s = KeyPanelState()
        s.toggle(Modifier.OPT)
        assertEquals(Message.Txt("ab"), s.text("ab"))
        assertTrue(s.active.isEmpty())
    }

    @Test
    fun backspaceRepeatsWithoutTouchingModifiers() {
        val s = KeyPanelState()
        s.toggle(Modifier.CMD)
        assertEquals(List(3) { Message.Key("backspace", emptyList()) }, s.backspace(3))
        assertEquals(setOf(Modifier.CMD), s.active)
    }
}
```

- [ ] **Step 2: テストが失敗することを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.text.KeyPanelStateTest' 2>&1 | tail -20`
Expected: コンパイルエラー

- [ ] **Step 3: 実装**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/text/KeyPanelState.kt
package dev.eikichi.mactrackpad.text

import dev.eikichi.mactrackpad.protocol.Message
import java.util.EnumSet

enum class Modifier(val wire: String) { CMD("cmd"), CTRL("ctrl"), OPT("opt"), SHIFT("shift") }

/** Sticky modifier state for the special-key toolbar. Pure; the UI mirrors [active] for button highlight. */
class KeyPanelState {
    private val set: EnumSet<Modifier> = EnumSet.noneOf(Modifier::class.java)
    val active: Set<Modifier> get() = set.toSet()

    fun toggle(m: Modifier) { if (!set.remove(m)) set.add(m) }

    private fun takeMods(): List<String> {
        val mods = set.map { it.wire }   // EnumSet iterates in declaration order
        set.clear()
        return mods
    }

    fun press(k: String): Message.Key = Message.Key(k, takeMods())

    fun text(s: String): Message {
        val mods = takeMods()
        return if (mods.isNotEmpty() && s.codePointCount(0, s.length) == 1) Message.Key(s, mods) else Message.Txt(s)
    }

    fun backspace(count: Int): List<Message.Key> = List(count) { Message.Key("backspace", emptyList()) }
}
```

- [ ] **Step 4: テストが通ることを確認**

Run: `cd android-app && ./gradlew :app:testDebugUnitTest --tests 'dev.eikichi.mactrackpad.text.KeyPanelStateTest' 2>&1 | tail -20`
Expected: BUILD SUCCESSFUL、7 tests PASS

- [ ] **Step 5: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/text/KeyPanelState.kt android-app/app/src/test/java/dev/eikichi/mactrackpad/text/KeyPanelStateTest.kt
git commit -m "feat(android): KeyPanelState with sticky modifiers and text/key routing"
```

---

### Task 6: `KeyboardPanel` Compose UI + `TrackpadScreen` への組み込み

手動テスト対象。トラックパッド画面のヘッダにキーボード開閉ボタンを置き、開いている間は下部に「特殊キーツールバー」「テキスト欄」「送信モード切替」を表示する。

**Files:**
- Create: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/KeyboardPanel.kt`
- Modify: `android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt`

**Interfaces:**
- Consumes: Task 4 `CommitTracker`、Task 5 `KeyPanelState` / `Modifier`（Compose の `androidx.compose.ui.Modifier` と名前が衝突するので、`dev.eikichi.mactrackpad.text.Modifier as KeyMod` でインポートする）。
- Produces:
  ```kotlin
  enum class SendMode { LIVE, BATCH }
  @Composable fun KeyboardPanel(onSend: (Message) -> Unit, modifier: Modifier = Modifier)
  ```
  `TrackpadScreen` は既存引数のまま。内部で `var keyboardOpen by rememberSaveable { mutableStateOf(false) }` を持ち、ヘッダ右の `IconButton(Icons.Default.Keyboard)` で反転、`Column` の末尾に `if (keyboardOpen) KeyboardPanel(onSend = onSend)`。

- 動作：
  - ツールバー 1 行目（横スクロール `Row` + `horizontalScroll`）：`Esc` `Tab` `⌫`(backspace) `Del`(delete) `↑` `↓` `←` `→` `Space` `Enter`。各ボタン `onSend(panel.press("..."))` + ハプティクス `HapticFeedbackType.LongPress`。
  - ツールバー 2 行目：`⌘` `⌃` `⌥` `⇧` の `FilterChip`（`selected = panel.active.contains(...)`、押すと `toggle`）。`panel.active` を Compose に反映するため `var activeMods by remember { mutableStateOf(setOf<KeyMod>()) }` を持ち、`toggle`/`press`/`text` の後に `activeMods = panel.active` で同期する。
  - テキスト欄：`OutlinedTextField(value: TextFieldValue)`。`onValueChange` で
    - `LIVE`：`tracker.onChange(v.text, v.composition?.start)` → `events` を順に `Backspace(n)` → `panel.backspace(n).forEach(onSend)`、`Text(s)` → `onSend(panel.text(s))`。`clearField` なら `value = TextFieldValue("")` + `tracker.reset()`、そうでなければ `value = v`。
    - `BATCH`：`value = v` のみ。右側の「送信」ボタンで `onSend(panel.text(value.text))` → `value = TextFieldValue("")`。空なら何もしない。
  - 欄が空のときに IME の Backspace（`KEYCODE_DEL`）が来たら `Modifier.onPreviewKeyEvent` で捕捉して `onSend(panel.press("backspace"))`（Mac 側の文字を消す）。`KEYCODE_ENTER` は `onSend(panel.press("enter"))` を送り消費する（IME が改行を欄に入れないようにする）。どちらも `LIVE` のみ。`keyboardOptions = KeyboardOptions(imeAction = ImeAction.None)`。
  - モード切替：`SingleChoiceSegmentedButtonRow` に `ライブ` / `まとめ`。切替時に欄が非空で LIVE→BATCH は何もしない。BATCH→LIVE は欄をクリアし `tracker.reset()`（未送信分は捨てる。混乱を避けるため）。
  - パネル全体は `Modifier.imePadding()` を **`TrackpadScreen` のルート `Column`** に付ける（IME 表示中もトラックパッド `Box(weight(1f))` が縮んで残る）。

- [ ] **Step 1: `KeyboardPanel.kt` を作成**

```kotlin
// android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/KeyboardPanel.kt
package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.text.CommitTracker
import dev.eikichi.mactrackpad.text.KeyPanelState
import dev.eikichi.mactrackpad.text.TextEvent
import dev.eikichi.mactrackpad.text.Modifier as KeyMod

enum class SendMode { LIVE, BATCH }

private val specialKeys = listOf(
    "Esc" to "esc", "Tab" to "tab", "⌫" to "backspace", "Del" to "delete",
    "↑" to "up", "↓" to "down", "←" to "left", "→" to "right", "Space" to "space", "Enter" to "enter",
)

private val modifierChips = listOf("⌘" to KeyMod.CMD, "⌃" to KeyMod.CTRL, "⌥" to KeyMod.OPT, "⇧" to KeyMod.SHIFT)

@Composable
fun KeyboardPanel(onSend: (Message) -> Unit, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    val panel = remember { KeyPanelState() }
    val tracker = remember { CommitTracker() }
    var activeMods by remember { mutableStateOf(panel.active) }
    var mode by rememberSaveable { mutableStateOf(SendMode.LIVE) }
    var value by remember { mutableStateOf(TextFieldValue("")) }

    fun sendKey(k: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onSend(panel.press(k))
        activeMods = panel.active
    }

    fun clearField() { value = TextFieldValue(""); tracker.reset() }

    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((label, k) in specialKeys) OutlinedButton(onClick = { sendKey(k) }) { Text(label) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((label, m) in modifierChips) {
                FilterChip(selected = m in activeMods, onClick = { panel.toggle(m); activeMods = panel.active }, label = { Text(label) })
            }
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                SendMode.entries.forEachIndexed { i, m ->
                    SegmentedButton(
                        selected = mode == m,
                        onClick = {
                            if (m == SendMode.LIVE && mode == SendMode.BATCH) clearField()
                            mode = m
                        },
                        shape = SegmentedButtonDefaults.itemShape(i, SendMode.entries.size),
                    ) { Text(if (m == SendMode.LIVE) "ライブ" else "まとめ") }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                value = value,
                onValueChange = { v ->
                    if (mode == SendMode.BATCH) { value = v; return@OutlinedTextField }
                    val r = tracker.onChange(v.text, v.composition?.start)
                    for (e in r.events) when (e) {
                        is TextEvent.Backspace -> panel.backspace(e.count).forEach(onSend)
                        is TextEvent.Text -> { onSend(panel.text(e.s)); activeMods = panel.active }
                    }
                    if (r.clearField) clearField() else value = v
                },
                modifier = Modifier.weight(1f).onPreviewKeyEvent { ev ->
                    if (mode != SendMode.LIVE || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.Backspace -> if (value.text.isEmpty()) { sendKey("backspace"); true } else false
                        Key.Enter -> { sendKey("enter"); true }
                        else -> false
                    }
                },
                singleLine = mode == SendMode.LIVE,
                placeholder = { Text(if (mode == SendMode.LIVE) "入力すると即送信" else "まとめて送信") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.None),
            )
            if (mode == SendMode.BATCH) {
                Button(onClick = {
                    if (value.text.isNotEmpty()) {
                        onSend(panel.text(value.text)); activeMods = panel.active; clearField()
                    }
                }) { Text("送信") }
            }
        }
    }
}
```

- [ ] **Step 2: `TrackpadScreen.kt` を拡張**

インポートを追加：

```kotlin
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.saveable.rememberSaveable
```

本体の変更：

```kotlin
    var keyboardOpen by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(/* 既存のまま */, modifier = Modifier.weight(1f))
            IconButton(onClick = { keyboardOpen = !keyboardOpen }) {
                Icon(Icons.Default.Keyboard, contentDescription = "キーボード")
            }
            TextButton(onClick = onUnpair) { Text("ペアリング解除") }
        }
        Box(/* 既存のトラックパッド Box、そのまま */)
        if (keyboardOpen) KeyboardPanel(onSend = onSend, modifier = Modifier.padding(bottom = 8.dp))
    }
```

- [ ] **Step 3: ビルドとユニットテスト**

Run: `cd android-app && ./gradlew :app:assembleDebug :app:testDebugUnitTest 2>&1 | tail -15`
Expected: BUILD SUCCESSFUL、warning なし（`Icons.Default.Keyboard` は `material-icons-extended` に含まれる。`SingleChoiceSegmentedButtonRow` は material3 1.2+、BOM 2026.02 なら可）。

- [ ] **Step 4: コミット**

```bash
git add android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/KeyboardPanel.kt android-app/app/src/main/java/dev/eikichi/mactrackpad/ui/TrackpadScreen.kt
git commit -m "feat(android): keyboard panel with special-key toolbar, sticky modifiers, live/batch text send"
```

---

### Task 7: 手動テストチェックリストと進捗更新

**Files:**
- Modify: `docs/manual-testing.md`（Phase 3 セクション追記）
- Modify: `README.md`（Phase 3 にチェック、および TextInjector 2 モードの説明を 1 段落）

- [ ] **Step 1: `docs/manual-testing.md` に追記**

```markdown
## Phase 3: キーボード（IME テキスト + 特殊キー）

Mac 側の準備: 再ビルド後は `tccutil reset Accessibility dev.eikichi.mactrackpad.companion` → アプリ再起動 → アクセシビリティ許可。テスト相手は TextEdit（新規書類）と Safari のアドレスバー。

- [ ] トラックパッド画面のヘッダにキーボードアイコンがあり、押すと下部パネルが開閉する。パネルが開いていてもトラックパッド領域が残る
- [ ] テキスト欄をタップして IME が出ても、トラックパッド領域が上に残り操作できる
- [ ] 「ライブ」でフリック入力し「こんにちは」を確定 → TextEdit に即入る。Android の欄は空に戻る
- [ ] 「ライブ」で確定→続けて次の変換を開始（「こんにちは」確定直後に「せかい」を打つ）でも、確定分だけが送られ重複しない
- [ ] Mac の入力ソースが日本語（かな）のときでも文字が化けず・欠けずに入る。注入後 0.5 秒ほどで元の入力ソースに戻る（メニューバーの入力メニュー表示で確認）
- [ ] 英語 IME（Gboard 英語）で単語+スペースを打つと単語が入る
- [ ] 絵文字（😀）が入る
- [ ] 「ライブ」で欄が空の状態で IME の Backspace を押すと Mac 側の文字が 1 つ消える
- [ ] 「ライブ」で IME の Enter を押すと Mac で改行される（欄に改行は入らない）
- [ ] 「まとめ」で複数行を入力し「送信」→ 改行込みで TextEdit に入り、欄が空になる
- [ ] 特殊キー: Esc / Tab / ⌫ / Del / 矢印 4 方向 / Space / Enter がそれぞれ効く（TextEdit で確認）
- [ ] ⌘ をタップ（ハイライト）→ テキスト欄に `a` を入力 → 全選択（⌘A）。ハイライトが消える
- [ ] ⌘ → `c`、⌘ → `v` でコピー＆ペーストできる。⌘⇧ → `z` でやり直し
- [ ] ⌘ をタップしたあと 2 文字以上を確定すると、修飾は無視されて文字がそのまま入る（ハイライトは消える）
- [ ] Mac メニューの「テキスト注入」を「クリップボード経由」に切替 → 上記の日本語入力が同様に入る。注入後に元のクリップボード文字列が復元されている（事前に何かコピーしておく）
- [ ] 接続が切れた状態で特殊キーを押しても Android がクラッシュしない（送信は無視される）
- [ ] 音量ボタン・ジェスチャ（Phase 2）がパネルを開いた状態でも従来通り動く
```

- [ ] **Step 2: `README.md` の進捗を更新**

`- [ ] Phase 3: キーボード（システム IME 経由 + 特殊キー）` を `- [x]` にし、Wake-on-LAN の前提セクションの前に以下を追加：

```markdown
## テキスト注入モード（Mac 側メニュー「テキスト注入」）

- **入力ソース切替 (ABC)**（デフォルト）: 注入の直前にキーボード入力ソースを ABC に切り替え、Unicode 文字列としてキーイベントを送り、0.3 秒のアイドル後に元の入力ソースへ戻す。日本語 IME がオンでも化けない
- **クリップボード経由**: 文字列をクリップボードに入れて ⌘V を送り、直後に元の文字列を復元する。入力ソース切替で文字が欠けるアプリ向けの代替。画像などテキスト以外のクリップボード内容は復元されない
```

- [ ] **Step 3: コミット**

```bash
git add docs/manual-testing.md README.md
git commit -m "docs: phase 3 manual test checklist and progress update"
```

---

### Task 8: 実機テストと調整（人間と協働）

- [ ] **Step 1: ビルドとインストール**

```bash
cd mac-companion && scripts/bundle-app.sh && open build/MacTrackpadCompanion.app
tccutil reset Accessibility dev.eikichi.mactrackpad.companion   # 再ビルド後は必須
cd ../android-app && ./gradlew :app:installDebug
```
実機は USB + `adb reverse tcp:47800 tcp:47800` + 手動 IP `127.0.0.1` が低遅延。

- [ ] **Step 2: `docs/manual-testing.md` Phase 3 の項目を上から確認する**

- [ ] **Step 3: 欠け・化けが出た場合の調整**

- 入力ソース切替直後の先頭文字が欠ける → `TextInjector.switchSettleMs` を 60 → 120 に増やす
- 連続送信中に入力ソースが戻ってしまう → `restoreIdleMs` を 300 → 600 に
- クリップボードモードで貼り付けられない → `pasteSettleMs` を 150 → 300 に
- 特定アプリで Unicode 注入が入らない → そのアプリではクリップボードモードを使う（README に追記）

調整したら定数変更のみをコミット（`fix(mac): tune text injection timing (verified on device)`）。

- [ ] **Step 4: マージ**

```bash
git checkout main && git merge --no-ff <phase3-branch> -m "Merge phase 3: keyboard (IME text, special keys, Mac TextInjector)"
```
