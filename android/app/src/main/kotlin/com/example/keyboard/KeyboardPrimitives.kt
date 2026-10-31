package com.example.keyboard

import java.util.ArrayDeque

/**
 * Pure (Android-free) state rules for the keyboard: which page is showing and
 * what a Shift tap does.
 *
 * Deliberately free of Android imports so the regressions in
 * `test/keyboard/KeyboardLayoutTest.kt` run on the JVM without an emulator.
 */

/** Which key page is showing. */
internal enum class Page { LETTERS, SYMBOLS_1, SYMBOLS_2 }

/**
 * Shift behaviour — Gboard/iPhone style:
 *
 *  - tap once  → [ONESHOT]: the very next letter is upper-case, then the
 *    keyboard drops back to lower-case by itself.
 *  - tap twice → [LOCKED]: stays upper-case until Shift is tapped again.
 *  - tap again → [OFF].
 *
 * Auto-capitalisation (after `. ! ?` + space, or at the start of a field)
 * also arms [ONESHOT], so the next typed letter is capitalised.
 */
internal enum class ShiftState {
    OFF,
    ONESHOT,
    LOCKED;

    /** True when letters should be committed upper-case and labels shown so. */
    val isUpper: Boolean get() = this != OFF

    companion object {
        /** Two Shift taps closer than this count as the double-tap (lock). */
        const val DOUBLE_TAP_MS = 700L
    }
}

/**
 * The state after a Shift tap.
 *
 * @param current   state before the tap
 * @param doubleTap true when this tap arrived within
 *        [ShiftState.DOUBLE_TAP_MS] of the previous Shift tap and nothing
 *        else was typed in between
 */
internal fun resolveShiftTap(current: ShiftState, doubleTap: Boolean): ShiftState = when {
    current == ShiftState.LOCKED -> ShiftState.OFF
    doubleTap -> ShiftState.LOCKED
    // A fresh single tap always means "one capital letter next" — including
    // when an earlier one-shot is still armed (a stale arm must never leave
    // the user stuck on a page they cannot clear in one tap).
    else -> ShiftState.ONESHOT
}
