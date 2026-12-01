package com.androidremote.domain.keyboard

import com.androidremote.domain.model.KeyboardModifierMask

/**
 * Explicit logical state for each keyboard modifier key (Phase D.5.1.2 Checkpoint B).
 */
enum class ModifierKeyState {
    RELEASED,
    HELD,
    LATCHED,
    PENDING_RELEASE
}

/**
 * Snapshot of the exact differential transition produced when modifier state changes.
 */
data class ModifierStateTransition(
    val previousWireMask: Int,
    val newWireMask: Int,
    val pressedBits: Int,
    val releasedBits: Int
) {
    val changed: Boolean get() = previousWireMask != newWireMask
}

/**
 * Unified, deterministic modifier state model for Ctrl, Shift, Alt and Win (Phase D.5.1.2).
 *
 * Guarantees:
 * - Supports simultaneous modifiers (e.g. Ctrl + Shift).
 * - Mouse clicks, trackpad taps and mouse button locks NEVER implicitly clear held/latched modifiers.
 * - Releasing a modifier emits exactly one release transition (no duplicate KEY_UP).
 * - Disconnect or channel switch resets all modifiers safely to RELEASED and emits a single release back to 0.
 */
class ModifierStateModel {
    private val states = mutableMapOf(
        KeyboardModifierMask.CTRL to ModifierKeyState.RELEASED,
        KeyboardModifierMask.ALT to ModifierKeyState.RELEASED,
        KeyboardModifierMask.SHIFT to ModifierKeyState.RELEASED,
        KeyboardModifierMask.WIN to ModifierKeyState.RELEASED
    )

    private var lastWireMask: Int = KeyboardModifierMask.NONE

    fun stateOf(modifierBit: Int): ModifierKeyState =
        states[modifierBit] ?: ModifierKeyState.RELEASED

    fun currentWireMask(): Int {
        var mask = KeyboardModifierMask.NONE
        for ((bit, st) in states) {
            if (st == ModifierKeyState.HELD || st == ModifierKeyState.LATCHED) {
                mask = mask or bit
            }
        }
        return mask
    }

    fun setState(modifierBit: Int, newState: ModifierKeyState): ModifierStateTransition {
        if (modifierBit !in states.keys) {
            return ModifierStateTransition(lastWireMask, lastWireMask, 0, 0)
        }
        states[modifierBit] = newState
        return commitTransition()
    }

    fun toggleLatched(modifierBit: Int): ModifierStateTransition {
        val next = when (stateOf(modifierBit)) {
            ModifierKeyState.RELEASED, ModifierKeyState.PENDING_RELEASE -> ModifierKeyState.LATCHED
            ModifierKeyState.HELD, ModifierKeyState.LATCHED -> ModifierKeyState.RELEASED
        }
        return setState(modifierBit, next)
    }

    /**
     * Synchronizes the model directly from a composite bitmask (e.g. from Compose keyboard state)
     * without duplicating press or release transitions.
     */
    fun syncFromMask(targetMask: Int): ModifierStateTransition {
        val sanitized = targetMask and VALID_MASK
        for (bit in states.keys) {
            states[bit] = if ((sanitized and bit) != 0) ModifierKeyState.LATCHED else ModifierKeyState.RELEASED
        }
        return commitTransition()
    }

    /**
     * Called on disconnect, app backgrounding, or transport switch so no modifier can stay stuck.
     */
    fun resetOnDisconnect(): ModifierStateTransition {
        for (bit in states.keys) {
            states[bit] = ModifierKeyState.RELEASED
        }
        return commitTransition()
    }

    private fun commitTransition(): ModifierStateTransition {
        val prev = lastWireMask
        val next = currentWireMask()
        lastWireMask = next
        val pressed = next and prev.inv()
        val released = prev and next.inv()
        return ModifierStateTransition(
            previousWireMask = prev,
            newWireMask = next,
            pressedBits = pressed,
            releasedBits = released
        )
    }

    companion object {
        const val VALID_MASK: Int =
            KeyboardModifierMask.CTRL or
                KeyboardModifierMask.ALT or
                KeyboardModifierMask.SHIFT or
                KeyboardModifierMask.WIN
    }
}
