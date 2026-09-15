package dev.eikichi.mactrackpad.wake

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.eikichi.mactrackpad.net.PairingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Quick-settings tile "Mac：スリープ復帰": observes the process-wide [WakeRunner] so the wake survives
 * the tile being unbound/destroyed when the quick-settings panel closes. */
class WakeTileService : TileService() {
    companion object { private const val LABEL = "Mac：スリープ復帰" }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null

    private fun show(label: String, state: Int) {
        val t = qsTile ?: return
        t.label = label
        t.state = state
        t.updateTile()
    }

    private suspend fun render(state: WakeState) {
        when (state) {
            is WakeState.Working -> show("起こしています… ${state.elapsedSec}s", Tile.STATE_ACTIVE)
            is WakeState.Success -> show("起きました", Tile.STATE_ACTIVE)
            is WakeState.Failed -> show("失敗: ${state.message.take(12)}…", Tile.STATE_INACTIVE)
            is WakeState.Idle -> {
                val paired = PairingRepository(applicationContext).pairing.first() != null
                show(LABEL, if (paired) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE)
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        collectJob?.cancel()
        collectJob = scope.launch { WakeRunner.state.collect { render(it) } }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        WakeRunner.start(applicationContext)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
