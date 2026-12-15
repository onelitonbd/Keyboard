import com.example.keyboard.KeyboardLayout

fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS  $name")
    }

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

    test("top row pairs q through p with 1 through 0 in order") {
        check(KeyboardLayout.LETTER_ROW1 == "qwertyuiop")
        check(KeyboardLayout.NUMBERS == "1234567890")
        check(KeyboardLayout.LETTER_ROW1.zip(KeyboardLayout.NUMBERS) == listOf(
            'q' to '1', 'w' to '2', 'e' to '3', 'r' to '4', 't' to '5',
            'y' to '6', 'u' to '7', 'i' to '8', 'o' to '9', 'p' to '0'
        ))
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

    test("shift tap: off -> one-shot -> caps lock -> off") {
        check(KeyboardLayout.nextShiftTap(KeyboardLayout.ShiftMode.OFF) == KeyboardLayout.ShiftMode.ONE_SHOT)
        check(KeyboardLayout.nextShiftTap(KeyboardLayout.ShiftMode.ONE_SHOT) == KeyboardLayout.ShiftMode.CAPS_LOCK)
        check(KeyboardLayout.nextShiftTap(KeyboardLayout.ShiftMode.CAPS_LOCK) == KeyboardLayout.ShiftMode.OFF)
    }

    test("one-shot shift resets to off after a character is committed") {
        check(KeyboardLayout.afterCommit(KeyboardLayout.ShiftMode.ONE_SHOT) == KeyboardLayout.ShiftMode.OFF)
        check(KeyboardLayout.afterCommit(KeyboardLayout.ShiftMode.CAPS_LOCK) == KeyboardLayout.ShiftMode.CAPS_LOCK)
        check(KeyboardLayout.afterCommit(KeyboardLayout.ShiftMode.OFF) == KeyboardLayout.ShiftMode.OFF)
    }

    test("caps lock stays on until explicitly released") {
        check(KeyboardLayout.afterCommit(KeyboardLayout.ShiftMode.CAPS_LOCK) == KeyboardLayout.ShiftMode.CAPS_LOCK)
        check(KeyboardLayout.nextShiftTap(KeyboardLayout.ShiftMode.CAPS_LOCK) == KeyboardLayout.ShiftMode.OFF)
    }

    test("long-press toggles caps lock") {
        check(KeyboardLayout.shiftLongPress(KeyboardLayout.ShiftMode.OFF) == KeyboardLayout.ShiftMode.CAPS_LOCK)
        check(KeyboardLayout.shiftLongPress(KeyboardLayout.ShiftMode.ONE_SHOT) == KeyboardLayout.ShiftMode.CAPS_LOCK)
        check(KeyboardLayout.shiftLongPress(KeyboardLayout.ShiftMode.CAPS_LOCK) == KeyboardLayout.ShiftMode.OFF)
    }

    test("auto-capitalize produces a one-shot shift") {
        check(KeyboardLayout.autoCapitalizeMode() == KeyboardLayout.ShiftMode.ONE_SHOT)
    }

    test("only off mode is unshifted") {
        // isShifted() is a member extension; exercise it through KeyboardLayout scope.
        KeyboardLayout.run {
            check(!KeyboardLayout.ShiftMode.OFF.isShifted())
            check(KeyboardLayout.ShiftMode.ONE_SHOT.isShifted())
            check(KeyboardLayout.ShiftMode.CAPS_LOCK.isShifted())
        }
    }

    println("\n$passed keyboard layout tests passed.")
}
