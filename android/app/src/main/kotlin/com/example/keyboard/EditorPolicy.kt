package com.example.keyboard

import android.text.InputType

/** Field-specific privacy and layout rules. Never learn or suggest in passwords. */
internal data class EditorPolicy(
    val sensitive: Boolean,
    val numeric: Boolean,
    val suggestions: Boolean,
    val phonetic: Boolean,
    val voice: Boolean,
) {
    fun shouldCompose(language: KeyboardLanguage): Boolean = phonetic &&
        (language == KeyboardLanguage.BANGLA || suggestions)

    companion object {
        fun fromInputType(inputType: Int): EditorPolicy {
            val inputClass = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val isText = inputClass == InputType.TYPE_CLASS_TEXT
            val numeric = inputClass == InputType.TYPE_CLASS_NUMBER ||
                inputClass == InputType.TYPE_CLASS_DATETIME ||
                inputClass == InputType.TYPE_CLASS_PHONE
            val sensitive = when (inputClass) {
                InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
            val address = isText && (variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
            val noSuggestions = inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
            return EditorPolicy(
                sensitive = sensitive,
                numeric = numeric,
                suggestions = isText && !sensitive && !address && !noSuggestions,
                phonetic = isText && !sensitive && !address,
                voice = !sensitive,
            )
        }
    }
}
