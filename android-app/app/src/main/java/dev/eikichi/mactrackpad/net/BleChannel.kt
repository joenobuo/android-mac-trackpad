package dev.eikichi.mactrackpad.net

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
import android.os.ParcelUuid
import android.util.Log

/**
 * One BLE link to the Mac's `MT-<bleId>` peripheral for the `mv`/`scr` fast path. Datagrams are
 * the UDP ones ([UdpCodec]); each is one Write Without Response on the inbox characteristic, and
 * pongs arrive as notifications on the outbox. Android allows one in-flight GATT write at a time,
 * so outgoing traffic is held in three slots (latest summed mv, latest summed scr, ping flag)
 * that drain on each write completion — a stalled link therefore never queues stale motion.
 *
 * Callbacks ([onReady], [onPong], [onLost]) fire on Binder threads; the owner hops to its own
 * dispatcher. All mutable state here is guarded by [lock]. [onLost] is meant to fire at most once,
 * but the `closed` gate is only checked before teardown starts: a Binder thread already past that
 * check when [close] runs can still deliver [onLost] after [close] has returned. The owner must
 * treat such a late [onLost] as a no-op.
 *
 * Permissions (BLUETOOTH_SCAN / BLUETOOTH_CONNECT on API 31+, ACCESS_FINE_LOCATION below) must be
 * granted before construction; the owner checks. The lint suppression below reflects that.
 */
@SuppressLint("MissingPermission")
class BleChannel(
    private val context: Context,
    bleId: String,
    private val sid: String,
    private val onReady: () -> Unit,
    private val onPong: () -> Unit,
    private val onLost: () -> Unit,
) : MoveTransport {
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
    private var ready = false
    private var closed = false
    private var writing = false
    // Outgoing slots (see class doc).
    private var mvDx = 0f; private var mvDy = 0f; private var mvPending = false
    private var scrDx = 0f; private var scrDy = 0f; private var scrPending = false
    private var pingPending = false
    private val timeoutHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Scans for the Mac and connects. Calls [onReady] once notifications are enabled, or [onLost]. */
    fun start() {
        val adapter = manager.adapter
        val s = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || s == null) { lost("bluetooth off"); return }
        synchronized(lock) { scanner = s }
        // Service UUID only: macOS can split a 128-bit service UUID and the local name across the
        // advertisement and the scan response, and a filter combining both then never matches on
        // hardware that offloads filtering. The name is checked in onScanResult instead.
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleUuids.SERVICE))
            .build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        s.startScan(listOf(filter), settings, scanCallback)
        timeoutHandler.postDelayed({
            val fire = synchronized(lock) { gatt == null && !closed }
            if (fire) lost("scan timeout") // teardown() stops the scan
        }, SCAN_TIMEOUT_MS)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            // The scan filter only matched the service UUID (see start()); confirm the name here,
            // since it and the service UUID may have arrived in separate advertisement packets.
            val advertised = result.scanRecord?.deviceName ?: result.device.name
            if (advertised != name) return
            val device = result.device
            val s = synchronized(lock) {
                if (gatt != null || closed || connecting) return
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
                g.requestMtu(MTU)
            } else {
                lost("disconnected status=$status")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { g.discoverServices() }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(BleUuids.SERVICE) ?: run { lost("service missing"); return }
            val ib = service.getCharacteristic(BleUuids.INBOX) ?: run { lost("inbox missing"); return }
            val ob = service.getCharacteristic(BleUuids.OUTBOX) ?: run { lost("outbox missing"); return }
            synchronized(lock) { inbox = ib }
            g.setCharacteristicNotification(ob, true)
            val cccd = ob.getDescriptor(BleUuids.CCCD) ?: run { lost("cccd missing"); return }
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { lost("subscribe failed $status"); return }
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
            synchronized(lock) { ready = true }
            onReady()
            drain() // flush anything queued while the link was still coming up
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            synchronized(lock) { writing = false }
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

    override fun sendMv(dx: Float, dy: Float) {
        synchronized(lock) { mvDx += dx; mvDy += dy; mvPending = true }
        drain()
    }

    override fun sendScr(dx: Float, dy: Float) {
        synchronized(lock) { scrDx += dx; scrDy += dy; scrPending = true }
        drain()
    }

    override fun sendPing() {
        synchronized(lock) { pingPending = true }
        drain()
    }

    override fun onActiveChanged(active: Boolean) {
        val g = synchronized(lock) { gatt } ?: return
        runCatching {
            g.requestConnectionPriority(
                if (active) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER
            )
        }
    }

    /** Which outgoing slot [drain] last took a datagram from — kept so a failed write can restore it. */
    private enum class Kind { PING, MV, SCR }

    /** Writes at most one datagram if the link is ready and no write is in flight. Ping first. */
    private fun drain() {
        var kind = Kind.PING
        var dx = 0f
        var dy = 0f
        val (g, c, bytes) = synchronized(lock) {
            val g = gatt; val c = inbox
            if (!ready || writing || closed || g == null || c == null) return
            val bytes = when {
                pingPending -> { pingPending = false; kind = Kind.PING; UdpCodec.ping(sid) }
                mvPending -> {
                    mvPending = false; kind = Kind.MV; dx = mvDx; dy = mvDy
                    val b = UdpCodec.mv(sid, mvDx, mvDy); mvDx = 0f; mvDy = 0f; b
                }
                scrPending -> {
                    scrPending = false; kind = Kind.SCR; dx = scrDx; dy = scrDy
                    val b = UdpCodec.scr(sid, scrDx, scrDy); scrDx = 0f; scrDy = 0f; b
                }
                else -> return
            }
            writing = true
            Triple(g, c, bytes)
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
        if (!ok) {
            // Busy or failed: release the slot and put the datagram back so the next drain()
            // retries it instead of losing it — mv/scr merge back into anything that accumulated
            // meanwhile, ping just re-arms the flag for the next heartbeat.
            synchronized(lock) {
                writing = false
                when (kind) {
                    Kind.PING -> pingPending = true
                    Kind.MV -> { mvDx += dx; mvDy += dy; mvPending = true }
                    Kind.SCR -> { scrDx += dx; scrDy += dy; scrPending = true }
                }
            }
        }
    }

    private fun lost(reason: String) {
        val notify = synchronized(lock) {
            if (closed) return
            closed = true
            true
        }
        Log.w(TAG, "lost: $reason")
        teardown()
        if (notify) onLost()
    }

    private fun teardown() {
        val (s, g) = synchronized(lock) { scanner to gatt }
        runCatching { s?.stopScan(scanCallback) }
        runCatching { g?.disconnect(); g?.close() }
        synchronized(lock) { gatt = null; inbox = null; ready = false }
    }

    override fun close() {
        synchronized(lock) { if (closed) return; closed = true }
        teardown()
    }
}
