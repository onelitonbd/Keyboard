import com.example.keyboard.AvroGrammar
import com.example.keyboard.KeyboardLanguage
import com.example.keyboard.PhoneticEngine
import com.example.keyboard.SuggestionEngine
import java.io.File

fun main(args: Array<String>) {
    require(args.size == 4) { "Expected grammar, corpus, English list, and Bangla list paths" }
    val phonetic = PhoneticEngine(AvroGrammar.parse(File(args[0]).readText()))
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS  $name")
    }

    test("common Bangla words, conjuncts, vowels, and case-sensitive letters") {
        val expected = mapOf(
            "a" to "আ", "am" to "আম", "ami" to "আমি", "bangla" to "বাংলা",
            "amar" to "আমার", "tumi" to "তুমি", "bhalObasi" to "ভালোবাসি",
            "kemon" to "কেমন", "shikkha" to "শিক্ষা", "kkh" to "ক্ষ", "t" to "ত", "T" to "ট"
        )
        for ((roman, bangla) in expected) {
            check(phonetic.convert(roman) == bangla) { "$roman -> ${phonetic.convert(roman)}, expected $bangla" }
        }
    }

    test("all upstream Avro reference cases") {
        val rows = File(args[1]).readLines().filter { it.isNotBlank() }
        check(rows.size == 413) { "reference corpus unexpectedly changed: ${rows.size}" }
        val failures = rows.mapNotNull { row ->
            val (input, expected) = row.split('\t', limit = 2)
            val actual = phonetic.convert(input)
            if (actual == expected) null else "$input: expected $expected, got $actual"
        }
        check(failures.isEmpty()) { failures.take(10).joinToString("\n") }
    }

    val suggestions = SuggestionEngine(
        english = listOf("hello", "help", "helium", "HELLO", "hero", "world"),
        bangla = listOf("আমার", "আমরা", "আমি", "আমাকে", "বাংলা")
    )
    test("offline completions follow dictionary rank, omit typed word, and deduplicate") {
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "hel") == listOf("hello", "help"))
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "hello").isEmpty())
        check(suggestions.completions(KeyboardLanguage.BANGLA, "আম") == listOf("আমার", "আমরা"))
    }
    test("English suggestions respect case without changing Bangla") {
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "Hel") == listOf("Hello", "Help"))
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "HEL") == listOf("HELLO", "HELP"))
        check(suggestions.completions(KeyboardLanguage.BANGLA, "আম") == listOf("আমার", "আমরা"))
    }
    test("canonically equivalent English and Bangla prefixes match and deduplicate") {
        val banglaWord = "\u09AC\u09DC" // precomposed letter with nukta
        val normalized = SuggestionEngine(
            english = listOf("café", "caféine", "cafés", "cafe\u0301ine"),
            bangla = listOf(banglaWord, banglaWord + "ো", banglaWord + "াই")
        )
        check(normalized.completions(KeyboardLanguage.ENGLISH, "cafe\u0301") == listOf("caféine", "cafés"))
        check(normalized.completions(KeyboardLanguage.BANGLA, "\u09AC\u09A1\u09BC") ==
            listOf(banglaWord + "ো", banglaWord + "াই"))
    }
    test("empty, unknown, and overly long prefixes do not guess") {
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "").isEmpty())
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "xyz").isEmpty())
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "a".repeat(65)).isEmpty())
        check(suggestions.completions(KeyboardLanguage.ENGLISH, "he", 0).isEmpty())
    }
    test("language toggle and locale mapping") {
        check(KeyboardLanguage.ENGLISH.next() == KeyboardLanguage.BANGLA)
        check(KeyboardLanguage.BANGLA.next() == KeyboardLanguage.ENGLISH)
        check(KeyboardLanguage.fromCode("bn_BD") == KeyboardLanguage.BANGLA)
        check(KeyboardLanguage.fromCode("en_US") == KeyboardLanguage.ENGLISH)
    }
    test("bundled English and Bangla dictionaries produce ranked completions") {
        val bundled = SuggestionEngine(File(args[2]).readLines(), File(args[3]).readLines())
        check(bundled.completions(KeyboardLanguage.ENGLISH, "hel") == listOf("help", "held"))
        check(bundled.completions(KeyboardLanguage.BANGLA, "আম") == listOf("আমি", "আমরা"))
        check(bundled.completions(KeyboardLanguage.BANGLA, "বাংল") == listOf("বাংলা", "বাংলাদেশ"))
    }

    println("\n$passed typing engine tests passed.")
}
