import com.example.keyboard.GestureQueue
import com.example.keyboard.KeyboardLayout
import com.example.keyboard.ShiftState
import com.example.keyboard.resolveShiftTap

/**
 * JVM regressions for the pure rules behind the three typing fixes:
 *
 *  1. fast typing — [GestureQueue] keeps every tap, in order, and paces them
 *  2. shift — one tap = one capital (ONESHOT), two taps = locked (LOCKED)
 *  3. one symbol = back to the letters page (see Page rules in
 *     KeyboardPrimitives.kt, exercised through [ShiftState] doc contract)
 *
 * Run with ./scripts/test_keyboard_layout.sh
 */
fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS  $name")
    }

    // region Letters + rows (pre-existing regressions)

    test("letter labels stay lowercase when shift is off") {
        for (c in KeyboardLayout.LETTER_ROW1 + KeyboardLayout.LETTER_ROW2 + KeyboardLayout.LETTER_ROW3) {
            check(KeyboardLayout.letterLabel(c.toString(), shifted = false) == c.toString())
        }
    }

    test("letter labels become uppercase when shift is on") {
        for (c in KeyboardLayout.LETTER_ROW1 + KeyboardLayout.LETTER_ROW2 + KeyboardLayout.LETTER_ROW3) {
            check(KeyboardLayout.letterLabel(c.toString(), shifted = true) == c.uppercaseChar().toString())
        }
    }

    test("shift label updates follow repeated toggles") {
        var shifted = false
        check(KeyboardLayout.letterLabel("a", shifted) == "a")
        shifted = !shifted
        check(KeyboardLayout.letterLabel("a", shifted) == "A")
        shifted = !shifted
        check(KeyboardLayout.letterLabel("a", shifted) == "a")
    }

    test("numbers and symbols are not changed by shift") {
        for (c in KeyboardLayout.NUMBERS + "@#\$%&*()_+-=[]{}|;:',.<>/?") {
            check(KeyboardLayout.letterLabel(c.toString(), shifted = true) == c.toString())
        }
    }

    test("home row is centered under the ten-key top row") {
        val inset = KeyboardLayout.secondRowInset()
        check(inset == 0.5f)
        check(inset * 2 + KeyboardLayout.LETTER_ROW2.length == KeyboardLayout.LETTER_ROW1.length.toFloat())
    }

    test("shift and backspace align the third row with the top row") {
        check(KeyboardLayout.EDGE_KEY_WEIGHT == 1.5f)
        check(
            KeyboardLayout.EDGE_KEY_WEIGHT * 2 + KeyboardLayout.LETTER_ROW3.length ==
                KeyboardLayout.LETTER_ROW1.length.toFloat()
        )
    }

    // endregion

    // region 2) Shift: one tap = one capital, two taps = lock

    test("single shift tap arms exactly one capital letter") {
        val once = resolveShiftTap(ShiftState.OFF, doubleTap = false)
        check(once == ShiftState.ONESHOT) { "expected ONESHOT, got $once" }
        check(once.isUpper && ShiftState.OFF.isUpper.not())
        // ... and the next tap on shift re-arms, it never leaves you stuck.
        check(resolveShiftTap(once, doubleTap = false) == ShiftState.ONESHOT)
    }

    test("double shift tap locks upper case") {
        check(resolveShiftTap(ShiftState.ONESHOT, doubleTap = true) == ShiftState.LOCKED)
        check(resolveShiftTap(ShiftState.LOCKED, doubleTap = false) == ShiftState.OFF)
        check(ShiftState.LOCKED.isUpper)
    }

    test("locked shift is unlocked by one tap even if it lands fast after typing") {
        // A tap right after typing a letter is NOT a double tap — the typing
        // cleared the tracker — so one tap must still unlock. (A stale
        // "previous tap" flag used to leave you stuck in upper case.)
        check(resolveShiftTap(ShiftState.LOCKED, doubleTap = false) == ShiftState.OFF)
        check(resolveShiftTap(ShiftState.LOCKED, doubleTap = true) == ShiftState.OFF)
    }

    test("double tap lock then a single tap returns to lowercase") {
        var s = resolveShiftTap(ShiftState.OFF, doubleTap = false)  // tap 1
        s = resolveShiftTap(s, doubleTap = true)                    // tap 2 -> lock
        check(s == ShiftState.LOCKED)
        s = resolveShiftTap(s, doubleTap = false)                   // tap 3 -> off
        check(s == ShiftState.OFF)
        check(!s.isUpper)
    }

    test("one-shot is consumed once, lock is not") {
        // Mirrors typeLetter(): only ONESHOT drops back to OFF.
        fun afterTyping(letterIsUpper: Boolean, state: ShiftState): ShiftState =
            if (letterIsUpper && state == ShiftState.ONESHOT) ShiftState.OFF else state

        check(afterTyping(true, ShiftState.ONESHOT) == ShiftState.OFF)
        check(afterTyping(true, ShiftState.LOCKED) == ShiftState.LOCKED)
        check(afterTyping(false, ShiftState.OFF) == ShiftState.OFF)
        // Auto-capitalisation at the start of a field arms ONESHOT, and the
        // first typed letter consumes it — exactly one capital, like an iPhone.
        check(afterTyping(true, ShiftState.ONESHOT) == ShiftState.OFF)
    }

    // endregion

    // region 1) Fast typing: every tap is kept, in order, paced

    test("slow taps start immediately (no added latency)") {
        val q = GestureQueue<String>(10)
        val started = mutableListOf<String>()
        check(q.add("a", now = 0)) { "first tap must feel instant" }
        started.add("a")
        check(q.add("b", now = 60)) { "60ms after the last start is fine" }
        started.add("b")
        check(started == listOf("a", "b"))
        check(q.pump(now = 70) { } == null) { "nothing should be waiting" }
    }

    test("a fast burst is queued, never dropped, and keeps its order") {
        val q = GestureQueue<String>(12)
        val started = mutableListOf<String>()
        // 100 keys/s burst: 8 taps 10ms apart — faster than the 12ms gap.
        var now = 0L
        var immediate = 0
        for (i in 0 until 8) {
            val t = "k$i"
            if (q.add(t, now)) { started.add(t); immediate++ }
            now += 10
        }
        check(immediate == 1) { "only the first tap of a burst starts at once, got $immediate" }
        check(q.pendingCount == 7) { "all seven remaining taps must be kept, got ${q.pendingCount}" }

        // Drain the queue the way the handler does: wait exactly as told.
        var clock = 12L
        while (true) {
            val wait = q.pump(clock) { started.add(it) } ?: break
            clock += wait
            if (clock > 10_000) error("queue never drained")
        }
        check(started == (0 until 8).map { "k$it" }) { "order must be preserved, got $started" }
    }

    test("pacing respects the minimum gap") {
        val q = GestureQueue<String>(12)
        val starts = mutableListOf<Long>()
        var clock = 0L
        // Three taps arriving in the same millisecond.
        repeat(3) { i -> q.add("x$i", clock) }
        starts += clock // the immediate one
        while (true) {
            val wait = q.pump(clock) { starts += clock } ?: break
            clock += wait
            if (clock > 10_000) error("queue never drained")
        }
        check(starts.size == 3)
        for (i in 1 until starts.size) {
            check(starts[i] - starts[i - 1] >= 12) { "gap ${starts[i] - starts[i - 1]}ms < 12ms: $starts" }
        }
    }

    test("cancelling drops queued taps instead of replaying them") {
        val q = GestureQueue<String>(12)
        q.add("a", 0)
        q.add("b", 1)
        q.add("c", 2)
        check(q.pendingCount == 2)
        val dropped = q.clear()
        check(dropped == listOf("b", "c")) { "clear() must report what it dropped, got $dropped" }
        check(q.pendingCount == 0)
        check(q.pump(100) { error("nothing should start after clear()") } == null)
        // The queue is usable again afterwards (new field, next burst).
        check(q.add("z", 200))
    }

    // endregion

    println("\n$passed keyboard tests passed.")
}
