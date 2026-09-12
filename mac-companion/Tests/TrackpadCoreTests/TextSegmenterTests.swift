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
