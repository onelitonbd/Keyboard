package com.example.keyboard

/**
 * Loads the generated TSV version of the bundled MPL-2.0 Avro grammar.
 * The original JSON, licence, and attribution are shipped in assets/avro/;
 * scripts/build_avro_rules.py regenerates this dependency-free representation.
 */
internal object AvroGrammar {
    fun parse(text: String): PhoneticGrammar {
        val headers = mutableMapOf<String, String>()
        val patterns = mutableListOf<PhoneticPattern>()
        var find: String? = null
        var replacement = ""
        var rules = mutableListOf<PhoneticRule>()
        var ruleReplacement: String? = null
        var matches = mutableListOf<PhoneticMatch>()

        fun finishRule() {
            ruleReplacement?.let { rules.add(PhoneticRule(matches.toList(), it)) }
            ruleReplacement = null
            matches = mutableListOf()
        }
        fun finishPattern() {
            finishRule()
            find?.let { patterns.add(PhoneticPattern(it, replacement, rules.toList())) }
            find = null
            rules = mutableListOf()
        }

        for ((lineNumber, line) in text.lineSequence().withIndex()) {
            if (line.isEmpty() || line.startsWith('#')) continue
            val parts = line.split('\t')
            fun value(index: Int): String = parts.getOrElse(index) {
                error("Incomplete Avro grammar row ${lineNumber + 1}")
            }
            when (value(0)) {
                "H" -> headers[value(1)] = value(2)
                "P" -> {
                    finishPattern()
                    find = value(1)
                    replacement = value(2)
                }
                "R" -> {
                    require(find != null) { "Rule without a pattern" }
                    finishRule()
                    ruleReplacement = value(1)
                }
                "M" -> {
                    require(ruleReplacement != null) { "Match without a rule" }
                    val side = when (value(1)) {
                        "prefix" -> PhoneticMatch.Side.PREFIX
                        "suffix" -> PhoneticMatch.Side.SUFFIX
                        else -> error("Unknown Avro match side")
                    }
                    val rawScope = value(2)
                    val scope = when (rawScope.removePrefix("!")) {
                        "vowel" -> PhoneticMatch.Scope.VOWEL
                        "consonant" -> PhoneticMatch.Scope.CONSONANT
                        "punctuation" -> PhoneticMatch.Scope.PUNCTUATION
                        "number" -> PhoneticMatch.Scope.NUMBER
                        "exact" -> PhoneticMatch.Scope.EXACT
                        else -> error("Unknown Avro match scope")
                    }
                    matches.add(PhoneticMatch(side, scope, rawScope.startsWith("!"), value(3)))
                }
                else -> error("Unknown Avro grammar row ${lineNumber + 1}")
            }
        }
        finishPattern()
        require(patterns.isNotEmpty()) { "Avro grammar has no patterns" }
        return PhoneticGrammar(
            patterns = patterns,
            vowels = headers.getValue("vowel"),
            consonants = headers.getValue("consonant"),
            caseSensitive = headers.getValue("casesensitive"),
            numbers = headers.getValue("number"),
        )
    }
}
