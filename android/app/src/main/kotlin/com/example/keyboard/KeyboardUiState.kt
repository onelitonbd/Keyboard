package com.example.keyboard

internal enum class ToolbarMode { TOOLS, SUGGESTIONS, VOICE }

/** Pure decisions shared by the Android row and its JVM regression tests. */
internal object KeyboardUiState {
    fun toolbar(voiceActive: Boolean, typing: Boolean, suggestionsAllowed: Boolean): ToolbarMode = when {
        voiceActive -> ToolbarMode.VOICE
        typing && suggestionsAllowed -> ToolbarMode.SUGGESTIONS
        else -> ToolbarMode.TOOLS
    }

    /** The verbatim current word always stays in the centre. */
    fun suggestionSlots(current: String?, completions: List<String>): List<String?> {
        if (current.isNullOrEmpty()) return listOf(null, null, null)
        val alternatives = completions.filter { it.isNotEmpty() && it != current }.distinct().take(2)
        return listOf(alternatives.getOrNull(0), current, alternatives.getOrNull(1))
    }

    /** Android's composing/selection offsets are UTF-16 offsets. */
    fun hasVerifiedComposingRange(
        current: String?, selectionStart: Int, selectionEnd: Int, composingStart: Int, composingEnd: Int
    ): Boolean = !current.isNullOrEmpty() &&
        selectionStart >= 0 && selectionStart == selectionEnd &&
        composingStart >= 0 && composingEnd == selectionEnd &&
        composingEnd - composingStart == current.length

    /** Detect a move/selection even if Android's selection callback is delayed. */
    fun compositionDisplaced(current: String, selected: CharSequence?, before: String?): Boolean =
        !selected.isNullOrEmpty() || (before != null && before != current)

    fun returnToLetters(pageIsLetters: Boolean, numericField: Boolean): Boolean = !pageIsLetters && !numericField
}
