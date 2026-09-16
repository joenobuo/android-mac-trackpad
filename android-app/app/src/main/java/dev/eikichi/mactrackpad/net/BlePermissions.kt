package dev.eikichi.mactrackpad.net

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** What the BLE tier needs from the OS, in one place so the settings toggle and the factory agree. */
object BlePermissions {
    fun required(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun granted(ctx: Context): Boolean =
        required().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** null when BLE can be used right now; otherwise a short reason for the settings screen. */
    fun available(ctx: Context): String? {
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return "この端末は Bluetooth LE に対応していません"
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return "Bluetooth が利用できません"
        if (!adapter.isEnabled) return "Bluetooth をオンにしてください"
        if (!granted(ctx)) return "Bluetooth の権限が必要です"
        return null
    }
}
