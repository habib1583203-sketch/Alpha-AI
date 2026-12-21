package com.example.data.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

enum class FunContentKind(val label: String) {
    QUOTE("Motivational Quote"),
    JOKE("Safe Joke"),
    TECH_FACT("Tech & Education Fact")
}

enum class FunContentLanguage(val displayName: String) {
    ENGLISH("English"),
    URDU("Urdu"),
    PASHTO("Pashto")
}

data class FunContentConfig(
    val jokeApiBaseUrl: String = "https://v2.jokeapi.dev/joke/Programming,Misc,Pun?safe-mode&type=single,twopart",
    val quoteApiBaseUrl: String = "https://zenquotes.io/api/random",
    val quotableApiBaseUrl: String = "https://api.quotable.io/random",
    val factApiBaseUrl: String = "https://uselessfacts.jsph.pl/api/v2/facts/random?language=en",
    val connectTimeoutMs: Int = 7000,
    val readTimeoutMs: Int = 8000
)

data class FunContentItem(
    val kind: FunContentKind,
    val text: String,
    val attribution: String?,
    val language: String,
    val providerLabel: String,
    val isLive: Boolean,
    val fallbackNote: String? = null,
    val status: ExternalApiStatus = if (isLive) ExternalApiStatus.SUCCESS else ExternalApiStatus.FAILED
)

object QuotesJokesFactsService {
    private const val TAG = "QuotesJokesFactsService"

    private val URDU_QUOTES = listOf(
        Pair("کامیابی کا راز مسلسل محنت اور صبر میں ہے۔", "حکمت کا قول"),
        Pair("علم ایک ایسا خزانہ ہے جو بانٹنے سے بڑھتا ہے۔", "تعلیمی قول"),
        Pair("ہر مشکل کے بعد آسانی ہے، بس اپنا حوصلہ بلند رکھیں۔", "حوصلہ افزا قول"),
        Pair("آج کی چھوٹی کوشش کل کی بڑی کامیابی کی بنیاد بنتی ہے۔", "مثبت سوچ")
    )

    private val ENGLISH_QUOTES = listOf(
        Pair("Small consistent steps build extraordinary skills over time.", "Alpha AI Curated Collection"),
        Pair("Learning how to learn is the most valuable engineering skill.", "Alpha AI Curated Collection"),
        Pair("Clarity comes from building, testing, and refining.", "Alpha AI Curated Collection")
    )

    private val URDU_JOKES = listOf(
        "استاد: بتاؤ دنیا کا سب سے تیز رفتار کیا ہے؟ شاگرد: سر، امتحانات کا آخری منٹ، جس میں پورا سال کا سلیبس یاد آ جاتا ہے!",
        "پروگرامر کی بیوی: بازار سے ایک لیٹر دودھ لے آؤ، اور اگر انڈے ملیں تو چھ لے آنا۔ پروگرامر چھ لیٹر دودھ لے آیا کیونکہ انڈے مل گئے تھے!",
        "دوست: یار تمہارا فون اتنا کیوں لٹکتا ہے؟ دوسرا دوست: شاید اس نے بھی میرے ساتھ آرام کرنے کا فیصلہ کر لیا ہے۔"
    )

    private val ENGLISH_JOKES = listOf(
        "Why do programmers prefer dark mode? Because light attracts bugs.",
        "There are only 10 kinds of people in the world: those who understand binary, and those who don't.",
        "Why did the developer go broke? Because they used up all their cache."
    )

    private val URDU_TECH_FACTS = listOf(
        "دنیا کا پہلا کمپیوٹر ماؤس 1964 میں لکڑی سے بنایا گیا تھا۔",
        "انٹرنیٹ پر ہر سیکنڈ لاکھوں ای میلز اور پیغامات فائبر آپٹک کیبلز کے ذریعے روشنی کی رفتار سے سفر کرتے ہیں۔",
        "پہلا 1 جی بی ہارڈ ڈرائیو (1980) کا وزن تقریباً 250 کلوگرام تھا اور قیمت 40,000 ڈالر تھی۔",
        "لفظ \"بگ\" (Bug) کمپیوٹر کی خرابی کے لیے اس وقت مشہور ہوا جب 1947 میں ایک حقیقی پتنگا ریلی مشین میں پھنس گیا تھا۔"
    )

