package com.example.keyboard

/**
 * Banglish → Bangla transliteration (Roman input, Bangla output).
 *
 * Two layers, because rules alone cannot do Bangla correctly:
 *
 *  1. **A curated dictionary** ([BanglaWords]) for the words people actually
 *     type. Roman transliteration is ambiguous — "choto" is ছোট (retroflex),
 *     "dhonnobad" is ধন্যবাদ (conjunct), "tomar" is তোমার — no letter-by-letter
 *     rule set can recover those. A dictionary hit is always exact.
 *  2. **Spelling rules** for everything else, so a word the dictionary has
 *     never seen still comes out in Bangla instead of leaking Roman letters.
 *
 * Pure Kotlin (no Android imports) so it is unit-tested on the JVM; see
 * test/keyboard/BanglaTransliterationTest.kt.
 */
internal object BanglaTransliterator {

    /** U+09CD — the hasanta that glues consonants into a conjunct. */
    private const val HASANTA = "\u09cd"

    /** Consonants, longest token first so "kh" wins over "k"+"h". */
    private val CONSONANTS: Map<String, String> = mapOf(
        // aspirated / digraphs
        // "ch" is ছ (achi -> আছি) in everyday Banglish; bare "c" is চ.
        // Words where it means চ are in the dictionary (cha, chor, chol…).
        "kkh" to "ক্ষ", "chh" to "ছ", "ch" to "ছ", "kh" to "খ", "gh" to "ঘ",
        "jh" to "ঝ", "th" to "থ", "dh" to "ধ", "ph" to "ফ", "bh" to "ভ",
        "sh" to "শ", "Sh" to "ষ", "Th" to "ঠ", "Dh" to "ঢ", "Rh" to "ঢ়",
        "ng" to "ং",
        // single letters
        "k" to "ক", "g" to "গ", "c" to "চ", "j" to "জ", "T" to "ট", "D" to "ড",
        "N" to "ণ", "t" to "ত", "d" to "দ", "n" to "ন", "p" to "প", "b" to "ব",
        "m" to "ম", "r" to "র", "R" to "ড়", "l" to "ল", "s" to "স", "h" to "হ",
        "y" to "য়", "z" to "য", "f" to "ফ", "v" to "ভ", "q" to "ক", "w" to "ও",
        "x" to "ক্স"
    )

    /** Vowel letters (independent) and their matras (after a consonant). */
    private val VOWELS: Map<String, Pair<String, String>> = mapOf(
        "aa" to ("আ" to "া"), "ii" to ("ঈ" to "ী"), "ee" to ("ঈ" to "ী"),
        "uu" to ("ঊ" to "ূ"), "oo" to ("উ" to "ু"),
        "a" to ("আ" to "া"), "i" to ("ই" to "ি"), "I" to ("ঈ" to "ী"),
        "u" to ("উ" to "ু"), "U" to ("ঊ" to "ূ"),
        "e" to ("এ" to "ে"), "E" to ("এ" to "ে"),
        "o" to ("অ" to ""), "O" to ("ও" to "ো")
    )

    /** Consonant pairs that form a conjunct rather than two syllables. */
    private val CLUSTERS: Set<String> = setOf(
        "nn", "nd", "ndh", "nt", "nj", "nc", "kt", "tt", "dd", "kk", "ll", "mm",
        "tr", "pr", "kr", "gr", "br", "shr", "st", "sth", "sk", "sm", "sn", "sl",
        "hm", "tm", "db", "bd", "bdh", "ddh", "mp", "pl", "bl", "kl", "gl", "dr",
        "Tr", "Dr", "ny", "by", "ky", "gy", "sy", "skh"
    )

    private val BANGLA_DIGITS = "০১২৩৪৫৬৭৮৯"

    /**
     * Best Bangla spelling for a Roman word, or null for an empty input.
     * Dictionary first (exact, then the same word with a common suffix).
     */
    fun translate(roman: String): String? {
        val r = roman.trim()
        if (r.isEmpty()) return null

        BanglaWords.lookup(r)?.let { return it }

        // "amarta"-style suffix stacking: known stem + known suffix.
        for (suffix in BanglaWords.SUFFIXES) {
            if (r.length > suffix.length && r.endsWith(suffix)) {
                val stem = r.dropLast(suffix.length)
                val stemBangla = BanglaWords.lookup(stem) ?: continue
                val suffixBangla = BanglaWords.lookup(suffix) ?: continue
                return stemBangla + suffixBangla
            }
        }
        return rules(r)
    }

    /**
     * Candidates for the suggestion strip, best first. The best one is the
     * same as [translate], so tapping the first suggestion is "accept the
     * conversion" and the others are alternate readings.
     */
    fun candidates(roman: String, limit: Int = 3): List<String> {
        val r = roman.trim()
        if (r.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        translate(r)?.let { out.add(it) }

        // Alternate dictionary words sharing the prefix (e.g. "bhal" ->
        // bhalo / bhalobasha) make the strip useful while typing.
        BanglaWords.startingWith(r, limit).forEach { out.add(it) }

        // Rule output as a last resort, so there is always a Bangla option.
        val byRules = rules(r)
        if (byRules != out.firstOrNull()) out.add(byRules)
        return out.take(limit)
    }

    /** The rule-based transliteration (no dictionary). */
    fun rules(roman: String): String {
        val out = StringBuilder(roman.length * 2)
        var i = 0
        var lastWasConsonant = false
        var previousConsonant = ""

        while (i < roman.length) {
            val c = roman[i]

            // Digits and anything unmapped pass through unchanged.
            val token = longestMatch(roman, i)
            if (token == null) {
                out.append(
                    if (c in '0'..'9') BANGLA_DIGITS[c - '0'] else c
                )
                lastWasConsonant = false
                previousConsonant = ""
                i++
                continue
            }

            val (kind, text) = token
            i += text.length
            when (kind) {
                'C' -> {
                    // A consonant after a consonant joins it as a conjunct,
                    // but only for pairs that really are conjuncts.
                    if (lastWasConsonant && (previousConsonant + text) in CLUSTERS) {
                        out.append(HASANTA)
                    }
                    out.append(CONSONANTS.getValue(text))
                    lastWasConsonant = true
                    previousConsonant = text
                }

                'V' -> {
                    val (independent, matra) = VOWELS.getValue(text)
                    val atWordEnd = i >= roman.length
                    when {
                        // "ai/au/oi" are diphthongs: matra + a following vowel.
                        text == "a" && lastWasConsonant && i < roman.length &&
                            roman[i] == 'i' -> {
                            out.append(matra).append("ই")
                            i++
                        }
                        // A word-final "o" after a consonant is the ো matra
                        // ("korbo" -> করবো); the bare inherent vowel is written
                        // by dictionaries instead (see BanglaWords).
                        lastWasConsonant -> out.append(
                            if (text == "o" && atWordEnd) "ো" else matra
                        )
                        else -> out.append(
                            if (text == "o" && atWordEnd) "ও" else independent
                        )
                    }
                    lastWasConsonant = false
                    previousConsonant = ""
                }
            }
        }
        return out.toString()
    }

    /** Longest known token at [start], or null when nothing matches. */
    private fun longestMatch(roman: String, start: Int): Pair<Char, String>? {
        for (len in 3 downTo 1) {
            if (start + len > roman.length) continue
            val chunk = roman.substring(start, start + len)
            if (CONSONANTS.containsKey(chunk)) return 'C' to chunk
            if (VOWELS.containsKey(chunk)) return 'V' to chunk
        }
        return null
    }
}
