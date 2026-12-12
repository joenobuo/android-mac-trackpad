@preconcurrency import CoreBluetooth
import Foundation
import TrackpadCore

/// BLE peripheral for the `mv`/`scr` fast path. Advertises one service whose `inbox`
/// characteristic takes the same sid-authenticated datagrams as the UDP channel (one write = one
/// datagram) and whose `outbox` notifies `pong`. Everything goes through `UdpGate`, so BLE has no
/// protocol logic of its own. Advertising runs for the life of the app; a central that goes away
/// simply reconnects later.
final class BleServer: NSObject, @unchecked Sendable {
    static let service = CBUUID(string: "7a4d0001-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    static let inbox = CBUUID(string: "7a4d0002-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    static let outbox = CBUUID(string: "7a4d0003-5f2e-4b0a-9c0d-3f1e2d3c4b5a")
    static let ident = CBUUID(string: "7a4d0004-5f2e-4b0a-9c0d-3f1e2d3c4b5a")

    private let localName: String
    private let bleId: String
    private let isValidSid: @Sendable (String) -> Bool
    private let inject: @Sendable (String, Message) -> Void
    private let queue = DispatchQueue(label: "mactrackpad-ble", qos: .userInteractive)
    private var manager: CBPeripheralManager?
    private var outboxChar: CBMutableCharacteristic?
    private let pong = (try? Message.pong.encode()) ?? Data()

    init(localName: String, bleId: String, isValidSid: @escaping @Sendable (String) -> Bool, inject: @escaping @Sendable (String, Message) -> Void) {
        self.localName = localName
        self.bleId = bleId
        self.isValidSid = isValidSid
        self.inject = inject
    }

    func start() {
        queue.async { [self] in
            manager = CBPeripheralManager(delegate: self, queue: queue)
        }
    }

    func stop() {
        queue.async { [self] in
            manager?.stopAdvertising()
            manager?.removeAllServices()
            manager = nil
        }
    }

    private func publishService(_ m: CBPeripheralManager) {
        let inbox = CBMutableCharacteristic(type: Self.inbox, properties: [.writeWithoutResponse], value: nil, permissions: [.writeable])
        let outbox = CBMutableCharacteristic(type: Self.outbox, properties: [.notify], value: nil, permissions: [.readable])
        outboxChar = outbox
        // macOS advertises as an extended (BLE 5) advertisement and leaves the local name out of
        // it, so a central cannot tell which Mac it found before connecting. A read-only
        // characteristic with a static value lets it check the bleId right after connecting; a
        // static value is served by CoreBluetooth itself, so there is no didReceiveRead to handle.
        let ident = CBMutableCharacteristic(type: Self.ident, properties: [.read], value: Data(bleId.utf8), permissions: [.readable])
        let service = CBMutableService(type: Self.service, primary: true)
        service.characteristics = [inbox, outbox, ident]
        m.removeAllServices()
        m.add(service)
    }
}

extension BleServer: CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ m: CBPeripheralManager) {
        switch m.state {
        case .poweredOn: publishService(m)
        case .unauthorized: NSLog("BleServer: Bluetooth permission denied; BLE tier unavailable")
        // Everything else means no peripheral: Bluetooth off, hardware that does not support it,
        // a stack reset, or a state we have not been told yet. Log which, so "the Bluetooth tier
        // never comes up" is diagnosable from the console alone.
        case .poweredOff, .unsupported, .resetting, .unknown:
            NSLog("BleServer: state %d; BLE tier unavailable", m.state.rawValue)
        @unknown default:
            NSLog("BleServer: state %d; BLE tier unavailable", m.state.rawValue)
        }
    }

    func peripheralManager(_ m: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error { NSLog("BleServer: add service failed %@", "\(error)"); return }
        m.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [Self.service],
                            CBAdvertisementDataLocalNameKey: localName])
    }

    func peripheralManagerDidStartAdvertising(_ m: CBPeripheralManager, error: Error?) {
        if let error { NSLog("BleServer: advertising failed %@", "\(error)"); return }
        NSLog("BleServer: advertising as %@", localName)
    }

    func peripheralManager(_ m: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        for r in requests where r.characteristic.uuid == Self.inbox {
            guard let data = r.value else { continue }
            switch UdpGate.classify(data, isValidSid: isValidSid) {
            case .inject(let sid, let msg): inject(sid, msg)
            case .pong:
                if let out = outboxChar { m.updateValue(pong, for: out, onSubscribedCentrals: [r.central]) }
            case .drop: break
            }
        }
        // Write Without Response: no respond(to:) needed; responding would be a protocol error.
    }

    func peripheralManager(_ m: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        NSLog("BleServer: central subscribed (mtu %d)", central.maximumUpdateValueLength)
    }
}
