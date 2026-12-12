package dev.eikichi.mactrackpad.net

import dev.eikichi.mactrackpad.protocol.Message

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.util.Log

/**
 * One BLE link to the Mac's peripheral for the `mv`/`scr` fast path. Datagrams are
 * the UDP ones ([UdpCodec]); each is one Write Without Response on the inbox characteristic, and
 * pongs arrive as notifications on the outbox. Android allows one in-flight GATT write at a time,
 * so outgoing traffic is held in [OutgoingSlots] (summed mv, summed scr, ping flag) that drain on
 * each write completion — a stalled link therefore never queues stale motion.
 *
 * Threading: callbacks ([onReady], [onPong], [onLost]) fire on Binder threads; the owner hops to
 * its own dispatcher. All mutable state here is guarded by [lock], and no call into the Bluetooth
 * stack is ever made while holding it. The channel owns one [HandlerThread]: the scan timeout, the
 * GATT teardown and the connection-priority changes all run there, so neither [close] nor
 * [onActiveChanged] blocks the caller's thread (the owner's single `conn` dispatcher) on a stack
 * call that can take tens of milliseconds. [close] therefore returns before the link is actually
 * down, which is fine — the `closed` flag has already silenced everything.
 *
 * [onLost] is meant to fire at most once, but the `closed` gate is only checked before teardown
 * starts: a Binder thread already past that check when [close] runs can still deliver [onLost]
 * after [close] has returned. The owner must treat such a late [onLost] as a no-op.
 *
 * Identification: macOS advertises the service as a BLE 5 extended advertisement and leaves the
 * local name out of it, so the scan must be extended-aware and an unnamed peripheral cannot be
 * rejected up front. Anything advertising the service is connected to, and the `ident`
 * characteristic (the Mac's `bleId`) is read before subscribing; a mismatch means some other
 * Companion, whose address is remembered in [rejected] while the scan restarts.
 *
 * Permissions (BLUETOOTH_SCAN / BLUETOOTH_CONNECT on API 31+, ACCESS_FINE_LOCATION below) must be
 * granted before construction; the owner checks. The lint suppression below reflects that.
 */
