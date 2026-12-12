package dev.eikichi.mactrackpad.ui

import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Request low latency during use and briefly between gestures. No Binder calls on touch. */
internal class PadWifi {
    private val lastTouch = MutableStateFlow(0L)

    fun touch() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTouch.value >= 500) lastTouch.value = now
    }

    suspend fun run(manager: WifiManager) {
        if (Build.VERSION.SDK_INT < 29) return
        val lock = runCatching {
            manager.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "MacTrackpad:pad")
        }.getOrNull() ?: return
        lastTouch.value = SystemClock.elapsedRealtime()
        while (true) {
            lastTouch.first { SystemClock.elapsedRealtime() - it < 15_000 }
            try {
                lock.acquire()
                while (true) {
                    val remaining = 15_000 - (SystemClock.elapsedRealtime() - lastTouch.value)
                    if (remaining <= 0) break
                    delay(remaining)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w("PadWifi", "Low latency unavailable", e)
                return
            } finally {
                if (lock.isHeld) runCatching { lock.release() }
            }
        }
    }
}

@Composable
internal fun rememberPadWifi(enabled: Boolean): PadWifi {
    val wifi = remember { PadWifi() }
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(enabled, owner, context) {
        if (enabled && Build.VERSION.SDK_INT >= 29) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                withContext(Dispatchers.IO) {
                    context.getSystemService(WifiManager::class.java)?.let { wifi.run(it) }
                }
            }
        }
    }
    return wifi
}
