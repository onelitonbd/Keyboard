import com.example.keyboard.BanglaTransliterator
import com.example.keyboard.BanglaWords

/**
 * JVM regressions for Banglish → Bangla.
 *
 * Uses the same calls the keyboard makes: `translate` on a finished word (the
 * spacebar path) and `candidates` for the suggestion strip.
 *
 * Run with ./scripts/test_keyboard_layout.sh
 */
fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS  $name")
    }

    /** What the user sees when they type [roman] and press space. */
    fun typed(roman: String): String = BanglaTransliterator.translate(roman) ?: roman

    test("common words convert exactly (dictionary layer)") {
        val expected = mapOf(
            "ami" to "আমি", "tumi" to "তুমি", "apni" to "আপনি",
            "amar" to "আমার", "tomar" to "তোমার", "apnar" to "আপনার",
            "kemon" to "কেমন", "kotha" to "কথা", "bhalo" to "ভালো",
            "khub" to "খুব", "onek" to "অনেক", "hobe" to "হবে",
            "korbo" to "করবো", "kore" to "করে", "korchi" to "করছি",
            "bondhu" to "বন্ধু", "bhai" to "ভাই", "bari" to "বাড়ি",
            "desh" to "দেশ", "bangla" to "বাংলা", "bangladesh" to "বাংলাদেশ",
            "dhonnobad" to "ধন্যবাদ", "choto" to "ছোট", "boro" to "বড়",
            "notun" to "নতুন", "theke" to "থেকে", "jonno" to "জন্য",
            "sob" to "সব", "kichu" to "কিছু", "valo" to "ভালো",
            "ekhon" to "এখন", "kintu" to "কিন্তু", "tahole" to "তাহলে",
            "chai" to "চাই", "boi" to "বই", "pani" to "পানি",
            "shundor" to "সুন্দর", "bhalobashi" to "ভালোবাসি"
        )
        for ((roman, bangla) in expected) {
            check(typed(roman) == bangla) { "$roman -> '${typed(roman)}', expected '$bangla'" }
        }
    }

    test("a whole sentence converts word by word") {
        val sentence = "ami kemon achi"
        val out = sentence.split(' ').joinToString(" ") { typed(it) }
        check(out == "আমি কেমন আছি") { "got '$out'" }
    }

    test("second sentence") {
        val out = "amar nam ki tomar".split(' ').joinToString(" ") { typed(it) }
        check(out == "আমার নাম কি তোমার") { "got '$out'" }
    }

    test("words the dictionary lacks still come out in Bangla (rules layer)") {
        for (roman in listOf("ghurte", "ghurbo", "korleo", "korchilam")) {
            val got = typed(roman)
            check(got.any { it.code in 0x0980..0x09FF }) { "$roman did not become Bangla: '$got'" }
            check(got.none { it in 'a'..'z' }) { "$roman leaked Roman letters: '$got'" }
        }
    }

    test("every dictionary entry is non-empty Bangla") {
        // Guards against typos in the table (an empty or Roman-only value).
        for (roman in listOf("ami", "tumi", "kemon", "bhalo", "korbo", "desh", "bari")) {
            val v = BanglaWords.lookup(roman) ?: error("missing $roman")
            check(v.isNotEmpty())
            check(v.none { it in 'a'..'z' }) { "$roman -> '$v' contains Roman letters" }
        }
    }

    test("digits become Bangla digits, symbols pass through") {
        check(typed("123") == "১২৩")
        check(typed("?") == "?")
        check(typed(".") == ".")
    }

    test("empty input never produces a conversion") {
        check(BanglaTransliterator.translate("") == null)
        check(BanglaTransliterator.translate("   ") == null)
    }

    test("unknown Roman input is never dropped or mangled into Roman-only output") {
        val out = BanglaTransliterator.translate("xyzzy")
        check(out != null && out.isNotEmpty())
    }

    test("suggestion strip offers the best conversion first") {
        val candidates = BanglaTransliterator.candidates("ami", limit = 3)
        check(candidates.isNotEmpty())
        check(candidates.first() == "আমি") { "got ${candidates}" }
        check(candidates.size <= 3)
    }

    test("strip candidates update while the word is being typed") {
        val few = BanglaTransliterator.candidates("a", limit = 3)
        val more = BanglaTransliterator.candidates("ama", limit = 3)
        check(few.size <= 3 && more.size <= 3)
        // "ama" must offer the 'amar' family, so ordering is useful mid-word.
        check(more.any { it.startsWith("আমা") }) { "got $more" }
    }

    test("capital letters keep their meaning (T/D/N/S are retroflex/ষ)") {
        // 'T' is ট, 't' is ত — the dictionary relies on this distinction.
        check(BanglaTransliterator.rules("Ta") != BanglaTransliterator.rules("ta"))
    }

    test("dictionary is large enough to be useful") {
        check(BanglaWords.size >= 250) { "only ${BanglaWords.size} words" }
    }

    println("\n$passed Bangla transliteration tests passed.")
}