    private val ENGLISH_TECH_FACTS = listOf(
        "The first computer mouse (1964) was carved out of wood by Douglas Engelbart.",
        "Over 95% of intercontinental internet traffic travels through undersea fiber-optic cables, not satellites.",
        "The Apollo 11 guidance computer had roughly 72 KB of read-only memory — far smaller than a single modern smartphone photo.",
        "In 1947, engineers taped a real moth into their logbook while debugging Harvard Mark II, popularizing the phrase 'computer bug'."
    )

    private val PASHTO_QUOTES = listOf(
        Pair("پوهه هغه رڼا ده چې د انسان لاره تل روښانه کوي.", "پښتو وینا"),
        Pair("صبر او پرله پسې هڅه د بریالیتوب تر ټولو غوره لار ده.", "د پند خبره"),
        Pair("هر ستر کار په کوچني ګام پیل کېږي؛ خپله هڅه مه پرېږده.", "مثبت فکر")
    )

    private val PASHTO_JOKES = listOf(
        "ښوونکی: په نړۍ کې تر ټولو چټک شی څه دی؟ زده کوونکی: استاده، د ازموینې وروستۍ شېبه چې ټول کتاب پکې سړي ته یادېږي!",
        "ملګري بل ملګري ته وویل: ستا مبایل ولې دومره ورو دی؟ هغه ورته وویل: فکر کوم زما غوندې ستړی شوی دی."
    )

    private val PASHTO_TECH_FACTS = listOf(
        "د نړۍ لومړنی کمپیوټر موږک په ۱۹۶۴ کال کې له لرګي څخه جوړ شوی و.",
        "د انټرنېټ له ۹۵ سلنې زیات نړیوال معلومات د سمندر لاندې فایبر آپټیک کیبلونو له لارې لېږدول کېږي.",
        "د اپولو ۱۱ فضايي بېړۍ کمپیوټر یوازې شاوخوا ۷۲ کیلو بایټ حافظه درلوده."
    )

    private val ANALYTICAL_OR_GENERATIVE_MARKERS = listOf(
        "explain ", "explain\n", "meaning of", "what does this", "analyze ", "analyse ",
        "interpret ", "who said", "who wrote", "author of", "source of",
        "speech", "essay", "article", "paragraph", "blog", "script",
        "write a ", "create a ", "compose a ", "draft a ", "generate a ",
        "translate ", "summarize ", "summarise ", "commentary", "review ",
        "this quote", "that quote", "above quote", "following quote",
        "this joke", "that joke", "above joke", "joke in this", "quote from ",
        "motivational letter", "motivational speech", "motivation letter",
        "why is this", "why is that", "help me understand",
        "تشریح", "مطلب", "څوک ویلې", "مضمون", "تقریر"
    )

    private val EXPLICIT_QUOTE_TRIGGERS = listOf(
        "give me a quote", "tell me a quote", "share a quote", "random quote",
        "daily quote", "motivational quote", "inspiring quote", "inspirational quote",
        "quote of the day", "one quote", "a quote", "some quotes", "need motivation",
        "motivate me", "aqwal", "aqwal-e-zareen", "ایک قول", "کوئی قول", "اقوال زریں",
        "یوه وینا", "پښتو وینا", "د پند خبره"
    )

    private val EXPLICIT_JOKE_TRIGGERS = listOf(
        "tell me a joke", "give me a joke", "share a joke", "random joke",
        "make me laugh", "hear a joke", "another joke", "funny joke", "a joke",
        "lateefa", "latifa", "chutkula", "لطیفہ", "لطیفے", "ټوکه", "ټوکې"
    )

