package dev.eikichi.mactrackpad.gesture

import android.view.KeyEvent
import dev.eikichi.mactrackpad.protocol.Message

enum class VolumeMode { MOUSE, APP_SWITCH }

sealed interface VolumeAction {
    data class Button(val button: String, val down: Boolean) : VolumeAction
    /** One-shot key message (APP_SWITCH mode). */
    data class Shortcut(val message: Message) : VolumeAction
}

/**
 * Pure mapping of hardware volume KeyEvents. MOUSE: press/release mouse buttons. APP_SWITCH:
 * volume up = ⌘Tab, volume down = ⌘⇧Tab, fired once per press. The Activity feeds
 * dispatchKeyEvent here; when this returns consumed=true it must swallow the event so the
 * system volume does not change. Only active while the app has focus.
 */
class VolumeButtonMapper(
    var upButton: String = "l",
    var downButton: String = "r",
) {
    private val down = HashMap<Int, String>() // keyCode → button currently held (MOUSE only)

    var mode: VolumeMode = VolumeMode.MOUSE
        set(v) { field = v; down.clear() }

    val isAnyDown: Boolean get() = down.isNotEmpty()

    private fun isVolume(keyCode: Int) = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    private fun buttonFor(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> upButton
        KeyEvent.KEYCODE_VOLUME_DOWN -> downButton
        else -> null
    }

    private fun shortcutFor(keyCode: Int): Message = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> Message.Key("tab", listOf("cmd"))
        else -> Message.Key("tab", listOf("cmd", "shift"))
    }

    fun onKeyDown(keyCode: Int, repeatCount: Int): Pair<Boolean, List<VolumeAction>> {
        if (!isVolume(keyCode)) return false to emptyList()
        if (mode == VolumeMode.APP_SWITCH) {
            return true to if (repeatCount == 0) listOf(VolumeAction.Shortcut(shortcutFor(keyCode))) else emptyList()
        }
        val b = buttonFor(keyCode)!!
        if (repeatCount == 0 && !down.containsKey(keyCode)) {
            down[keyCode] = b
            return true to listOf(VolumeAction.Button(b, true))
        }
        return true to emptyList()
    }

    fun onKeyUp(keyCode: Int): Pair<Boolean, List<VolumeAction>> {
        if (!isVolume(keyCode)) return false to emptyList()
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
