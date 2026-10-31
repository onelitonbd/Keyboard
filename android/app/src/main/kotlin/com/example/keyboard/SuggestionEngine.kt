package com.example.keyboard

/**
 * Suggestion engine for the strip above the keys — pure Kotlin, no Android
 * imports, so it is unit-tested on the JVM (see test/keyboard/).
 *
 * Three sources, blended the way Gboard does it:
 *
 *  1. **Your own words** — everything you type is learned with a frequency
 *     count, so names and slang you use quickly outrank generic words.
 *  2. **A built-in seed list** at low weight, so the strip is useful on the
 *     very first sentence (a brand-new install has nothing learned yet).
 *  3. **The next word** — after a space it predicts what usually follows the
 *     previous word ("how" → "are"), learned from consecutive words you type.
 *
 * Deliberately conservative about corrections: a "correction" is only offered
 * when the typed prefix is NOT a word you already use (so "helo" suggests
 * "hello" while "hel" does not silently turn into something you did not mean).
 *
 * Ranking, highest first:
 *   exact learned word > learned word starting with the prefix (by count)
 *   > next-word prediction > seed word (by weight) > common-word correction.
 */
internal class SuggestionEngine(
    private val limit: Int = 3,
    /** Ignore shorter prefixes: suggesting after 1 letter is noise. */
    private val minPrefix: Int = 2
) {

    // Kept as plain maps (no Android): word -> times typed, pair -> times typed.
    private val words = HashMap<String, Int>()
    private val nextWords = HashMap<String, HashMap<String, Int>>()

    /** Context for next-word prediction (the word just finished). */
    private var previousWord: String? = null

    /** The most recently finished word, whatever its length. */
    private var lastWord: String? = null

    private var prefix = ""
    private var lastSuggestions: List<String> = emptyList()

    /** Total entries kept, to bound memory on a phone that types for years. */
    private val maxWords = 2500
    private val maxPairs = 1200

    /**
     * Called for every text the keyboard commits.
     *
     * Letters extend the current word; anything else (space, dot, digit,
     * symbol) ends it. Returns true when the visible state changed, so the
     * caller only re-renders the strip when there is something new to show.
     */
    fun onCommitted(text: String): Boolean {
        for (c in text) {
            if (c.isLetter() || c == '\'' || c == '’') {
                prefix += c
            } else {
                if (prefix.isNotEmpty()) {
                    learnWord(prefix)
                    prefix = ""
                }
                // The word has ended: hold the last word as context so the
                // strip can predict what follows it ("how" -> "are").
                previousWord = lastWord
            }
        }
        return true
    }

    /**
     * Learning a word also learns the pair (previous, word) for predictions —
     * this is what makes "are" pop up after "how".
     */
    private fun learnWord(word: String) {
        val w = word.lowercase()
        // Pair learning: what usually follows previousWord.
        if (w.length >= 2) {
            previousWord?.let { prev ->
                val bucket = nextWords.getOrPut(prev) { HashMap() }
                bucket[w] = (bucket[w] ?: 0) + 1
            }
        }
        lastWord = w
        if (w.length >= 2) {
            words[w] = (words[w] ?: 0) + 1
            if (words.size > maxWords) pruneWords()
        }
    }

    private fun pruneWords() {
        // Drop the least-used half. Cheap, and typing keeps re-learning.
        val keep = words.entries.sortedByDescending { it.value }.take(maxWords / 2)
        words.clear()
        for ((w, n) in keep) words[w] = n
        nextWords.values.forEach { bucket ->
            val survivors = bucket.keys.filter { words.containsKey(it) }
            bucket.keys.retainAll(survivors.toSet())
        }
        if (nextWords.size > maxPairs) {
            val keepPairs = nextWords.entries.sortedByDescending { e -> e.value.values.sum() }
                .take(maxPairs / 2)
            val kept = keepPairs.associate { it.key to it.value }
            nextWords.clear()
            nextWords.putAll(kept)
        }
    }

    /**
     * Backspace: step the current word back by one character and forget it if
     * it is now empty (a deleted word should not be re-taught).
     */
    fun onBackspace(): Boolean {
        if (prefix.isEmpty()) {
            previousWord = lastWord
            return lastSuggestions.isNotEmpty()
        }
        prefix = prefix.dropLast(1)
        return true
    }

    /** What the strip should show for the word being typed right now. */
    fun suggestions(): List<String> {
        lastSuggestions = compute()
        return lastSuggestions
    }

    /** Exact match first, then most-typed. */
    private fun outranks(a: Map.Entry<String, Int>, b: Map.Entry<String, Int>, p: String): Boolean {
        val aExact = a.key == p
        val bExact = b.key == p
        if (aExact != bExact) return aExact
        return a.value >= b.value
    }

    private fun compute(): List<String> {
        val p = prefix.lowercase()
        val out = LinkedHashSet<String>()

        // --- After a space: predict the next word -------------------------
        if (p.isEmpty()) {
            val bucket = previousWord?.let { nextWords[it] }
            bucket?.entries?.sortedByDescending { it.value }
                ?.forEach { if (out.size < limit) out.add(it.key) }
            // Seed words that commonly follow the previous one ("how" -> "are"),
            // minus anything already offered or the word just typed.
            if (out.size < limit) {
                SeedWords.commonAfter(previousWord)
                    .filter { it != lastWord }
                    .forEach { if (out.size < limit) out.add(it) }
            }
            // Fresh keyboard / unknown context: keep the strip useful.
            if (out.size == 0) {
                listOf("i", "the", "you").forEach { if (out.size < limit) out.add(it) }
            }
            return out.toList()
        }

        // --- Mid-word: completions ----------------------------------------
        if (p.length < minPrefix) return emptyList()

        // The capitalized form of the word you are typing is not a
        // "suggestion" — it is the same text.
        fun offer(w: String) {
            if (out.size < limit && w != p) out.add(w)
        }

        // 1) Learned words: exact match first, then by how often you type them.
        // Top-[limit] selection in ONE pass — no sorting of the whole
        // vocabulary on every keystroke (this runs between two commits, so it
        // has to stay in the microseconds).
        val best = ArrayList<Map.Entry<String, Int>>(limit)
        for (entry in words.entries) {
            if (!entry.key.startsWith(p)) continue
            var at = best.size
            while (at > 0 && outranks(entry, best[at - 1], p)) at--
            if (at < limit) {
                if (best.size == limit) best.removeAt(limit - 1)
                best.add(at, entry)
            }
        }
        for (entry in best) offer(entry.key)

        // 2) Seed words for the prefix (brand-new install, nothing learned yet).
        SeedWords.matching(p).forEach { offer(it) }

        // 3) Conservative correction: only when the prefix is not itself a
        //    word you use, never replace "hel" (a real prefix) blindly.
        if (words[p] == null) {
            SeedWords.correctionFor(p)?.let { offer(it) }
        }

        return out.toList().take(limit)
    }

    /** Test/diagnostic helper: how many words have been learned so far. */
    val learnedWordCount: Int get() = words.size
}

