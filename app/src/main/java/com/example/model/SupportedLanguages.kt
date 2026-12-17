package com.example.model

data class SupportedLanguage(
    val id: String,
    val displayName: String,
    val nativeName: String,
    val speechTag: String,
    val ttsTag: String,
    val isRtl: Boolean = false,
    val aliases: List<String> = emptyList()
)

data class LanguageDetectionProfile(
    val languageId: String,
    val displayName: String,
    val bcp47Tag: String,
    val isRomanized: Boolean = false,
    val isMixed: Boolean = false,
    val isSupported: Boolean = true,
    val isUncertain: Boolean = false,
    val dominantLanguageId: String = languageId
)

data class ResolvedResponseLanguage(
    val profile: LanguageDetectionProfile,
    val fallbackFromHistory: Boolean = false,
    val needsClarification: Boolean = false,
    val targetInstructionLabel: String = profile.displayName
)

object SupportedLanguages {
    const val AUTO_OPTION = "Auto"
    const val OPTIONAL_NONE = ""

    val ALL: List<SupportedLanguage> = listOf(
        SupportedLanguage("en", "English", "English", "en-US", "en-US", false, listOf("english", "eng", "en-us", "en-gb", "angrezi")),
        SupportedLanguage("ur", "Urdu", "اردو", "ur-PK", "ur-PK", true, listOf("urdu", "اردو", "ur-pk", "ur-in")),
        SupportedLanguage("ps", "Pashto", "پښتو", "ps-AF", "ps-AF", true, listOf("pashto", "pukhto", "pakhto", "پښتو", "ps-af", "ps-pk")),
        SupportedLanguage("ar", "Arabic", "العربية", "ar-SA", "ar-SA", true, listOf("arabic", "arabi", "العربية", "عربي", "ar-sa")),
        SupportedLanguage("hi", "Hindi", "हिन्दी", "hi-IN", "hi-IN", false, listOf("hindi", "हिन्दी", "हिंदी", "hi-in")),
        SupportedLanguage("pa", "Punjabi", "ਪੰਜਾਬੀ / پنجابی", "pa-IN", "pa-IN", false, listOf("punjabi", "panjabi", "ਪੰਜਾਬੀ", "پنجابی", "pa-in", "pa-pk")),
        SupportedLanguage("fa", "Persian (Farsi)", "فارسی", "fa-IR", "fa-IR", true, listOf("persian", "farsi", "فارسی", "fa-ir")),
        SupportedLanguage("tr", "Turkish", "Türkçe", "tr-TR", "tr-TR", false, listOf("turkish", "turkce", "türkçe", "tr-tr")),
        SupportedLanguage("zh", "Chinese", "中文", "zh-CN", "zh-CN", false, listOf("chinese", "mandarin", "cantonese", "中文", "汉语", "zh-cn")),
        SupportedLanguage("ja", "Japanese", "日本語", "ja-JP", "ja-JP", false, listOf("japanese", "nihongo", "日本語", "ja-jp")),
        SupportedLanguage("ko", "Korean", "한국어", "ko-KR", "ko-KR", false, listOf("korean", "hangul", "한국어", "ko-kr")),
        SupportedLanguage("fr", "French", "Français", "fr-FR", "fr-FR", false, listOf("french", "francais", "français", "fr-fr")),
        SupportedLanguage("de", "German", "Deutsch", "de-DE", "de-DE", false, listOf("german", "deutsch", "de-de")),
        SupportedLanguage("es", "Spanish", "Español", "es-ES", "es-ES", false, listOf("spanish", "espanol", "español", "castellano", "es-es")),
        SupportedLanguage("pt", "Portuguese", "Português", "pt-BR", "pt-BR", false, listOf("portuguese", "portugues", "português", "pt-br", "pt-pt")),
        SupportedLanguage("ru", "Russian", "Русский", "ru-RU", "ru-RU", false, listOf("russian", "русский", "ru-ru")),
        SupportedLanguage("it", "Italian", "Italiano", "it-IT", "it-IT", false, listOf("italian", "italiano", "it-it")),
        SupportedLanguage("bn", "Bengali", "বাংলা", "bn-BD", "bn-BD", false, listOf("bengali", "bangla", "বাংলা", "bn-bd", "bn-in")),
        SupportedLanguage("id", "Indonesian", "Bahasa Indonesia", "id-ID", "id-ID", false, listOf("indonesian", "bahasa indonesia", "id-id")),
        SupportedLanguage("ms", "Malay", "Bahasa Melayu", "ms-MY", "ms-MY", false, listOf("malay", "bahasa melayu", "melayu", "ms-my")),
        SupportedLanguage("nl", "Dutch", "Nederlands", "nl-NL", "nl-NL", false, listOf("dutch", "nederlands", "nl-nl")),
        SupportedLanguage("th", "Thai", "ไทย", "th-TH", "th-TH", false, listOf("thai", "ไทย", "th-th")),
        SupportedLanguage("vi", "Vietnamese", "Tiếng Việt", "vi-VN", "vi-VN", false, listOf("vietnamese", "tieng viet", "tiếng việt", "vi-vn")),
        SupportedLanguage("sw", "Swahili", "Kiswahili", "sw-KE", "sw-KE", false, listOf("swahili", "kiswahili", "sw-ke", "sw-tz")),
        SupportedLanguage("el", "Greek", "Ελληνικά", "el-GR", "el-GR", false, listOf("greek", "ελληνικά", "el-gr")),
        SupportedLanguage("pl", "Polish", "Polski", "pl-PL", "pl-PL", false, listOf("polish", "polski", "pl-pl")),
        SupportedLanguage("ta", "Tamil", "தமிழ்", "ta-IN", "ta-IN", false, listOf("tamil", "தமிழ்", "ta-in")),
        SupportedLanguage("te", "Telugu", "తెలుగు", "te-IN", "te-IN", false, listOf("telugu", "తెలుగు", "te-in")),
        SupportedLanguage("mr", "Marathi", "मराठी", "mr-IN", "mr-IN", false, listOf("marathi", "मराठी", "mr-in")),
        SupportedLanguage("ne", "Nepali", "नेपाली", "ne-NP", "ne-NP", false, listOf("nepali", "नेपाली", "ne-np"))
    )

