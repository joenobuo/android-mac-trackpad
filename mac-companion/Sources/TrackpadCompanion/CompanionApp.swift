import SwiftUI
import TrackpadCore

@main
struct CompanionApp: App {
    @StateObject private var state = AppState()

    var body: some Scene {
        MenuBarExtra("MacTrackpad", systemImage: "hand.point.up.left") {
            MenuContent(state: state)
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
