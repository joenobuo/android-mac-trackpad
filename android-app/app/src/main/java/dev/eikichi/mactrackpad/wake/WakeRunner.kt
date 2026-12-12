package dev.eikichi.mactrackpad.wake

import android.content.Context
import android.util.Log
import dev.eikichi.mactrackpad.net.ConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface WakeState {
    data object Idle : WakeState
    data class Working(val elapsedSec: Int) : WakeState
    data object Success : WakeState
    data class Failed(val message: String) : WakeState
}

/** Process-wide owner of the wake procedure so it survives TileService unbind and ViewModel churn. */
object WakeRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<WakeState>(WakeState.Idle)
    val state: StateFlow<WakeState> = _state.asStateFlow()
    private var resetJob: Job? = null

    // Only the current activity's manager is registered. The tile can also run
    // without an activity, in which case Waker does the authenticated probe.
    private var live: ConnectionManager? = null
    fun attach(manager: ConnectionManager) { live = manager }
    fun detach(manager: ConnectionManager) { if (live === manager) live = null }

    /** Starts a wake unless one is already Working. Returns false if ignored. */
    fun start(context: Context): Boolean {
        if (_state.value is WakeState.Working) return false
        resetJob?.cancel()
        _state.value = WakeState.Working(0)
        val app = context.applicationContext
        scope.launch {
            val r = runCatching {
                if (live?.wakeIfConnected() == true) WakeResult.Success
                else Waker(app).wake { ms -> _state.value = WakeState.Working((ms / 1000).toInt()) }
            }.getOrElse {
                Log.w("Wake", "wake failed", it)
                WakeResult.Failed(WakeController.FAIL_MESSAGE)
            }
            _state.value = when (r) {
                is WakeResult.Success -> WakeState.Success
                is WakeResult.Failed -> WakeState.Failed(r.message)
            }
            resetJob = launch {
                delay(4000)
                if (_state.value !is WakeState.Working) _state.value = WakeState.Idle
            }
        }
        return true
    }
}
