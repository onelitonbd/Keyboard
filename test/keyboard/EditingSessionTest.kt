import android.text.InputType
import com.example.keyboard.AvroGrammar
import com.example.keyboard.ComposingEditor
import com.example.keyboard.ComposingSession
import com.example.keyboard.EditorPolicy
import com.example.keyboard.KeyboardLanguage
import com.example.keyboard.KeyboardUiState
import com.example.keyboard.PhoneticEngine
import java.io.File

private class FakeEditor(initial: String = "") : ComposingEditor {
    var text = initial
        private set
    var selectionStart = initial.length
        private set
    var selectionEnd = initial.length
        private set
    var composingStart: Int? = null
        private set
    private var composingEnd: Int? = null
    var supportsComposing = true
    var supportsCommit = true

    fun select(start: Int, end: Int) {
        selectionStart = start
        selectionEnd = end
        // Android editors may retain the old composing span after a cursor move.
    }

    fun selectedText(): String? = if (selectionStart == selectionEnd) null else
        text.substring(minOf(selectionStart, selectionEnd), maxOf(selectionStart, selectionEnd))

    fun textBeforeCursor(length: Int): String {
        val cursor = minOf(selectionStart, selectionEnd)
        return text.substring(maxOf(0, cursor - length), cursor)
    }

    private fun replace(start: Int, end: Int, value: String) {
        text = text.substring(0, start) + value + text.substring(end)
        selectionStart = start + value.length
        selectionEnd = selectionStart
    }

    override fun setComposing(text: String): Boolean {
        if (!supportsComposing) return false
        val start = composingStart ?: minOf(selectionStart, selectionEnd)
        val end = composingEnd ?: maxOf(selectionStart, selectionEnd)
        replace(start, end, text)
        composingStart = start
        composingEnd = start + text.length
        return true
    }

    override fun commit(text: String): Boolean {
        if (!supportsCommit) return false
        val start = composingStart ?: minOf(selectionStart, selectionEnd)
        val end = composingEnd ?: maxOf(selectionStart, selectionEnd)
        replace(start, end, text)
        composingStart = null
        composingEnd = null
        return true
    }

    override fun finishComposing(): Boolean {
        composingStart = null
        composingEnd = null
        return true
    }
}

