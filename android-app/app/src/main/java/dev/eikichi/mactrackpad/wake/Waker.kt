package dev.eikichi.mactrackpad.wake

import android.content.Context
import android.os.Build
import android.os.SystemClock
import dev.eikichi.mactrackpad.net.PairingRepository
import kotlinx.coroutines.flow.first

/** Entry point shared by the app UI and the quick-settings tile. */
class Waker(private val context: Context) {
    companion object { const val NOT_PAIRED = "ペアリングされていません" }

    suspend fun wake(onProgress: (Long) -> Unit = {}): WakeResult {
        val repo = PairingRepository(context.applicationContext)
        val p = repo.pairing.first() ?: return WakeResult.Failed(NOT_PAIRED)
        val ops = AndroidWakeOps(context.applicationContext, repo, p, "${Build.MANUFACTURER} ${Build.MODEL}")
        return WakeController(ops, clock = { SystemClock.elapsedRealtime() }).wake(p.host, p.port, onProgress)
    }
}
