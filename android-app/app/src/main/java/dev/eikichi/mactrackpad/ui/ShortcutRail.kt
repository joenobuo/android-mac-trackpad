package dev.eikichi.mactrackpad.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardTab
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.SpaceBar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.eikichi.mactrackpad.protocol.Message
import dev.eikichi.mactrackpad.text.ShortcutRailState
import dev.eikichi.mactrackpad.text.Modifier as KeyMod

enum class RailSide { RIGHT, LEFT }

/** Rail entries: a modifier (tap = sticky, long-press = hold) or a plain key (tap = press once). */
private sealed interface RailItem {
    data class Mod(val m: KeyMod, val label: String) : RailItem
    data class Key(val key: String, val label: String? = null, val icon: ImageVector? = null, val desc: String) : RailItem
}

private val railItems: List<RailItem> = listOf(
    RailItem.Mod(KeyMod.CMD, "⌘"),
    RailItem.Mod(KeyMod.SHIFT, "⇧"),
    RailItem.Mod(KeyMod.CTRL, "⌃"),
    RailItem.Mod(KeyMod.OPT, "⌥"),
    RailItem.Key("tab", icon = Icons.AutoMirrored.Outlined.KeyboardTab, desc = "Tab"),
    RailItem.Key("@", label = "@", desc = "@"),
    RailItem.Key("space", icon = Icons.Outlined.SpaceBar, desc = "Space"),
    RailItem.Key("esc", label = "esc", desc = "Esc"),
    RailItem.Key("left", icon = Icons.Outlined.ChevronLeft, desc = "左"),
    RailItem.Key("right", icon = Icons.Outlined.ChevronRight, desc = "右"),
)

/**
 * Vertical shortcut rail. [state] is owned by the caller (so safety hooks can release holds);
 * call [onStateChanged] after every mutation so the caller recomposes button colors.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShortcutRail(
    state: ShortcutRailState,
    onSend: (Message) -> Unit,
    onStateChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val cs = MaterialTheme.colorScheme

    fun emit(msgs: List<Message>, changed: Boolean = true) {
        if (changed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        msgs.forEach(onSend)
        onStateChanged()
    }

    Surface(
        modifier = modifier.width(72.dp),
        color = cs.surfaceContainerHigh,
        shape = RoundedCornerShape(20.dp),
        tonalElevation = 3.dp,
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (item in railItems) when (item) {
                is RailItem.Mod -> {
                    val held = item.m in state.held
                    val sticky = item.m in state.sticky
                    val (bg, fg) = when {
                        held -> cs.primaryContainer to cs.onPrimaryContainer
                        sticky -> cs.secondaryContainer to cs.onSecondaryContainer
                        else -> cs.surfaceContainerHighest to cs.onSurface
                    }
                    RailButton(
                        bg = bg,
                        onClick = {
                            val beforeSticky = item.m in state.sticky
                            val beforeHeld = item.m in state.held
                            val msgs = state.tapModifier(item.m)
                            val changed = msgs.isNotEmpty() ||
                                (item.m in state.sticky) != beforeSticky ||
                                (item.m in state.held) != beforeHeld
                            emit(msgs, changed)
                        },
                        onLongClick = { emit(state.longPressModifier(item.m)) },
                    ) {
                        Text(
                            item.label,
                            color = fg,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (held) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                }
                is RailItem.Key -> RailButton(
                    bg = cs.surfaceContainerHighest,
                    onClick = { emit(state.tap(item.key)) },
                    onLongClick = { emit(state.tap(item.key)) },
                ) {
                    if (item.icon != null) Icon(item.icon, contentDescription = item.desc, tint = cs.onSurface, modifier = Modifier.size(22.dp))
                    else Text(item.label!!, color = cs.onSurface, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailButton(
    bg: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The thin always-visible edge affordance; turns primary while a modifier is held. */
@Composable
fun RailHandle(held: Boolean, modifier: Modifier = Modifier) {
    val c = if (held) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    Box(modifier.width(4.dp).height(48.dp).clip(RoundedCornerShape(2.dp)).background(c))
}
