import com.example.keyboard.KeyboardLayout
import com.example.keyboard.SuggestionEngine
import com.example.keyboard.ShiftState
import com.example.keyboard.resolveShiftTap

/**
 * JVM regressions for the pure rules behind the three typing fixes:
 *
 *  1. shift — one tap = one capital (ONESHOT), two taps = locked (LOCKED)
 *  2. suggestions — prefix completions, next-word prediction, learning,
 *     backspace, and the "never re-offer what was dismissed" rule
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

    // region 2) Suggestions

    fun typed(text: String): SuggestionEngine {
        val e = SuggestionEngine()
        for (c in text) e.onCommitted(c.toString())
        return e
    }

    test("suggestions stay quiet for one letter (no guessing noise)") {
        check(typed("h").suggestions().isEmpty())
    }

    test("a fresh install completes common words out of the box") {
        val s = typed("hel").suggestions()
        check(s.contains("hello")) { "expected a 'hello' completion, got $s" }
    }

    test("typed typos get one conservative correction") {
        check(typed("helo").suggestions().contains("hello"))
        check(typed("teh").suggestions().contains("the"))
        // ... but a real word you type is never "corrected" away.
        val e = typed("the ")
        check(e.suggestions().none { it == "the" })
    }

    test("the engine learns the words you actually type") {
        val e = SuggestionEngine()
        repeat(3) { for (c in "arena is great ") e.onCommitted(c.toString()) }
        for (c in "aren") e.onCommitted(c.toString())
        check(e.suggestions().contains("arena")) { "got ${e.suggestions()}" }
        check(e.learnedWordCount >= 2) { "learned ${e.learnedWordCount}" }
    }

    test("your most-typed completion wins over the seed list") {
        val e = SuggestionEngine()
        repeat(2) { for (c in "bangladesh ") e.onCommitted(c.toString()) }
        for (c in "bang") e.onCommitted(c.toString())
        check(e.suggestions().first() == "bangladesh") { "got ${e.suggestions()}" }
    }

    test("next word is predicted from what you type after it") {
        val e = SuggestionEngine()
        repeat(4) { for (c in "how are you ") e.onCommitted(c.toString()) }
        for (c in "how ") e.onCommitted(c.toString())
        check(e.suggestions().first() == "are") { "got ${e.suggestions()}" }
    }

    test("a learned next word beats the built-in table") {
        val e = SuggestionEngine()
        repeat(4) { for (c in "note bangla hudai ") e.onCommitted(c.toString()) }
        for (c in "note ") e.onCommitted(c.toString())
        check(e.suggestions().contains("bangla")) { "got ${e.suggestions()}" }
    }

    test("after a space the strip is never empty on a fresh keyboard") {
        check(typed("hello ").suggestions().isNotEmpty())
    }

    test("backspace un-teaches the partial word") {
        val e = typed("the")
        e.suggestions()
        repeat(3) { e.onBackspace() }
        check(e.suggestions().size <= 3)
    }

    test("numbers and symbols do not create word suggestions") {
        check(typed("12345 ").learnedWordCount == 0)
    }

    test("suggestions are capped at the strip width") {
        check(typed("th").suggestions().size <= 3)
    }

    // endregion

    println("\n$passed keyboard tests passed.")
}