    private val EXPLICIT_FACT_TRIGGERS = listOf(
        "tech fact", "fun fact", "random fact", "science fact", "educational fact",
        "did you know", "interesting fact", "fact of the day", "dilchasp haqeeqat",
        "دلچسپ حقیقت", "دلچسپ بات", "حقائق", "علمي حقیقت", "پوهنیز حقیقت"
    )

    private val PASHTO_SPECIFIC_CHARS = setOf('ښ', 'ږ', 'ټ', 'ډ', 'ړ', 'ڼ', 'ځ', 'څ', 'ې', 'ۍ', 'ګ')

    fun detectKind(prompt: String): FunContentKind? {
        val lower = prompt.trim().lowercase()
        if (lower.isBlank()) return null

        // Do not intercept analytical, writing, explanation, translation, or long-form requests meant for Gemini.
        if (ANALYTICAL_OR_GENERATIVE_MARKERS.any { lower.contains(it) }) return null
        if (lower.contains("\"") || lower.contains("“") || lower.contains("”")) return null

        return when {
            EXPLICIT_JOKE_TRIGGERS.any { lower.contains(it) } ||
                lower == "joke" || lower == "jokes" || lower == "funny story" -> FunContentKind.JOKE
            EXPLICIT_QUOTE_TRIGGERS.any { lower.contains(it) } ||
                lower == "quote" || lower == "quotes" || lower == "motivation" -> FunContentKind.QUOTE
            EXPLICIT_FACT_TRIGGERS.any { lower.contains(it) } ||
                lower == "fact" || lower == "facts" -> FunContentKind.TECH_FACT
            else -> null
        }
    }

    fun detectRequestedLanguage(prompt: String): FunContentLanguage {
        val lower = prompt.lowercase()
        if (lower.contains("pashto") || lower.contains("pushto") || lower.contains("pakhto") ||
            lower.contains("پښتو") || lower.contains("ټوکه") || lower.contains("ټوکې") ||
            prompt.any { it in PASHTO_SPECIFIC_CHARS }
        ) {
            return FunContentLanguage.PASHTO
        }
        if (lower.contains("urdu") || lower.contains("اردو") || lower.contains("lateefa") ||
            lower.contains("latifa") || lower.contains("chutkula") || lower.contains("aqwal") ||
            lower.contains("dilchasp") || prompt.any { it in '\u0600'..'\u06FF' }
        ) {
            return FunContentLanguage.URDU
        }
        return FunContentLanguage.ENGLISH
    }

    fun prefersUrdu(prompt: String): Boolean {
        return detectRequestedLanguage(prompt) == FunContentLanguage.URDU
    }