fun main(args: Array<String>) {
    require(args.size == 1)
    val engine = PhoneticEngine(AvroGrammar.parse(File(args[0]).readText()))
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS  $name")
    }

    test("Bangla composition updates and undoes a phonetic keystroke") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        for (c in "ami") check(session.type(c.toString(), KeyboardLanguage.BANGLA, editor))
        check(editor.text == "আমি" && session.raw == "ami")
        check(session.backspace(editor) && editor.text == "আম")
        check(session.backspace(editor) && editor.text == "আ")
        check(session.backspace(editor) && editor.text.isEmpty() && !session.active)
    }
    test("word boundaries finish Bangla once without duplicating it") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        for (c in "ami") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        session.finish(editor)
        editor.commit(" ")
        for (c in "bangla") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        session.finish(editor)
        check(editor.text == "আমি বাংলা" && !session.active)
    }
    test("candidate replaces only the active word") {
        val editor = FakeEditor("say ")
        val session = ComposingSession(engine::convert)
        for (c in "hel") session.type(c.toString(), KeyboardLanguage.ENGLISH, editor)
        check(session.accept("hello", editor))
        check(editor.text == "say hello" && !session.active)
    }
    test("typing over a selection preserves the surrounding text") {
        val editor = FakeEditor("say world!").apply { select(4, 9) }
        val session = ComposingSession(engine::convert)
        for (c in "bangla") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        session.finish(editor)
        check(editor.text == "say বাংলা!")
    }
    test("typing in the middle preserves the suffix") {
        val editor = FakeEditor("say world!").apply { select(4, 4) }
        val session = ComposingSession(engine::convert)
        for (c in "ami") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        check(editor.text == "say আমিworld!")
    }
    test("a selection after composition preserves the old word and replaces only the selection") {
        val editor = FakeEditor("say existing!").apply { select(4, 4) }
        val session = ComposingSession(engine::convert)
        for (c in "ami") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        editor.select(7, 15) // select existing; the old composing span is still present
        if (KeyboardUiState.compositionDisplaced(session.displayed, editor.selectedText(),
                editor.textBeforeCursor(session.displayed.length))) session.finish(editor)
        for (c in "tumi") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        check(editor.text == "say আমিতুমি!")
    }
    test("a cursor move after composition does not overwrite the old word") {
        val editor = FakeEditor("say ")
        val session = ComposingSession(engine::convert)
        for (c in "ami") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        editor.select(0, 0)
        if (KeyboardUiState.compositionDisplaced(session.displayed, editor.selectedText(),
                editor.textBeforeCursor(session.displayed.length))) session.finish(editor)
        session.type("x", KeyboardLanguage.ENGLISH, editor)
        check(editor.text == "xsay আমি")
    }
    test("rejected candidate commits leave the composed word intact") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        for (c in "hel") session.type(c.toString(), KeyboardLanguage.ENGLISH, editor)
        editor.supportsCommit = false
        check(!session.accept("hello", editor))
        check(editor.text == "hel" && session.active && session.raw == "hel")
    }
    test("language change finishes the previous word without losing text") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        for (c in "ami") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        session.type("x", KeyboardLanguage.ENGLISH, editor)
        check(editor.text == "আমিx" && session.raw == "x")
    }
    test("editor restart finishes an old composing span before starting another word") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        for (c in "ami") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        session.startEditor(editor)
        check(editor.text == "আমি" && editor.composingStart == null && !session.active)
        session.type("x", KeyboardLanguage.ENGLISH, editor)
        check(editor.text == "আমিx")
    }
    test("very long words start a new span without losing the existing text") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        repeat(65) { check(session.type("a", KeyboardLanguage.ENGLISH, editor)) }
        check(editor.text == "a".repeat(65) && session.raw == "a" && session.active)
    }
    test("a rejected composing backspace leaves existing text for normal deletion") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        for (c in "ami") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        editor.supportsComposing = false
        check(!session.backspace(editor))
        check(editor.text == "আমি" && editor.composingStart == null && session.directOnly && !session.active)
    }
    test("unsupported composing falls back to direct input without deleting earlier text") {
        val editor = FakeEditor().apply { supportsComposing = false }
        val session = ComposingSession(engine::convert)
        for (c in "ami") check(session.type(c.toString(), KeyboardLanguage.BANGLA, editor))
        check(editor.text == "ami" && session.directOnly && !session.active)
        session.startEditor()
        check(!session.directOnly)
    }
    test("composing failure after a preview keeps previous text and the new key") {
        val editor = FakeEditor()
        val session = ComposingSession(engine::convert)
        for (c in "am") session.type(c.toString(), KeyboardLanguage.BANGLA, editor)
        editor.supportsComposing = false
        check(session.type("i", KeyboardLanguage.BANGLA, editor))
        check(editor.text == "আমi" && session.directOnly && !session.active)
    }
    test("all password variations disable suggestions, phonetic composition, and voice") {
        val types = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        for (type in types) {
            val p = EditorPolicy.fromInputType(type)
            check(p.sensitive && !p.suggestions && !p.phonetic && !p.voice)
            check(!p.shouldCompose(KeyboardLanguage.ENGLISH) && !p.shouldCompose(KeyboardLanguage.BANGLA))
        }
    }
    test("numeric, URL, email, and no-suggestions fields are handled separately") {
        for (type in listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)) {
            val p = EditorPolicy.fromInputType(type)
            check(p.numeric && !p.suggestions && !p.phonetic)
        }
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) {
            val p = EditorPolicy.fromInputType(InputType.TYPE_CLASS_TEXT or variation)
            check(!p.sensitive && !p.suggestions && !p.phonetic)
        }
        val noSuggestions = EditorPolicy.fromInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        check(!noSuggestions.suggestions && noSuggestions.phonetic)
        check(!noSuggestions.shouldCompose(KeyboardLanguage.ENGLISH))
        check(noSuggestions.shouldCompose(KeyboardLanguage.BANGLA))
        check(EditorPolicy.fromInputType(InputType.TYPE_CLASS_TEXT).suggestions)
    }
    println("\n$passed editing session tests passed.")
}
