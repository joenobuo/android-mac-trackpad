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
