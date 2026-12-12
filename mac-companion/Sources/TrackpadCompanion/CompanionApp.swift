import SwiftUI
import TrackpadCore

@main
struct CompanionApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        MenuBarExtra("MacTrackpad", systemImage: "hand.point.up.left") {
            MenuContent(state: delegate.state)
                .onChange(of: delegate.state.accelerationEnabled) { _, on in delegate.server?.setAcceleration(on) }
                .onChange(of: delegate.state.textInjectionMode) { _, m in delegate.server?.setTextInjectionMode(m) }
        }
    }
}

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate, ObservableObject {
    let state = AppState()
    private(set) var server: Server?

    func applicationDidFinishLaunching(_ notification: Notification) {
        // Start the listener before the Accessibility gate: `ensureTrusted` may run a modal
        // alert, which blocks the main run loop until the user dismisses it.
        let s = Server(state: state)
        s.start()
        server = s
        state.onUnpair = { [weak s] deviceId in await s?.closeSessions(deviceId: deviceId) }
        Task { await state.refreshDevices() }
        _ = AccessibilityGate.ensureTrusted()
    }

    func applicationDidChangeScreenParameters(_ notification: Notification) {
        server?.refreshScreens()
    }

    func applicationWillTerminate(_ notification: Notification) {
        // Nothing may stay physically held on the Mac after we exit (modifiers from `mod`, mouse buttons).
        // Synchronous: the process ends right after this returns, so this cannot be a Task that
        // might never run before the run loop stops. `applicationWillTerminate` runs on the main
        // thread, and Server/EventInjector are @MainActor, so this isolation is safe.
        MainActor.assumeIsolated {
            server?.releaseInjector()
        }
    }
}

struct MenuContent: View {
    @ObservedObject var state: AppState

    var body: some View {
        Text(state.status)
        if let name = state.connectedDeviceName { Text("接続中: \(name)") }
        if let pin = state.pin { Text("ペアリング PIN: \(pin)").font(.title2.monospacedDigit()) }
        Divider()
        Toggle("カーソル加速", isOn: $state.accelerationEnabled)
        Picker("テキスト注入", selection: $state.textInjectionMode) {
            ForEach(TextInjectionMode.allCases) { m in Text(m.label).tag(m) }
        }
        Toggle("ログイン時に起動", isOn: $state.launchAtLogin)
        if let e = state.loginItemError { Text(e).font(.caption).foregroundStyle(.red) }
        Divider()
        if state.devices.isEmpty {
            Text("ペアリング済み端末なし")
        } else {
            ForEach(state.devices, id: \.deviceId) { d in
                Button("解除: \(d.name)") { Task { await state.unpair(d.deviceId) } }
            }
        }
        Divider()
        Button("終了") { NSApplication.shared.terminate(nil) }.keyboardShortcut("q")
    }
}
