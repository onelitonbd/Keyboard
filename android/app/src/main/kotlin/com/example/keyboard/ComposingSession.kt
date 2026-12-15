package com.example.keyboard

/** Small adapter around the active Android InputConnection; also usable in JVM tests. */
internal interface ComposingEditor {
    fun setComposing(text: String): Boolean
    fun commit(text: String): Boolean
    fun finishComposing(): Boolean
}

/**
 * Owns only the currently composed word, never a field's history. Mutations are
 * recorded only after the editor accepts them. If composing isn't supported,
 * finish the existing word and fall back to direct Roman key input, without
 * deleting or duplicating the text the editor already contains.
 */
internal class ComposingSession(private val transliterate: (String) -> String) {
    var raw: String = ""
        private set
    var displayed: String = ""
        private set
    var language: KeyboardLanguage? = null
        private set
    var directOnly: Boolean = false
        private set
    val active: Boolean get() = raw.isNotEmpty()

    /** End any leftover composing span before resetting, including editor restarts. */
    fun startEditor(editor: ComposingEditor? = null) {
        finish(editor)
        directOnly = false
    }

    fun type(key: String, nextLanguage: KeyboardLanguage, editor: ComposingEditor): Boolean {
        require(key.length == 1 && (key[0] in 'A'..'Z' || key[0] in 'a'..'z'))
        if (active && (language != nextLanguage || raw.length >= MAX_RAW_LENGTH)) finish(editor)
        if (directOnly) return editor.commit(key)
        val nextRaw = raw + key
        val nextText = if (nextLanguage == KeyboardLanguage.BANGLA) transliterate(nextRaw) else nextRaw
        if (editor.setComposing(nextText)) {
            raw = nextRaw
            displayed = nextText
            language = nextLanguage
            return true
        }
        // A false result means the editor did not accept composing. Preserve its
        // existing contents and use ordinary key commits for the rest of the field.
        if (active) editor.finishComposing()
        clearWord()
        directOnly = true
        return editor.commit(key)
    }

    /** Return false when no composing deletion was possible; caller may do normal backspace. */
    fun backspace(editor: ComposingEditor): Boolean {
        if (!active) return false
        val nextRaw = raw.dropLast(1)
        val nextText = when {
            nextRaw.isEmpty() -> ""
            language == KeyboardLanguage.BANGLA -> transliterate(nextRaw)
            else -> nextRaw
        }
        if (!editor.setComposing(nextText)) {
            editor.finishComposing()
            clearWord()
            directOnly = true
            return false
        }
        if (nextRaw.isEmpty()) {
            editor.finishComposing()
            clearWord()
        } else {
            raw = nextRaw
            displayed = nextText
        }
        return true
    }

    /** The caller must first verify that the composing region and cursor still match. */
    fun accept(candidate: String, editor: ComposingEditor): Boolean {
        if (!active || candidate.isEmpty()) return false
        if (!editor.commit(candidate)) return false
        clearWord()
        return true
    }

    fun finish(editor: ComposingEditor?) {
        if (active) editor?.finishComposing()
        clearWord()
    }

    private fun clearWord() {
        raw = ""
        displayed = ""
        language = null
    }

    companion object {
        private const val MAX_RAW_LENGTH = 64
    }
}
