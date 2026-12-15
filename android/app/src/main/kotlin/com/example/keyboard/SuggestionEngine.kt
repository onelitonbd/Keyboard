package com.example.keyboard

import java.text.Normalizer
import java.util.Locale

internal enum class KeyboardLanguage(val code: String, val label: String) {
    ENGLISH("en", "English"),
    BANGLA("bn", "বাংলা");

    fun next(): KeyboardLanguage = if (this == ENGLISH) BANGLA else ENGLISH

    companion object {
        fun fromCode(code: String?): KeyboardLanguage =
            if (code?.startsWith("bn", ignoreCase = true) == true) BANGLA else ENGLISH
    }
}

/** Immutable, offline prefix indexes. Input list order determines suggestion rank. */
internal class SuggestionEngine(english: List<String>, bangla: List<String>) {
    private val englishIndex = PrefixIndex(english)
    private val banglaIndex = PrefixIndex(bangla)

    /** Excludes the typed word itself; the UI keeps that in the centre slot. */
    fun completions(language: KeyboardLanguage, prefix: String, limit: Int = 2): List<String> =
        when (language) {
            KeyboardLanguage.ENGLISH -> englishIndex.complete(prefix, limit, preserveCase = true)
            KeyboardLanguage.BANGLA -> banglaIndex.complete(prefix, limit, preserveCase = false)
        }
}

private class PrefixIndex(words: List<String>) {
    private data class Entry(val key: String, val word: String, val rank: Int)

    private val entries: List<Entry> = words.asSequence()
        .mapIndexed { rank, word -> Entry(normalize(word.trim()), word.trim(), rank) }
        .filter { it.key.isNotEmpty() }
        .distinctBy { it.key }
        .sortedBy { it.key }
        .toList()

    fun complete(prefix: String, limit: Int, preserveCase: Boolean): List<String> {
        if (prefix.isEmpty() || prefix.length > MAX_PREFIX_LENGTH || limit <= 0) return emptyList()
        val key = normalize(prefix)
        var low = 0
        var high = entries.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (entries[mid].key < key) low = mid + 1 else high = mid
        }
        // Only the prefix range is scanned. Keep the earliest words from the
        // source list rather than sorting the entire range on every keystroke.
        val best = mutableListOf<Entry>()
        var i = low
        while (i < entries.size && entries[i].key.startsWith(key)) {
            val entry = entries[i++]
            if (entry.key == key) continue
            val position = best.indexOfFirst { it.rank > entry.rank }.let { if (it < 0) best.size else it }
            if (position < limit) {
                best.add(position, entry)
                if (best.size > limit) best.removeAt(best.lastIndex)
            }
        }
        return best.map { if (preserveCase) applyCase(it.word, prefix) else it.word }
    }

    private fun applyCase(word: String, prefix: String): String = when {
        prefix.any(Char::isLetter) && prefix.filter(Char::isLetter).all(Char::isUpperCase) ->
            word.uppercase(Locale.ROOT)
        prefix.firstOrNull()?.isUpperCase() == true ->
            word.replaceFirstChar { it.titlecase(Locale.ROOT) }
        else -> word
    }

    companion object {
        private const val MAX_PREFIX_LENGTH = 64
        private fun normalize(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT)
    }
}
