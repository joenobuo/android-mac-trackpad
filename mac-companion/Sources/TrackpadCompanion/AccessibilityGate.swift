import AppKit
import ApplicationServices

enum AccessibilityGate {
    /// Prompts the system dialog on first call when not trusted. Returns current trust state.
    @MainActor
    static func ensureTrusted() -> Bool {
        // kAXTrustedCheckOptionPrompt is an imported `var`, which Swift 6 rejects as shared
        // mutable state; its documented value is the literal key below.
        let opts = ["AXTrustedCheckOptionPrompt": true] as CFDictionary
        let trusted = AXIsProcessTrustedWithOptions(opts)
        if !trusted {
            let alert = NSAlert()
            alert.messageText = "アクセシビリティ権限が必要です"
            alert.informativeText = "システム設定 → プライバシーとセキュリティ → アクセシビリティ で MacTrackpadCompanion を ON にしてから、アプリを再起動してください。"
            alert.addButton(withTitle: "システム設定を開く")
            alert.addButton(withTitle: "あとで")
            if alert.runModal() == .alertFirstButtonReturn,
               let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
                NSWorkspace.shared.open(url)
            }
        }
        return trusted
    }
}