@SuppressLint("MissingPermission")
class BleChannel(
    private val context: Context,
    private val bleId: String,
    private val sid: String,
    private val onReady: () -> Unit,
    private val onPong: () -> Unit,
    private val onLost: () -> Unit,
) : BleLink {
    companion object {
        private const val TAG = "Ble"
        private const val MTU = 247
        private const val SCAN_TIMEOUT_MS = 15_000L
    }

    private val name = BleUuids.localName(bleId)
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val lock = Any()
    private var scanner: BluetoothLeScanner? = null
    private var connecting = false
    private var gatt: BluetoothGatt? = null
    private var inbox: BluetoothGattCharacteristic? = null
    private var outbox: BluetoothGattCharacteristic? = null
    /** Addresses whose `ident` was some other Mac's `bleId`; the scan skips them. */
    private val rejected = mutableSetOf<String>()
    /** One shared runnable so close() can remove exactly this, not everything queued. */
    private val scanTimeout = Runnable {
        val fire = synchronized(lock) { gatt == null && !closed && !teardownRequested }
        if (fire) lost("scan timeout") // teardown() stops the scan
    }
    /** Set once by whichever of lost()/close() comes first; the other becomes a no-op. */
    private var teardownRequested = false
    private var ready = false
    @Volatile private var payloadLimit = 0
    private var closed = false
    private val slots = OutgoingSlots()
    /** Our own looper for stack calls that must not run on the owner's dispatcher (see class doc). */
    private val thread = HandlerThread("mactrackpad-ble")
    private val handler: Handler

    init {
        thread.start()
        handler = Handler(thread.looper)
    }

    private var codec: FastCodec? = null
    private var drainScheduled = false

    /** Scans for the Mac and connects. Calls [onReady] once notifications are enabled, or [onLost]. */
    override fun start(packed: Boolean) {
        codec = FastCodec.create(sid, packed)
        val adapter = manager.adapter
        val s = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || s == null) { lost("bluetooth off"); return }
        synchronized(lock) { scanner = s }
        scan()
    }

    /**
     * Starts (or restarts, after an `ident` mismatch) the scan and arms its timeout. Cancels any
     * timeout a previous scan() call armed first, so only the current scan's can ever fire.
     */
    private fun scan() {
        val s = synchronized(lock) {
            if (closed) return
            scanner ?: return
        }
        // Service UUID only: macOS can split a 128-bit service UUID and the local name across the
        // advertisement and the scan response, and a filter combining both then never matches on
        // hardware that offloads filtering. The name is checked in onScanResult instead.
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleUuids.SERVICE))
            .build()
        // setLegacy(false) reports extended (BLE 5) advertisements as well as legacy ones, and
        // macOS only ever sends the extended kind: with the default legacy-only scan the Mac is
        // never seen at all. Both setters are API 26, which is our minSdk.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setLegacy(false)
            .setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
            .build()
        s.startScan(listOf(filter), settings, scanCallback)
        handler.removeCallbacks(scanTimeout)
        handler.postDelayed(scanTimeout, SCAN_TIMEOUT_MS)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            // The scan filter only matched the service UUID (see scan()). A name, when there is
            // one, must be ours — it and the service UUID may arrive in separate packets. macOS
            // advertises no name at all, so a nameless peripheral is connected to and then
            // identified by reading `ident`.
            val advertised = result.scanRecord?.deviceName ?: result.device.name
            if (advertised != null && advertised != name) return
            val device = result.device
            val address = device.address
            val s = synchronized(lock) {
                if (gatt != null || closed || connecting || address in rejected) return
                connecting = true
                scanner
            }
            s?.stopScan(this)
            val g = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                ?: run { synchronized(lock) { connecting = false }; lost("connect failed"); return }
            val stale = synchronized(lock) { if (closed) g else { gatt = g; null } }
            stale?.let { runCatching { it.disconnect(); it.close() } }
        }

        override fun onScanFailed(errorCode: Int) { lost("scan failed $errorCode") }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                if (!g.requestMtu(MTU)) lost("MTU request rejected")
                return
            }
            // A peripheral dropped after an ident mismatch reports that disconnect here: it is the
            // teardown we asked for while the scan looks for the right Mac, not the link dying.
            val address = g.device.address
            if (synchronized(lock) { address in rejected }) return
            lost("disconnected status=$status")
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            payloadLimit = mtu - 3 // ATT write command header
            if (status != BluetoothGatt.GATT_SUCCESS || !g.discoverServices()) {
                lost("MTU or service discovery failed ($mtu, $status)")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { lost("discovery failed $status"); return }
            val service = g.getService(BleUuids.SERVICE) ?: run { lost("service missing"); return }
            val ib = service.getCharacteristic(BleUuids.INBOX) ?: run { lost("inbox missing"); return }
            val ob = service.getCharacteristic(BleUuids.OUTBOX) ?: run { lost("outbox missing"); return }
            val id = service.getCharacteristic(BleUuids.IDENT) ?: run { lost("ident missing"); return }
            synchronized(lock) { inbox = ib; outbox = ob }
            // Identify before subscribing: the advertisement carries no name, so this read is the
            // only thing that tells us whether this is the Mac our WebSocket session belongs to.
            if (!g.readCharacteristic(id)) lost("ident read rejected")
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) handleIdent(g, c, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            handleIdent(g, c, value, status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { lost("subscribe failed $status"); return }
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
            synchronized(lock) { ready = true }
            onReady()
            drain() // flush anything queued while the link was still coming up
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { lost("write failed $status"); return }
            synchronized(lock) { slots.complete() }
            drain()
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) handleNotify(c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handleNotify(value)
        }
    }

    private fun handleNotify(value: ByteArray) { if (UdpCodec.isPong(value, value.size)) onPong() }

    /**
     * Result of the `ident` read: our own `bleId` means this is the right Mac and the link can be
     * subscribed, anything else means another Companion is in range — remember its address, drop
     * the connection and keep scanning. A wrong peer does not lose the channel.
     */
    private fun handleIdent(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
        if (c.uuid != BleUuids.IDENT) return
        if (status != BluetoothGatt.GATT_SUCCESS) { lost("ident read failed $status"); return }
        if (value.toString(Charsets.UTF_8) == bleId) { subscribe(g); return }
        Log.i(TAG, "ident mismatch; scanning again")
        val address = g.device.address
        val restart = synchronized(lock) {
            rejected += address
            connecting = false
            if (gatt === g) gatt = null
            inbox = null
            outbox = null
            ready = false
            !closed
        }
        // disconnect()/close() block and this is a Binder callback thread; the scan restart rides
        // along on our own looper so the two stay ordered.
        handler.post {
            runCatching { g.disconnect(); g.close() }
            if (restart) scan()
        }
    }

    /** Enables outbox notifications; [BluetoothGattCallback.onDescriptorWrite] finishes the handshake. */
    private fun subscribe(g: BluetoothGatt) {
        val ob = synchronized(lock) { outbox } ?: run { lost("outbox missing"); return }
        if (!g.setCharacteristicNotification(ob, true)) { lost("notification rejected"); return }
        val cccd = ob.getDescriptor(BleUuids.CCCD) ?: run { lost("cccd missing"); return }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }
        if (!accepted) lost("subscribe rejected")
    }

    override fun sendMotion(sample: Message.Motion) {
        // A GATT write can block on Binder. Never make the UDP sender wait for it.
        synchronized(lock) {
            if (closed) return
            slots.offerMotion(sample)
            if (slots.busy || drainScheduled) return
            drainScheduled = true
        }
        handler.post {
            synchronized(lock) { drainScheduled = false }
            drain()
        }
    }

    override fun sendMv(dx: Float, dy: Float) {
        synchronized(lock) { slots.offerMv(dx, dy) }
        drain()
    }

    override fun sendScr(dx: Float, dy: Float) {
        synchronized(lock) { slots.offerScr(dx, dy) }
        drain()
    }

    override fun sendPing() {
        synchronized(lock) { slots.offerPing() }
        drain()
    }

    override fun onActiveChanged(active: Boolean) {
        val g = synchronized(lock) { gatt } ?: return
        // requestConnectionPriority is a blocking stack call and this runs on the owner's single
        // dispatcher thread, which also sends cursor updates.
        handler.post {
            runCatching {
                g.requestConnectionPriority(
                    if (active) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER
                )
            }
        }
    }

    /** Writes at most one datagram if the link is ready and no write is in flight. Ping first. */
    private fun drain() {
        val (g, c, d) = synchronized(lock) {
            val g = gatt
            val c = inbox
            if (!ready || closed || g == null || c == null) null else slots.take()?.let { Triple(g, c, it) }
        } ?: return
        val bytes = when (d.kind) {
            OutgoingSlots.Kind.PING -> UdpCodec.ping(sid)
            OutgoingSlots.Kind.MV -> d.motion?.let { codec?.motion(it) ?: UdpCodec.motion(sid, it) } ?: UdpCodec.mv(sid, d.dx, d.dy)
            OutgoingSlots.Kind.SCR -> codec?.scroll(d.dx, d.dy) ?: UdpCodec.scr(sid, d.dx, d.dy)
        }
        if (bytes.size > payloadLimit) {
            lost("datagram exceeds negotiated MTU")
            return
        }
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                c.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }.getOrDefault(false)
        // Busy or failed: release the slot and put the datagram back so the next drain() retries
        // it instead of losing it — mv/scr merge back into anything that accumulated meanwhile,
        // ping just re-arms the flag for the next heartbeat.
        if (!ok) synchronized(lock) { slots.restore(d) }
    }

    private fun lost(reason: String) {
        val notify = synchronized(lock) { if (closed) return; closed = true; true }
        Log.w(TAG, "lost: $reason")
        requestTeardown()
        if (notify) onLost()
    }

    private fun teardown() {
        val (s, g) = synchronized(lock) { scanner to gatt }
        runCatching { s?.stopScan(scanCallback) }
        runCatching { g?.disconnect(); g?.close() }
        synchronized(lock) { gatt = null; inbox = null; outbox = null; ready = false }
    }

    /**
     * Runs exactly one teardown on our thread and lets the looper end after it. lost() and
     * close() both funnel through here, so a close() that races a lost() can neither drop the
     * queued teardown nor post a second one after the looper has quit.
     */
    private fun requestTeardown() {
        val first = synchronized(lock) { if (teardownRequested) false else { teardownRequested = true; true } }
        if (!first) return
        handler.removeCallbacks(scanTimeout)
        handler.post { teardown() }
        thread.quitSafely()
    }

    override fun close() {
        synchronized(lock) { closed = true }
        // requestTeardown() returns immediately: the caller's dispatcher must not block on
        // disconnect()/close() of the GATT, which run on our own thread instead.
        requestTeardown()
    }
}
