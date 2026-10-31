package com.example.keyboard

import java.util.ArrayDeque

/**
 * Pure (Android-free) state rules for the keyboard: which page is showing,
 * what a Shift tap does, and how bursts of fast taps are spaced out.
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

/**
 * Orders the callbacks of taps that arrive faster than the keyboard can
 * service them, instead of silently dropping them.
 *
 * Why this exists: committing a character forces the target app to re-layout
 * its text. When a fast typist outruns that, the framework's own input queue
 * is the thing that gives way — letters go missing. This queue keeps every
 * tap, starts them in order, and enforces a minimum [gapMs] between starts so
 * the app keeps up. Fast typing stays in sync (nothing is dropped, order is
 * preserved); only the *input* pace is capped at 1000/[gapMs] keys per second,
 * which is above what a human thumb reaches.
 */
internal class GestureQueue<T>(private val gapMs: Long) {

    private val pending = ArrayDeque<T>()
    private var nextAllowedAt = 0L

    /** Taps still waiting for their turn (used by tests/diagnostics). */
    val pendingCount: Int get() = pending.size

    /**
     * Offers a tap.
     *
     * @return true when the caller should start it immediately; false when it
     *         was queued and [pump] will start it.
     */
    fun add(item: T, now: Long): Boolean {
        if (pending.isEmpty() && now >= nextAllowedAt) {
            nextAllowedAt = now + gapMs
            return true
        }
        pending.addLast(item)
        return false
    }

    /**
     * Starts at most one queued tap (in arrival order).
     *
     * @return how long to wait before calling again, or null when the queue is
     *         empty and there is nothing left to start.
     */
    fun pump(now: Long, start: (T) -> Unit): Long? {
        if (pending.isEmpty()) return null
        if (now < nextAllowedAt) return nextAllowedAt - now
        val item = pending.removeFirst()
        nextAllowedAt = now + gapMs
        start(item)
        return if (pending.isEmpty()) null else gapMs
    }

    /** Drops every queued tap and returns them (callers restore their state). */
    fun clear(): List<T> {
        val dropped = ArrayList<T>(pending)
        pending.clear()
        nextAllowedAt = 0L
        return dropped
    }
}
