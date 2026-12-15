import com.example.keyboard.AsyncStamp
import com.example.keyboard.KeyboardUiState
import com.example.keyboard.ToolbarMode

fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS  $name")
    }
    test("typing replaces the tool row with exactly one suggestion row") {
        check(KeyboardUiState.toolbar(false, false, true) == ToolbarMode.TOOLS)
        check(KeyboardUiState.toolbar(false, true, true) == ToolbarMode.SUGGESTIONS)
        check(KeyboardUiState.toolbar(false, true, false) == ToolbarMode.TOOLS)
    }
    test("recording and transcribing always take precedence over suggestions") {
        for (typing in listOf(false, true)) for (allowed in listOf(false, true)) {
            check(KeyboardUiState.toolbar(true, typing, allowed) == ToolbarMode.VOICE)
        }
    }
    test("current word stays centered with at most two distinct alternatives") {
        check(KeyboardUiState.suggestionSlots("hel", listOf("hello", "hel", "hello", "help", "held")) ==
            listOf("hello", "hel", "help"))
        check(KeyboardUiState.suggestionSlots("আমি", emptyList()) == listOf(null, "আমি", null))
        check(KeyboardUiState.suggestionSlots(null, listOf("stale")) == listOf(null, null, null))
    }
    test("candidate replacement requires the current collapsed composing range") {
        check(KeyboardUiState.hasVerifiedComposingRange("আমি", 8, 8, 5, 8))
        check(!KeyboardUiState.hasVerifiedComposingRange("আমি", 8, 9, 5, 8))
        check(!KeyboardUiState.hasVerifiedComposingRange("আমি", 7, 7, 5, 8))
        check(!KeyboardUiState.hasVerifiedComposingRange("আমি", 8, 8, -1, -1))
        check(!KeyboardUiState.hasVerifiedComposingRange("আমার", 8, 8, 5, 8))
        check(!KeyboardUiState.hasVerifiedComposingRange(null, 8, 8, 5, 8))
    }
    test("a live cursor move or selection invalidates composing without relying on a callback") {
        check(!KeyboardUiState.compositionDisplaced("আমি", null, "আমি"))
        check(KeyboardUiState.compositionDisplaced("আমি", null, "আম"))
        check(KeyboardUiState.compositionDisplaced("আমি", "selected", "আমি"))
        check(!KeyboardUiState.compositionDisplaced("আমি", null, null)) // editor could not report text
    }
    test("numeric, date, and phone fields stay on their symbol page") {
        check(!KeyboardUiState.returnToLetters(pageIsLetters = false, numericField = true))
        check(KeyboardUiState.returnToLetters(pageIsLetters = false, numericField = false))
        check(!KeyboardUiState.returnToLetters(pageIsLetters = true, numericField = false))
    }
    test("stale suggestion and voice responses cannot cross editor sessions") {
        val stamp = AsyncStamp(editorSession = 7, revision = 12)
        check(stamp.isCurrent(7, 12, alive = true, allowed = true))
        check(!stamp.isCurrent(8, 12, alive = true, allowed = true)) // new field
        check(!stamp.isCurrent(7, 13, alive = true, allowed = true)) // newer request/cancel
        check(!stamp.isCurrent(7, 12, alive = false, allowed = true)) // IME destroyed
        check(!stamp.isCurrent(7, 12, alive = true, allowed = false)) // private field
    }
    println("\n$passed keyboard UI state tests passed.")
}
