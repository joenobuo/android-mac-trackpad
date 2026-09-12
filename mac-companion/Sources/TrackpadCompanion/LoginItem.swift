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
