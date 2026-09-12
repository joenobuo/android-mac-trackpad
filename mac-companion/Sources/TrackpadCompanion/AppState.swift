import Foundation
import TrackpadCore

@MainActor
final class AppState: ObservableObject {
    @Published var status: String = "起動中"
    @Published var pin: String?
    @Published var connectedDeviceName: String?
    @Published var devices: [PairedDevice] = []
    @Published var accelerationEnabled: Bool = UserDefaults.standard.object(forKey: "accelerationEnabled") as? Bool ?? true {
        didSet { UserDefaults.standard.set(accelerationEnabled, forKey: "accelerationEnabled") }
    }
    @Published var textInjectionMode: TextInjectionMode =
        TextInjectionMode(rawValue: UserDefaults.standard.string(forKey: "textInjectionMode") ?? "") ?? .inputSource {
        didSet { UserDefaults.standard.set(textInjectionMode.rawValue, forKey: "textInjectionMode") }
    }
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

    let pairingStore = PairingStore(persistence: FilePersistence(url: FilePersistence.defaultURL))
    let hostName = Host.current().localizedName ?? "Mac"
    let macAddr = MacAddress.primaryEthernet() ?? "00:00:00:00:00:00"

    /// Set by `AppDelegate` so unpairing also revokes the device's live session.
    var onUnpair: ((String) async -> Void)?

    func refreshDevices() async { devices = await pairingStore.devices() }

    func unpair(_ deviceId: String) async {
        await pairingStore.remove(deviceId: deviceId)
        await onUnpair?(deviceId)
        await refreshDevices()
    }
}