    private val byId = ALL.associateBy { it.id.lowercase() }

    fun findByNameOrCode(query: String?): SupportedLanguage? {
        if (query.isNullOrBlank()) return null
        val normalized = query.trim().lowercase()
        if (normalized == "auto") return null

        byId[normalized]?.let { return it }

        val prefix = normalized.substringBefore("-").substringBefore("_").substringBefore(" (").trim()
        byId[prefix]?.let { return it }

        return ALL.firstOrNull { lang ->
            lang.displayName.lowercase() == normalized ||
                lang.nativeName.lowercase() == normalized ||
                lang.speechTag.lowercase() == normalized ||
                normalized.startsWith(lang.displayName.lowercase()) ||
                lang.aliases.any { alias -> alias == normalized }
        }
    }

    fun formatLabel(lang: SupportedLanguage): String {
        return if (lang.displayName.equals(lang.nativeName, ignoreCase = true)) {
            lang.displayName
        } else {
            "${lang.displayName} (${lang.nativeName})"
        }
    }

    fun detectLanguageProfile(text: String): LanguageDetectionProfile {
        val trimmed = text.trim()
        if (trimmed.isBlank()) {
            return LanguageDetectionProfile("en", "English", "en-US", isUncertain = true)
        }
        val lower = trimmed.lowercase()

        // 0. Uncertain / punctuation-only / bare-name / ultra-ambiguous tokens
        val hasAnyLetter = trimmed.any { it.isLetter() }
        if (!hasAnyLetter) {
            return LanguageDetectionProfile("en", "English", "en-US", isUncertain = true)
        }
        val rawTokens = lower.split(Regex("[\\s,.!?؛،'\"():;\\-]+")).filter { it.isNotBlank() }
        val ultraAmbiguousSingleTokens = setOf("ok", "okay", "k", "yes", "no", "hmm", "hm", "salam", "salaam", "سلام", "habibullah", "habib", "alpha", "more", "info", "details")
        if (rawTokens.size == 1 && rawTokens.first() in ultraAmbiguousSingleTokens) {
            val langId = if (rawTokens.first() == "سلام") "ur" else "en"
            val name = if (langId == "ur") "Urdu" else "English"
            val tag = if (langId == "ur") "ur-PK" else "en-US"
            return LanguageDetectionProfile(langId, name, tag, isUncertain = true)
        }
        if (rawTokens.size == 2 && rawTokens.all { it in setOf("habibullah", "alpha", "ai", "more", "info", "details", "ok", "yes") }) {
            return LanguageDetectionProfile("en", "English", "en-US", isUncertain = true)
        }

        // 1. Distinct East/South/Southeast Asian & European non-Latin scripts
        val hasHangul = trimmed.any { it in '\uAC00'..'\uD7AF' || it in '\u1100'..'\u11FF' || it in '\u3130'..'\u318F' }
        if (hasHangul) return LanguageDetectionProfile("ko", "Korean", "ko-KR")

        val hasKana = trimmed.any { it in '\u3040'..'\u309F' || it in '\u30A0'..'\u30FF' }
        if (hasKana) return LanguageDetectionProfile("ja", "Japanese", "ja-JP")

        val hasCjk = trimmed.any { it in '\u4E00'..'\u9FFF' }
        if (hasCjk) return LanguageDetectionProfile("zh", "Chinese", "zh-CN")

        if (trimmed.any { it in '\u0E00'..'\u0E7F' }) return LanguageDetectionProfile("th", "Thai", "th-TH")
        if (trimmed.any { it in '\u0980'..'\u09FF' }) return LanguageDetectionProfile("bn", "Bengali", "bn-BD")
        if (trimmed.any { it in '\u0A00'..'\u0A7F' }) return LanguageDetectionProfile("pa", "Punjabi", "pa-IN")
        if (trimmed.any { it in '\u0B80'..'\u0BFF' }) return LanguageDetectionProfile("ta", "Tamil", "ta-IN")
        if (trimmed.any { it in '\u0C00'..'\u0C7F' }) return LanguageDetectionProfile("te", "Telugu", "te-IN")
        if (trimmed.any { it in '\u0370'..'\u03FF' }) return LanguageDetectionProfile("el", "Greek", "el-GR")
        if (trimmed.any { it in '\u0400'..'\u04FF' }) return LanguageDetectionProfile("ru", "Russian", "ru-RU")

        // Devanagari: Hindi vs Marathi vs Nepali
        if (trimmed.any { it in '\u0900'..'\u097F' }) {
            val marathiMarkers = listOf("आहे", "नाही", "तुम्ही", "मला", "माझं", "माझा", "माझी", "कसे", "कसा", "मराठी", "होय", "धन्यवाद")
            val nepaliMarkers = listOf("छु", "तपाईं", "मेरो", "नेपाली", "के छ", "होइन", "हजुर", "धन्यबाद", "गर्नुहोस्", "राम्रो")
            return when {
                marathiMarkers.any { lower.contains(it) } || trimmed.contains('ळ') ->
                    LanguageDetectionProfile("mr", "Marathi", "mr-IN")
                nepaliMarkers.any { lower.contains(it) } ->
                    LanguageDetectionProfile("ne", "Nepali", "ne-NP")
                else ->
                    LanguageDetectionProfile("hi", "Hindi", "hi-IN")
            }
        }

        // Perso-Arabic script: Pashto vs Urdu vs Persian (Farsi) vs Shahmukhi Punjabi vs Arabic
        // Mixed-script safeguard: do not let a single embedded Arabic-script proper noun (e.g. "Tell me about حبیب اللہ")
        // override a clearly English/Latin sentence frame.
        val arabicScriptCount = trimmed.count { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' }
        val latinLetterCount = trimmed.count { it in 'a'..'z' || it in 'A'..'Z' }
        val latinWordsPrecheck = lower.split(Regex("[\\s,.!?؛،'\"():;]+")).filter { it.isNotBlank() }.toSet()
        val englishFrameWords = setOf(
            "who", "what", "where", "when", "why", "how", "tell", "explain", "describe", "about",
            "is", "are", "was", "were", "did", "does", "can", "could", "would", "please",
            "summary", "projects", "project", "education", "biography", "history", "creator"
        )
        val englishFrameHits = latinWordsPrecheck.count { it in englishFrameWords }
        val hasArabicBlock = arabicScriptCount > 0 &&
            !(latinLetterCount > arabicScriptCount * 2 && englishFrameHits >= 2)
        if (hasArabicBlock) {
            val isMixedWithLatin = latinLetterCount >= 4
            val arabicTokens = lower.split(Regex("[\\s,.!?؛،'\"():;\\-]+")).filter { it.isNotBlank() }.toSet()
            val pashtoChars = setOf('ټ', 'څ', 'ځ', 'ډ', 'ړ', 'ږ', 'ښ', 'ګ', 'ڼ', 'ې', 'ۍ')
            val pashtoTokenWords = setOf(
                "پښتو", "څنګه", "ستاسو", "زما", "زه", "یم", "کوي", "ژباړه", "مرسته",
                "جوړ", "چا", "خپل", "ژوند", "پوهنه", "اړه", "راته", "ووایه", "د", "په"
            )
            val pashtoScore = arabicTokens.count { it in pashtoTokenWords }
            val hasUniquePashtoToken = arabicTokens.any {
                it in setOf("پښتو", "څنګه", "ستاسو", "زما", "زه", "یم", "کوي", "ژباړه", "مرسته", "جوړ", "چا", "خپل", "ژوند", "پوهنه", "راته", "ووایه")
            }
            if (trimmed.any { it in pashtoChars } || hasUniquePashtoToken || pashtoScore >= 2) {
                return LanguageDetectionProfile("ps", "Pashto", "ps-AF", isMixed = isMixedWithLatin)
            }

            val urduChars = setOf('ٹ', 'ڈ', 'ڑ', 'ے', 'ں', 'ھ')
            val urduWords = listOf("اردو", "کیسے", "ہیں", "ہوں", "میرا", "میری", "آپ", "بہت", "کیا", "نہیں", "گیا", "اچھا", "ترجمہ", "کریں", "مجھے", "تم", "گزرا", "بتائیں", "تعلیم")
            if (trimmed.any { it in urduChars } || urduWords.any { lower.contains(it) }) {
                return LanguageDetectionProfile("ur", "Urdu", "ur-PK")
            }

            val shahmukhiPunjabiWords = listOf("پنجابی", "تسی", "ساڈا", "تواڈا", "مینوں", "کی حال", "ودیا")
            if (shahmukhiPunjabiWords.any { lower.contains(it) }) {
                return LanguageDetectionProfile("pa", "Punjabi", "pa-PK")
            }

            val persianWords = listOf("فارسی", "چگونه", "هستم", "هستید", "خیلی", "شما", "ممنون", "می‌", "می ", "چطور", "خوبم", "ترجمه کنید", "لطفاً", "سلام خوبی")
            if (persianWords.any { lower.contains(it) }) {
                return LanguageDetectionProfile("fa", "Persian (Farsi)", "fa-IR")
            }

            val arabicWords = listOf("كيف", "حالك", "مرحبا", "شكرا", "العربية", "ماذا", "أريد", "ترجم", "هذا", "إلى", "السلام", "أنا", "أنت", "صباح", "مساء", "لماذا")
            val arabicChars = setOf('ة', 'أ', 'إ', 'ؤ', 'ئ', 'ى')
            if (arabicWords.any { lower.contains(it) } || trimmed.any { it in arabicChars }) {
                return LanguageDetectionProfile("ar", "Arabic", "ar-SA")
            }

            // Ambiguous Perso-Arabic fallback: check for Persian letters گ/پ/چ/ژ without Arabic-specific chars
            if (trimmed.any { it in setOf('پ', 'چ', 'ژ', 'گ') }) {
                return LanguageDetectionProfile("fa", "Persian (Farsi)", "fa-IR")
            }
            return LanguageDetectionProfile("ar", "Arabic", "ar-SA")
        }

        // Unsupported non-Latin scripts check (Hebrew, Georgian, Armenian, Ethiopic, Khmer, Lao, Sinhala, etc.)
        val hasUnsupportedNonLatin = trimmed.any { ch ->
            val code = ch.code
            (code in 0x0530..0x05FF) || (code in 0x10A0..0x10FF) || (code in 0x1200..0x137F) ||
                (code in 0x0D80..0x0DFF) || (code in 0x0E80..0x0EFF) || (code in 0x1780..0x17FF)
        }
        if (hasUnsupportedNonLatin) {
            return LanguageDetectionProfile("other", "Other Language", "en-US", isSupported = false)
        }

        // 2. Latin-script languages
        val words = lower.split(Regex("[\\s,.!?؛،'\"():;]+")).filter { it.isNotBlank() }.toSet()

        // Vietnamese unique diacritics / tokens
        val vietnameseChars = setOf('ă', 'â', 'đ', 'ê', 'ô', 'ơ', 'ư', 'á', 'à', 'ả', 'ã', 'ạ', 'ắ', 'ằ', 'ẳ', 'ẵ', 'ặ', 'ấ', 'ầ', 'ẩ', 'ẫ', 'ậ', 'ế', 'ề', 'ể', 'ễ', 'ệ', 'ỉ', 'ĩ', 'ị', 'ố', 'ồ', 'ổ', 'ỗ', 'ộ', 'ớ', 'ờ', 'ở', 'ỡ', 'ợ', 'ủ', 'ũ', 'ụ', 'ứ', 'ừ', 'ử', 'ữ', 'ự', 'ỳ', 'ỷ', 'ỹ', 'ỵ')
        val vietnameseUnique = setOf('ă', 'đ', 'ơ', 'ư', 'ả', 'ạ', 'ắ', 'ằ', 'ẳ', 'ẵ', 'ặ', 'ấ', 'ầ', 'ẩ', 'ẫ', 'ậ', 'ế', 'ề', 'ể', 'ễ', 'ệ', 'ỉ', 'ị', 'ố', 'ồ', 'ổ', 'ỗ', 'ộ', 'ớ', 'ờ', 'ở', 'ỡ', 'ợ', 'ủ', 'ụ', 'ứ', 'ừ', 'ử', 'ữ', 'ự', 'ỷ', 'ỵ')
        if (lower.any { it in vietnameseUnique } || lower.contains("xin chào") || lower.contains("cảm ơn") || lower.contains("tiếng việt") ||
            (lower.any { it in vietnameseChars } && words.any { it in setOf("bạn", "tôi", "không", "là", "và") })
        ) {
            return LanguageDetectionProfile("vi", "Vietnamese", "vi-VN")
        }

        // Turkish
        val turkishUnique = setOf('ğ', 'ş', 'ı', 'İ')
        val turkishWords = setOf("merhaba", "nasılsın", "nasilsin", "teşekkür", "tesekkur", "teşekkürler", "türkçe", "turkce", "günaydın", "iyiyim", "evet", "hayır", "değil", "lütfen", "benim", "senin")
        if (trimmed.any { it in turkishUnique } || words.count { it in turkishWords } >= 1) {
            return LanguageDetectionProfile("tr", "Turkish", "tr-TR")
        }

        // Polish
        val polishUnique = setOf('ą', 'ć', 'ę', 'ł', 'ń', 'ś', 'ź', 'ż')
        val polishWords = setOf("cześć", "czesc", "dziękuję", "dziekuje", "proszę", "prosze", "polski", "jestem", "jak", "się", "dzień", "dobry")
        if (lower.any { it in polishUnique } || words.count { it in polishWords } >= 2) {
            return LanguageDetectionProfile("pl", "Polish", "pl-PL")
        }

        // Roman Pashto & Mixed Pashto-English (evaluated before Roman Urdu so Pashto particles like "da", "pa", "ke", "ma rata" aren't misclassified)
        val englishStructureWords = setOf(
            "who", "what", "where", "when", "why", "how", "tell", "explain", "describe", "about",
            "is", "are", "was", "were", "did", "does", "do", "can", "could", "would", "please",
            "the", "and", "with", "from", "for", "his", "her", "their", "you", "me", "give", "show"
        )
        val englishStrongWords = setOf(
            "project", "projects", "code", "kotlin", "android", "function", "database", "firebase", "error",
            "debug", "algorithm", "software", "explain", "summary", "schedule", "meeting",
            "feeling", "today", "actually", "because", "understand", "learning", "weekend",
            "career", "interview", "presentation", "design", "architecture", "server", "translate"
        )
        val englishStructureHits = words.count { it in englishStructureWords }
        val englishStrongHits = words.count { it in englishStrongWords }

        val pashtoUniqueMarkers = setOf(
            "tsanga", "sanga", "zama", "zma", "staso", "sta", "pukhto", "pakhto", "pashto", "wrora", "yarana",
            "manana", "rata", "mata", "warta", "raka", "warka", "asana", "karray", "karay",
            "poh", "pohigam", "shaway", "shwa", "munga", "mung", "taso", "tsok", "sok", "walay", "wale",
            "kawa", "kawi", "kaway", "woko", "wokra", "khair", "waya", "owaya", "khpal", "pezhani",
            "malumat", "charta", "zdakra", "zdakre", "jore", "jorawe", "khabara"
        )
        val pashtoSupportMarkers = setOf(
            "da", "pa", "ke", "ma", "ta", "ka", "de", "day", "kha", "der", "ye", "yam", "ba", "jor", "zda", "os", "umar"
        )
        val pashtoPhraseHit = lower.contains("tsanga ye") || lower.contains("sanga ye") ||
            lower.contains("kha yam") || lower.contains("der kha") || lower.contains("pa khair") ||
            lower.contains("cha jor karay") || lower.contains("tsok jor") || lower.contains("ma rata") || lower.contains("ta rata") ||
            lower.contains("pa asana") || lower.contains("pa pashto") || lower.contains("pa pukhto") ||
            lower.contains("pa pakhto") || Regex("\\bda\\b.+\\bke\\b").containsMatchIn(lower)
        val uniquePashtoHits = words.count { it in pashtoUniqueMarkers }
        val totalPashtoHits = uniquePashtoHits + words.count { it in pashtoSupportMarkers }
        val pashtoRomanHit = pashtoPhraseHit || (uniquePashtoHits >= 1 && (totalPashtoHits >= 2 || uniquePashtoHits >= 2))
        if (pashtoRomanHit) {
            if (englishStructureHits >= 3 && uniquePashtoHits <= 1 && !pashtoPhraseHit) {
                return LanguageDetectionProfile(
                    languageId = "en",
                    displayName = "English",
                    bcp47Tag = "en-US",
                    isMixed = true,
                    dominantLanguageId = "en"
                )
            }
            val isMixed = (englishStrongHits >= 1 || englishStructureHits >= 2) && words.size >= 4
            val label = if (isMixed) "Mixed Roman Pashto & English" else "Roman Pashto"
            return LanguageDetectionProfile("ps", label, "ps-AF", isRomanized = true, isMixed = isMixed)
        }

        // Roman Urdu & Mixed Urdu-English
        val romanUrduMarkers = setOf(
            "kya", "kyu", "kyun", "kyunki", "hai", "hain", "ho", "hun", "hoon", "yaar", "yar", "bhai", "jani",
            "kaise", "kese", "kesa", "theek", "thik", "nahi", "nhi", "ni", "karo", "karna", "krna",
            "batao", "btao", "acha", "accha", "bohat", "boht", "bahut", "samajh", "smjh", "mazak",
            "gapshup", "gupshup", "dil", "udaas", "khush", "pareshan", "tum", "aap", "ap", "mera",
            "meri", "mere", "hum", "mein", "main", "aur", "lekin", "magar", "phir", "fir", "abhi",
            "kal", "aaj", "subah", "raat", "waqt", "mausam", "barish", "kisne", "kiski", "uska",
            "uski", "bhejo", "dikhao", "chahiye", "chahie", "lagao", "sunao", "zindagi", "dost",
            "tarjuma", "iska", "iski", "kaun", "kon", "banaya", "bnaya", "banai", "baray", "bare",
            "mutaliq", "mutalliq", "umar", "umr", "parhta", "padhta", "kahan", "rehta", "kaam",
            "likho", "samjhao", "kaunsa", "kitni", "kitne", "kuch", "sab", "pehle", "baad",
            "sath", "saath", "wala", "wale", "wali", "apne", "apna", "apni"
        )
        val romanUrduHits = words.count { it in romanUrduMarkers }
        if (romanUrduHits >= 1) {
            // If user wrote an English-dominant sentence with 1 casual Urdu particle (e.g., "Tell me about Habibullah's Kotlin project, yaar please")
            if (englishStructureHits >= 3 && romanUrduHits == 1) {
                return LanguageDetectionProfile(
                    languageId = "en",
                    displayName = "English",
                    bcp47Tag = "en-US",
                    isMixed = true,
                    dominantLanguageId = "en"
                )
            }
            return if ((englishStrongHits >= 1 || englishStructureHits >= 2) && words.size >= 4) {
                LanguageDetectionProfile("ur-en", "Mixed Urdu & English", "ur-PK", isRomanized = true, isMixed = true, dominantLanguageId = "ur-en")
            } else {
                LanguageDetectionProfile("ur-roman", "Roman Urdu", "ur-PK", isRomanized = true)
            }
        }

        // European & Austronesian & African Latin languages
        val germanWords = setOf("hallo", "guten", "morgen", "abend", "danke", "bitte", "ich", "nicht", "und", "wie", "geht", "deutsch", "warum", "können")
        if (lower.contains('ß') || words.count { it in germanWords } >= 2 || (lower.any { it in setOf('ä', 'ö', 'ü') } && words.any { it in germanWords })) {
            return LanguageDetectionProfile("de", "German", "de-DE")
        }

        val frenchWords = setOf("bonjour", "salut", "merci", "comment", "allez", "vous", "suis", "français", "francais", "pourquoi", "avec", "aujourd'hui", "pouvez")
        if (lower.contains('œ') || words.count { it in frenchWords } >= 2 || (lower.any { it in setOf('é', 'è', 'ê', 'à', 'ç', 'ù') } && words.any { it in frenchWords + setOf("je", "tu", "le", "la", "est", "une") })) {
            return LanguageDetectionProfile("fr", "French", "fr-FR")
        }

        val spanishWords = setOf("hola", "gracias", "cómo", "como", "estás", "estas", "buenos", "días", "dias", "qué", "que", "español", "espanol", "por", "favor", "puedes")
        if (lower.contains('ñ') || lower.contains('¿') || lower.contains('¡') || words.count { it in spanishWords } >= 2) {
            return LanguageDetectionProfile("es", "Spanish", "es-ES")
        }

        val portugueseWords = setOf("olá", "ola", "obrigado", "obrigada", "tudo", "bem", "você", "voce", "português", "portugues", "bom", "dia", "não", "nao", "como", "está")
        if (lower.contains('ã') || lower.contains('õ') || words.count { it in portugueseWords } >= 2) {
            return LanguageDetectionProfile("pt", "Portuguese", "pt-BR")
        }

        val italianWords = setOf("ciao", "grazie", "buongiorno", "come", "stai", "italiano", "favore", "sono", "molto", "bene", "perché", "perche", "cosa")
        if (words.count { it in italianWords } >= 2) {
            return LanguageDetectionProfile("it", "Italian", "it-IT")
        }

        val dutchWords = setOf("hallo", "goedemorgen", "dank", "alsjeblieft", "nederlands", "hoe", "gaat", "het", "met", "jou", "ik", "ben", "niet")
        if (words.count { it in dutchWords } >= 2) {
            return LanguageDetectionProfile("nl", "Dutch", "nl-NL")
        }

        val indonesianWords = setOf("halo", "apa", "kabar", "terima", "kasih", "selamat", "pagi", "saya", "kamu", "tidak", "bagaimana", "indonesia", "bisa")
        val malayWords = setOf("khabar", "awak", "melayu", "boleh", "macam", "mana", "terima", "kasih", "selamat")
        if (words.count { it in malayWords } >= 2 && ("khabar" in words || "awak" in words || "melayu" in words || "macam" in words)) {
            return LanguageDetectionProfile("ms", "Malay", "ms-MY")
        }
        if (words.count { it in indonesianWords } >= 2) {
            return LanguageDetectionProfile("id", "Indonesian", "id-ID")
        }

        val swahiliWords = setOf("habari", "jambo", "asante", "shikamoo", "kiswahili", "nzuri", "sana", "karibu", "mambo", "tafadhali", "kwaheri", "ndiyo")
        if (words.count { it in swahiliWords } >= 1 && ("habari" in words || "jambo" in words || "asante" in words || "kiswahili" in words || "shikamoo" in words)) {
            return LanguageDetectionProfile("sw", "Swahili", "sw-KE")
        }

        return LanguageDetectionProfile("en", "English", "en-US")
    }

    /**
     * Resolves the response language strictly from the latest user message.
     * - Clear latest user messages ALWAYS override any earlier conversation turns or stored data language.
     * - Only if the latest message is genuinely uncertain (e.g. punctuation, bare name, ambiguous single token),
     *   falls back to the most recent clear user message in history or marks clarification needed.
     */
    fun resolveResponseLanguage(
        latestUserMessage: String,
        recentHistory: List<Pair<String, String>> = emptyList()
    ): ResolvedResponseLanguage {
        val latestProfile = detectLanguageProfile(latestUserMessage)
        if (!latestProfile.isUncertain) {
            return ResolvedResponseLanguage(
                profile = latestProfile,
                fallbackFromHistory = false,
                needsClarification = false,
                targetInstructionLabel = formatTargetInstructionLabel(latestProfile)
            )
        }

        val previousClearUserProfile = recentHistory
            .asReversed()
            .firstOrNull { (role, text) ->
                role == "user" && text.isNotBlank() && !detectLanguageProfile(text).isUncertain
            }
            ?.let { (_, text) -> detectLanguageProfile(text) }

        if (previousClearUserProfile != null) {
            return ResolvedResponseLanguage(
                profile = previousClearUserProfile,
                fallbackFromHistory = true,
                needsClarification = false,
                targetInstructionLabel = formatTargetInstructionLabel(previousClearUserProfile)
            )
        }

        return ResolvedResponseLanguage(
            profile = latestProfile,
            fallbackFromHistory = false,
            needsClarification = true,
            targetInstructionLabel = formatTargetInstructionLabel(latestProfile)
        )
    }

    private fun formatTargetInstructionLabel(profile: LanguageDetectionProfile): String {
        return when {
            profile.languageId == "ur-en" -> "Mixed Urdu & English (natural conversational blend)"
            profile.languageId == "ur-roman" -> "Roman Urdu"
            profile.languageId == "ps" && profile.isRomanized -> "Roman Pashto"
            profile.languageId == "en" && profile.isMixed -> "English (preserving natural phrasing and technical terms)"
            else -> profile.displayName
        }
    }
}
