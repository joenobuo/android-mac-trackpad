package dev.eikichi.mactrackpad.wake

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.eikichi.mactrackpad.net.PairingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Quick-settings tile "Macを起こす": runs the same wake procedure as the in-app button. */
class WakeTileService : TileService() {
    companion object { private const val LABEL = "Macを起こす" }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    private fun show(label: String, state: Int) {
        val t = qsTile ?: return
        t.label = label
        t.state = state
        t.updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        if (job?.isActive == true) return
        scope.launch {
            val paired = PairingRepository(applicationContext).pairing.first() != null
            show(LABEL, if (paired) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE)
        }
    }

    override fun onClick() {
        super.onClick()
        if (job?.isActive == true) return
        job = scope.launch {
            show("起こしています…", Tile.STATE_ACTIVE)
            val r = Waker(applicationContext).wake { ms -> show("起こしています… ${ms / 1000}s", Tile.STATE_ACTIVE) }
            when (r) {
                is WakeResult.Success -> show("起きました", Tile.STATE_ACTIVE)
                is WakeResult.Failed -> show("失敗: ${r.message.take(12)}…", Tile.STATE_INACTIVE)
            }
            delay(4000)
            show(LABEL, Tile.STATE_INACTIVE)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
