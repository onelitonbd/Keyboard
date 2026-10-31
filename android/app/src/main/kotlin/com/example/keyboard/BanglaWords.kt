package com.example.keyboard

/**
 * Curated Banglish → Bangla dictionary: the words people actually type.
 *
 * Bangla cannot be transliterated by rules alone — "choto" is ছোট (retroflex
 * ট), "dhonnobad" is ধন্যবাদ (conjunct ন্য), "tomar" is তোমার — so every entry
 * here is an exact, correct spelling. Multiple Roman spellings of the same
 * word are all listed (amar / amar, bhalo / valo / bhala, kemon / kemon).
 *
 * Pure data + a prefix index, no Android imports (unit-tested on the JVM).
 */
internal object BanglaWords {

    /**
     * roman -> bangla. Keys are lower-case; lookups lower-case the input,
     * except that "T/D/N/S/R" capitals are meaningful (retroflex/ষ), so the
     * map keeps both cases where they differ.
     */
    private val WORDS: Map<String, String> = mapOf(
        // ---- pronouns ----------------------------------------------------
        "ami" to "আমি", "amra" to "আমরা", "tumi" to "তুমি", "tumra" to "তুমরা",
        "apni" to "আপনি", "apnara" to "আপনারা", "she" to "সে", "se" to "সে",
        "tara" to "তারা", "ora" to "ওরা", "era" to "এরা", "ini" to "ইনি",
        "uni" to "উনি", "amar" to "আমার", "amader" to "আমাদের",
        "tomar" to "তোমার", "tomader" to "তোমাদের", "apnar" to "আপনার",
        "apnader" to "আপনাদের", "tader" to "তাদের", "or" to "ওর",
        "nijer" to "নিজের", "nije" to "নিজে", "amar" to "আমার",

        // ---- the everyday verbs ------------------------------------------
        "ache" to "আছে", "achhe" to "আছে", "ase" to "আসে", "nai" to "নাই",
        "nei" to "নেই", "hobe" to "হবে", "hoy" to "হয়", "hoye" to "হয়ে",
        "hocche" to "হচ্ছে", "hoche" to "হচ্ছে", "hocche" to "হচ্ছে",
        "korbo" to "করবো", "kore" to "করে", "kori" to "করি", "koro" to "করো",
        "korche" to "করছে", "korchi" to "করছি", "korlam" to "করলাম",
        "korte" to "করতে", "kora" to "করা", "koren" to "করেন",
        "bolo" to "বলো", "boli" to "বলি", "bolun" to "বলুন", "bolbo" to "বলবো",
        "bolche" to "বলছে", "bolchi" to "বলছি", "bolo na" to "বলো না",
        "jai" to "যাই", "jabo" to "যাবো", "jabe" to "যাবে", "jete" to "যেতে",
        "giye" to "গিয়ে", "gelam" to "গেলাম", "gelo" to "গেলো",
        "khabo" to "খাবো", "khete" to "খেতে", "khele" to "খেলে", "khelam" to "খেলাম",
        "dekha" to "দেখা", "dekhi" to "দেখি", "dekho" to "দেখো",
        "dekhbo" to "দেখবো", "dekhlam" to "দেখলাম", "dekhte" to "দেখতে",
        "chai" to "চাই", "chao" to "চাও", "chaI" to "চাই",
        "lagbe" to "লাগবে", "lage" to "লাগে", "lagche" to "লাগছে",
        "parbo" to "পারবো", "pare" to "পারে", "pari" to "পারি", "paro" to "পারো",
        "janina" to "জানিনা", "jani" to "জানি", "jano" to "জানো",
        "bujhi" to "বুঝি", "bujhlam" to "বুঝলাম", "bujhte" to "বুঝতে",
        "bujhechi" to "বুঝেছি", "bhalobashi" to "ভালোবাসি",
        "valobashi" to "ভালোবাসি", "bhalobasha" to "ভালোবাসা",
        "valobasha" to "ভালোবাসা", "bhalobasa" to "ভালোবাসা",
        "dhonnobad" to "ধন্যবাদ", "donnobad" to "ধন্যবাদ",
        "dhonyobad" to "ধন্যবাদ", "thanks" to "ধন্যবাদ",
        "asolam" to "আসসালামু", "salam" to "সালাম", "assalamu" to "আসসালামু",

        // ---- time --------------------------------------------------------
        "aj" to "আজ", "kal" to "কাল", "kalke" to "কালকে", "ekhon" to "এখন",
        "tokhon" to "তখন", "jokhon" to "যখন", "kokhon" to "কখন",
        "kobe" to "কবে", "sokal" to "সকাল", "bikal" to "বিকাল",
        "bikale" to "বিকালে", "rat" to "রাত", "rate" to "রাতে",
        "dupure" to "দুপুরে", "somoy" to "সময়", "shomoy" to "সময়",
        "din" to "দিন", "mas" to "মাস", "bochor" to "বছর", "bochhor" to "বছর",
        "ajke" to "আজকে", "kalker" to "কালকের", "pore" to "পরে",
        "age" to "আগে", "ager" to "আগের", "rate" to "রাতে",

        // ---- numbers -----------------------------------------------------
        "ek" to "এক", "dui" to "দুই", "tini" to "তিনি", "tin" to "তিন",
        "char" to "চার", "panch" to "পাঁচ", "choy" to "ছয়", "sat" to "সাত",
        "aat" to "আট", "noy" to "নয়", "dosh" to "দশ", "baro" to "বারো",
        "shoto" to "শত", "hazar" to "হাজার", "lakh" to "লাখ", "koti" to "কোটি",
        "prothom" to "প্রথম", "ditio" to "দ্বিতীয়", "tritio" to "তৃতীয়",

        // ---- people / family ---------------------------------------------
        "baba" to "বাবা", "ma" to "মা", "maa" to "মা", "mago" to "মাগো",
        "bhai" to "ভাই", "bhaia" to "ভাইয়া", "apa" to "আপা", "apu" to "আপু",
        "didi" to "দিদি", "dada" to "দাদা", "mama" to "মামা",
        "chacha" to "চাচা", "kaka" to "কাকা", "nana" to "নানা", "nani" to "নানী",
        "dadi" to "দাদী", "chele" to "ছেলে", "meye" to "মেয়ে",
        "baccha" to "বাচ্চা", "bachcha" to "বাচ্চা", "shontan" to "সন্তান",
        "bondhu" to "বন্ধু", "bondhura" to "বন্ধুরা", "bondu" to "বন্ধু",
        "manush" to "মানুষ", "lok" to "লোক", "chele" to "ছেলে",
        "khala" to "খালা", "fupu" to "ফুফু", "shoshur" to "শশুর",
        "shashuri" to "শাশুড়ি", "bou" to "বউ", "shami" to "স্বামী",
        "stri" to "স্ত্রী", "biye" to "বিয়ে", "bhalobasha" to "ভালোবাসা",

        // ---- places / things ---------------------------------------------
        "bari" to "বাড়ি", "barite" to "বাড়িতে", "bashar" to "বাসার",
        "basha" to "বাসা", "ghor" to "ঘর", "office" to "অফিস",
        "desh" to "দেশ", "desher" to "দেশের", "bangla" to "বাংলা",
        "bangladesh" to "বাংলাদেশ", "dhaka" to "ঢাকা", "dhakai" to "ঢাকাই",
        "kolkata" to "কলকাতা", "india" to "ভারত", "bharat" to "ভারত",
        "gram" to "গ্রাম", "shohor" to "শহর", "school" to "স্কুল",
        "college" to "কলেজ", "bazar" to "বাজার", "bajare" to "বাজারে",
        "rasta" to "রাস্তা", "poth" to "পথ", "pani" to "পানি",
        "bhat" to "ভাত", "cha" to "চা", "dudh" to "দুধ", "mach" to "মাছ",
        "mangsho" to "মাংস", "dim" to "ডিম", "ruti" to "রুটি", "biriyani" to "বিরিয়ানি",
        "boi" to "বই", "boiya" to "বইয়া", "gan" to "গান", "gaan" to "গান",
        "chobi" to "ছবি", "golpo" to "গল্প", "khela" to "খেলা",
        "juta" to "জুতা", "kapor" to "কাপড়", "taka" to "টাকা",
        "paisa" to "পয়সা", "phone" to "ফোন", "mobile" to "মোবাইল",
        "chakri" to "চাকরি", "kaj" to "কাজ", "kaaj" to "কাজ",
        "porashona" to "পড়াশোনা", "porikkha" to "পরীক্ষা",

        // ---- adjectives / adverbs / glue ---------------------------------
        "bhalo" to "ভালো", "valo" to "ভালো", "bhala" to "ভালা",
        "kharap" to "খারাপ", "kharap" to "খারাপ", "shundor" to "সুন্দর",
        "sundor" to "সুন্দর", "choto" to "ছোট", "chhoto" to "ছোট",
        "boro" to "বড়", "bodo" to "বড়", "notun" to "নতুন",
        "purano" to "পুরানো", "khub" to "খুব", "khubi" to "খুবই",
        "onek" to "অনেক", "onek" to "অনেক", "beshi" to "বেশি",
        "kom" to "কম", "sob" to "সব", "shob" to "সব", "shobai" to "সবাই",
        "sobai" to "সবাই", "kichu" to "কিছু", "kono" to "কোনো",
        "keu" to "কেউ", "karo" to "কারো", "kothay" to "কোথায়",
        "kemon" to "কেমন", "kemon" to "কেমন", "kivabe" to "কিভাবে",
        "kibhabe" to "কিভাবে", "keno" to "কেন", "karon" to "কারণ",
        "kintu" to "কিন্তু", "tobe" to "তবে", "tahole" to "তাহলে",
        "tole" to "তাহলে", "ar" to "আর", "aro" to "আরও", "abar" to "আবার",
        "theke" to "থেকে", "sathe" to "সাথে", "jonno" to "জন্য",
        "jonyo" to "জন্য", "moddhe" to "মধ্যে", "upore" to "উপরে",
        "niche" to "নিচে", "pashe" to "পাশে", "samne" to "সামনে",
        "pichone" to "পিছনে", "ekdom" to "একদম", "ektu" to "একটু",
        "ektu" to "একটু", "hoyto" to "হয়তো", "hoyto" to "হয়তো",
        "obosshoi" to "অবশ্যই", "ashole" to "আসলে", "sotti" to "সত্যি",
        "sotyi" to "সত্যি", "mone" to "মনে", "mon" to "মন",
        "bhalobasha" to "ভালোবাসা", "kotha" to "কথা", "katha" to "কথা",
        "dorkar" to "দরকার", "shommoti" to "সম্মতি", "sahajjo" to "সাহায্য",
        "dhonnobad" to "ধন্যবাদ", "maf" to "মাফ", "dukkho" to "দুঃখ",
        "khusi" to "খুশি", "khushi" to "খুশি", "birokto" to "বিরক্ত",
        "beshi" to "বেশি", "kom" to "কম", "pochhondo" to "পছন্দ",
        "posondo" to "পছন্দ", "icche" to "ইচ্ছে", "iccha" to "ইচ্ছা",

        // ---- চ words (where "ch" is NOT ছ) -------------------------------
        "cha" to "চা", "chai" to "চাই", "chol" to "চল", "cholo" to "চলো",
        "cholbe" to "চলবে", "cholche" to "চলছে", "chor" to "চোর",
        "chokh" to "চোখ", "chul" to "চুল", "chobi" to "ছবি", "chotto" to "ছোট্ট",
        "chi" to "চি", "chithi" to "চিঠি", "chinta" to "চিন্তা",
        "cheshta" to "চেষ্টা", "choshma" to "চশমা", "chaka" to "চাকা",

        // ---- verbs with ছ ------------------------------------------------
        "achi" to "আছি", "acho" to "আছো", "achen" to "আছেন", "achilam" to "আছিলাম",
        "chai" to "চাই", "chilo" to "ছিলো", "chilam" to "ছিলাম",

        // ---- question words ---------------------------------------------
        "ki" to "কি", "kii" to "কি", "ke" to "কে", "kotha" to "কথা",
        "kobe" to "কবে", "kotota" to "কতটা", "koto" to "কত", "koto" to "কত",
        "kivabe" to "কিভাবে", "kon" to "কোন", "konta" to "কোনটা",

        // ---- very common short words ------------------------------------
        "na" to "না", "ha" to "হা", "haa" to "হ্যাঁ", "hyan" to "হ্যাঁ",
        "hmm" to "হুম", "hmm" to "হুম", "ok" to "ওকে", "okay" to "ওকে",
        "jodi" to "যদি", "tai" to "তাই", "je" to "জে", "jeta" to "যেটা",
        "jemon" to "যেমন", "sheta" to "সেটা", "ei" to "এই", "oi" to "ওই",
        "ekta" to "একটা", "duita" to "দুইটা", "shudu" to "শুধু",
        "sudhu" to "শুধু", "matro" to "মাত্র", "holo" to "হলো",
        "chilo" to "ছিলো", "chilm" to "ছিলাম", "chilam" to "ছিলাম",
        "hoyni" to "হয়নি", "koreni" to "করেনি", "dekhini" to "দেখিনি",
        "ache" to "আছে", "chole" to "চলে", "cholche" to "চলছে",
        "ashe" to "আসে", "asche" to "আসছে", "niye" to "নিয়ে",
        "diye" to "দিয়ে", "kore" to "করে"
    )

    /** Longer suffixes that stack onto a known stem ("amar" + "der"). */
    val SUFFIXES: List<String> = listOf("der", "ke", "te", "er", "ar", "ia", "ra", "o", "e")

    private val lower: Map<String, String> = WORDS.entries.associate {
        it.key.lowercase() to it.value
    }

    private val byFirstChar: Map<Char, List<String>> by lazy {
        WORDS.keys.groupBy { it[0] }
    }

    /** Exact (case-tolerant) lookup. */
    fun lookup(roman: String): String? =
        WORDS[roman] ?: lower[roman.lowercase()]

    /** Bangla for Roman words starting with [prefix], for the strip. */
    fun startingWith(prefix: String, limit: Int): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val p = prefix.lowercase()
        return WORDS.asSequence()
            .filter { it.key.lowercase().startsWith(p) && it.key.length > prefix.length }
            .sortedBy { it.key.length }
            .map { it.value }
            .distinct()
            .take(limit)
            .toList()
    }

    val size: Int get() = WORDS.size
}