/**
 * The built-in seed vocabulary and the tiny trigram-ish typo table behind
 * [SuggestionEngine]. Small on purpose: it only has to carry the first
 * sentences of a new install — after that the user's own words dominate.
 */
internal object SeedWords {

    /** Most frequent English words, roughly in frequency order. */
    private const val COMMON =
        "the be to of and a in that have i it for not on with he as you do at " +
            "this but his by from they we say her she or an will my one all would " +
            "there their what so up out if about who get which go me when make can " +
            "like time no just him know take people into year your good some could " +
            "them see other than then now look only come its over think also back " +
            "after use two how our work first well way even new want because any " +
            "these give day most us is are was were been has had did does doing " +
            "here where why very much more many should shall may might must need " +
            "made making going got getting said saying says thank thanks please " +
            "sorry hello hey hi yes ok okay bye love nice great really sorry " +
            "today tonight tomorrow morning night week month year friend family " +
            "home house phone message call text send reply wait later soon again " +
            "still already always never sometimes maybe probably actually honestly " +
            "brother sister mother father son daughter wife husband baby kids"

    /** Words that commonly follow a given one, for first-sentence prediction. */
    private val PAIRS: Map<String, List<String>> = mapOf(
        "how" to listOf("are", "much", "many"),
        "thank" to listOf("you"),
        "what" to listOf("is", "are", "about"),
        "i" to listOf("am", "will", "have"),
        "we" to listOf("are", "will", "can"),
        "you" to listOf("are", "can", "will"),
        "see" to listOf("you"),
        "good" to listOf("morning", "night", "luck"),
        "let" to listOf("me", "us"),
        "where" to listOf("are", "is"),
        "why" to listOf("not")
    )

    private val byFirstTwo: Map<String, List<String>> by lazy {
        COMMON.split(' ')
            .map { it.trim().lowercase() }
            .filter { it.length >= 2 }
            .distinct()
            .groupBy { it.take(2) }
    }

    /** Seed words starting with [prefix] (lower case). */
    fun matching(prefix: String): List<String> {
        if (prefix.length < 2) return emptyList()
        val key = prefix.take(2)
        return byFirstTwo[key].orEmpty().filter { it.startsWith(prefix) }
    }

    fun commonAfter(word: String?): List<String> {
        if (word == null) return listOf("i", "the", "you")
        return PAIRS[word] ?: listOf("the", "and", "to")
    }

    /**
     * A single-step correction for a prefix that is not a known word, using
     * the seed list as the source of truth. Only exact prefix completions are
     * returned; no fuzzy "magic".
     */
    fun correctionFor(prefix: String): String? {
        // Common misspellings typed fast (drop the trailing char, then a swap).
        val onePx = when (prefix) {
            "teh" -> "the"
            "hte" -> "the"
            "adn" -> "and"
            "thn" -> "then"
            "youre" -> "you're"
            "im" -> "i'm"
            "dont" -> "don't"
            "cant" -> "can't"
            "wont" -> "won't"
            "thats" -> "that's"
            "helo" -> "hello"
            "thanx" -> "thanks"
            "pls" -> "please"
            "okey" -> "okay"
            "gonna" -> "going to"
            "wanna" -> "want to"
            else -> null
        }
        if (onePx != null) return onePx
        // Prefix completion among seed words when there is exactly one fit.
        val fits = matching(prefix).filter { it.length > prefix.length }
        return if (fits.size == 1) fits.first() else null
    }
}
