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

    func testModifierKeyTable() {
        XCTAssertEqual(KeyMap.modifierKey(named: "cmd"), KeyMap.ModifierKey(name: "cmd", code: 55, flag: .maskCommand))
        XCTAssertEqual(KeyMap.modifierKey(named: "shift")?.code, 56)
        XCTAssertEqual(KeyMap.modifierKey(named: "opt")?.code, 58)
        XCTAssertEqual(KeyMap.modifierKey(named: "ctrl")?.code, 59)
        XCTAssertNil(KeyMap.modifierKey(named: "fn"))
        XCTAssertEqual(KeyMap.modifierKeys.map(\.name), ["cmd", "shift", "opt", "ctrl"])
        XCTAssertEqual(KeyMap.flags(for: ["ctrl", "opt"]), [.maskControl, .maskAlternate])
    }
}