    suspend fun fetch(
        kind: FunContentKind,
        preferUrdu: Boolean = false,
        config: FunContentConfig = FunContentConfig(),
        seedIndex: Int = (System.currentTimeMillis() / 1000L).toInt().let { if (it < 0) -it else it },
        language: FunContentLanguage = if (preferUrdu) FunContentLanguage.URDU else FunContentLanguage.ENGLISH,
        allowNetwork: Boolean = true
    ): FunContentItem = withContext(Dispatchers.IO) {
        if (language == FunContentLanguage.URDU) {
            return@withContext curatedFallback(
                kind = kind,
                language = FunContentLanguage.URDU,
                seedIndex = seedIndex,
                reason = "Live public APIs provide English only — showing curated Urdu collection."
            )
        }
        if (language == FunContentLanguage.PASHTO) {
            return@withContext curatedFallback(
                kind = kind,
                language = FunContentLanguage.PASHTO,
                seedIndex = seedIndex,
                reason = "Live public APIs provide English only — showing curated Pashto collection."
            )
        }
        if (!allowNetwork) {
            return@withContext curatedFallback(
                kind = kind,
                language = FunContentLanguage.ENGLISH,
                seedIndex = seedIndex,
                reason = "Device is offline — showing offline curated collection.",
                status = ExternalApiStatus.CACHED
            )
        }

        try {
            when (kind) {
                FunContentKind.JOKE -> {
                    val body = httpGet(config.jokeApiBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                    val parsed = parseJokeApiResponse(body)
                    FunContentItem(
                        kind = FunContentKind.JOKE,
                        text = parsed,
                        attribution = "JokeAPI v2 (safe-mode)",
                        language = "English",
                        providerLabel = "JokeAPI v2 (Live)",
                        isLive = true
                    )
                }
                FunContentKind.QUOTE -> {
                    try {
                        val body = httpGet(config.quoteApiBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                        val (quote, author) = parseZenQuotesResponse(body)
                        FunContentItem(
                            kind = FunContentKind.QUOTE,
                            text = quote,
                            attribution = author,
                            language = "English",
                            providerLabel = "ZenQuotes API (Live)",
                            isLive = true,
                            status = ExternalApiStatus.SUCCESS
                        )
                    } catch (zenErr: CancellationException) {
                        throw zenErr
                    } catch (zenErr: Exception) {
                        Log.w(TAG, "ZenQuotes failed (${zenErr.message}); trying Quotable fallback")
                        if (config.quotableApiBaseUrl.isBlank()) {
                            throw zenErr
                        }
                        try {
                            val quotableBody = httpGet(config.quotableApiBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                            val (quote, author) = parseQuotableResponse(quotableBody)
                            FunContentItem(
                                kind = FunContentKind.QUOTE,
                                text = quote,
                                attribution = author,
                                language = "English",
                                providerLabel = "Quotable API (Live Fallback)",
                                isLive = true,
                                status = ExternalApiStatus.SUCCESS
                            )
                        } catch (quotableErr: CancellationException) {
                            throw quotableErr
                        } catch (quotableErr: Exception) {
                            throw IllegalStateException(
                                "ZenQuotes (${zenErr.localizedMessage ?: "error"}) and Quotable (${quotableErr.localizedMessage ?: "error"}) failed",
                                quotableErr
                            )
                        }
                    }
                }
                FunContentKind.TECH_FACT -> {
                    val body = httpGet(config.factApiBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                    val (fact, source) = parseUselessFactResponse(body)
                    FunContentItem(
                        kind = FunContentKind.TECH_FACT,
                        text = fact,
                        attribution = source,
                        language = "English",
                        providerLabel = "Useless Facts API (Live)",
                        isLive = true,
                        status = ExternalApiStatus.SUCCESS
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Live ${kind.label} fetch failed: ${e.message}")
            val msg = e.message.orEmpty().lowercase()
            val status = if ("429" in msg || "rate limit" in msg || "too many requests" in msg) {
                ExternalApiStatus.QUOTA_EXCEEDED
            } else {
                ExternalApiStatus.FAILED
            }
            curatedFallback(
                kind = kind,
                language = FunContentLanguage.ENGLISH,
                seedIndex = seedIndex,
                reason = "Live public API is currently unreachable or rate-limited (${e.localizedMessage ?: "network unavailable"}) — showing offline curated content.",
                status = status
            )
        }
    }

    internal fun parseJokeApiResponse(jsonStr: String): String {
        val obj = JSONObject(jsonStr)
        if (obj.optBoolean("error", false)) {
            throw IllegalStateException(obj.optString("message", "JokeAPI error"))
        }
        return when (obj.optString("type")) {
            "single" -> obj.getString("joke").trim()
            "twopart" -> "${obj.getString("setup").trim()}\n\n${obj.getString("delivery").trim()}"
            else -> throw IllegalStateException("Unexpected JokeAPI payload")
        }
    }

    internal fun parseZenQuotesResponse(jsonStr: String): Pair<String, String?> {
        val arr = JSONArray(jsonStr)
        if (arr.length() == 0) throw IllegalStateException("ZenQuotes returned empty array")
        val first = arr.getJSONObject(0)
        val quote = first.getString("q").trim()
        val author = first.optString("a").trim().ifBlank { null }
        if (author.equals("zenquotes.io", ignoreCase = true) ||
            quote.contains("too many requests", ignoreCase = true) ||
            quote.contains("rate limit", ignoreCase = true)
        ) {
            throw IllegalStateException("ZenQuotes rate limit reached")
        }
        return quote to author
    }

    internal fun parseQuotableResponse(jsonStr: String): Pair<String, String?> {
        val trimmed = jsonStr.trim()
        val obj = if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            if (arr.length() == 0) throw IllegalStateException("Quotable returned empty array")
            arr.getJSONObject(0)
        } else {
            JSONObject(trimmed)
        }
        val content = obj.getString("content").trim()
        if (content.isBlank()) throw IllegalStateException("Quotable returned empty quote")
        val author = obj.optString("author").trim().ifBlank { null }
        return content to author
    }

    internal fun parseUselessFactResponse(jsonStr: String): Pair<String, String?> {
        val obj = JSONObject(jsonStr)
        val text = obj.getString("text").trim()
        val source = obj.optString("source").trim().ifBlank { null }
        return text to source
    }

    private fun curatedFallback(
        kind: FunContentKind,
        language: FunContentLanguage,
        seedIndex: Int,
        reason: String,
        status: ExternalApiStatus = ExternalApiStatus.FAILED
    ): FunContentItem {
        val safeIdx = if (seedIndex < 0) -seedIndex else seedIndex
        return when (kind) {
            FunContentKind.QUOTE -> {
                val list = when (language) {
                    FunContentLanguage.URDU -> URDU_QUOTES
                    FunContentLanguage.PASHTO -> PASHTO_QUOTES
                    FunContentLanguage.ENGLISH -> ENGLISH_QUOTES
                }
                val (text, author) = list[safeIdx % list.size]
                FunContentItem(
                    kind = kind,
                    text = text,
                    attribution = author,
                    language = language.displayName,
                    providerLabel = "Curated Offline Collection",
                    isLive = false,
                    fallbackNote = reason,
                    status = status
                )
            }
            FunContentKind.JOKE -> {
                val list = when (language) {
                    FunContentLanguage.URDU -> URDU_JOKES
                    FunContentLanguage.PASHTO -> PASHTO_JOKES
                    FunContentLanguage.ENGLISH -> ENGLISH_JOKES
                }
                val text = list[safeIdx % list.size]
                FunContentItem(
                    kind = kind,
                    text = text,
                    attribution = null,
                    language = language.displayName,
                    providerLabel = "Curated Offline Collection",
                    isLive = false,
                    fallbackNote = reason,
                    status = status
                )
            }
            FunContentKind.TECH_FACT -> {
                val list = when (language) {
                    FunContentLanguage.URDU -> URDU_TECH_FACTS
                    FunContentLanguage.PASHTO -> PASHTO_TECH_FACTS
                    FunContentLanguage.ENGLISH -> ENGLISH_TECH_FACTS
                }
                val text = list[safeIdx % list.size]
                FunContentItem(
                    kind = kind,
                    text = text,
                    attribution = "Alpha AI Education Bank",
                    language = language.displayName,
                    providerLabel = "Curated Offline Collection",
                    isLive = false,
                    fallbackNote = reason,
                    status = status
                )
            }
        }
    }

    fun formatReply(item: FunContentItem): String = buildString {
        append("### ${item.kind.label}\n")
        append(item.text).append("\n")
        if (!item.attribution.isNullOrBlank()) {
            append("\n— *${item.attribution}*")
        }
        append("\n\n**Source:** ${item.providerLabel}")
        if (!item.isLive && !item.fallbackNote.isNullOrBlank()) {
            append("\n_${item.fallbackNote}_")
        }
    }

    private fun httpGet(urlString: String, connectTimeoutMs: Int, readTimeoutMs: Int): String {
        val conn = URL(urlString).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("User-Agent", "AlphaAI-Android/1.0")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (code != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("HTTP $code from $urlString")
            }
            body
        } finally {
            conn.disconnect()
        }
    }
}
