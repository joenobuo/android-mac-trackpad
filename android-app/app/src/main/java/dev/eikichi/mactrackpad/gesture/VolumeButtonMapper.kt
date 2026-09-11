package dev.eikichi.mactrackpad.gesture

import android.view.KeyEvent

sealed interface VolumeAction {
    data class Button(val button: String, val down: Boolean) : VolumeAction
}

/**
 * Pure mapping of hardware volume KeyEvents to mouse-button actions. The Activity feeds
 * dispatchKeyEvent here; when this returns consumed=true it must swallow the event so the
 * system volume does not change. Only active while the app has focus.
 */
class VolumeButtonMapper(
    var upButton: String = "l",
    var downButton: String = "r",
) {
    private val down = HashMap<Int, String>() // keyCode → button currently held

    val isAnyDown: Boolean get() = down.isNotEmpty()

    private fun buttonFor(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> upButton
        KeyEvent.KEYCODE_VOLUME_DOWN -> downButton
        else -> null
    }

    fun onKeyDown(keyCode: Int, repeatCount: Int): Pair<Boolean, List<VolumeAction>> {
        val b = buttonFor(keyCode) ?: return false to emptyList()
        if (repeatCount == 0 && !down.containsKey(keyCode)) {
            down[keyCode] = b
            return true to listOf(VolumeAction.Button(b, true))
        }
        return true to emptyList()
    }

    fun onKeyUp(keyCode: Int): Pair<Boolean, List<VolumeAction>> {
        val b = buttonFor(keyCode) ?: return false to emptyList()
        val held = down.remove(keyCode)
        return if (held != null) true to listOf(VolumeAction.Button(held, false))
        else true to emptyList()
    }

    fun onFocusLost(): List<VolumeAction> {
        if (down.isEmpty()) return emptyList()
        val out = down.values.map { VolumeAction.Button(it, false) }
        down.clear()
        return out
    }
}
