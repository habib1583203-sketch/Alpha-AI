package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class CurrencyEndpointConfig(
    // ExchangeRate-API Open Access: free, no API key required, includes PKR, USD, EUR, GBP, AED, SAR, INR, etc.
    val exchangeRateApiBaseUrl: String = "https://open.er-api.com/v6/latest",
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 8000,
    val cacheTtlMs: Long = 60L * 60L * 1000L // 1 hour
)

data class CachedExchangeRates(
    val baseCurrency: String,
    val rates: Map<String, Double>,
    val rateDateUtc: String,
    val fetchedAtMillis: Long,
    val providerLabel: String = "ExchangeRate-API Open Access (open.er-api.com)"
)

data class CurrencyConversionResult(
    val amount: Double,
    val fromCurrency: String,
    val toCurrency: String,
    val convertedAmount: Double,
    val rate: Double,
    val rateDateUtc: String,
    val isCached: Boolean,
    val cachedAtMillis: Long?,
    val providerLabel: String
)

sealed interface CurrencyConversionOutcome {
    data class Success(val result: CurrencyConversionResult) : CurrencyConversionOutcome
    data class Failed(val reason: String) : CurrencyConversionOutcome
}

data class UnitConversionResult(
    val amount: Double,
    val fromUnit: String,
    val toUnit: String,
    val convertedAmount: Double,
    val category: String
)

object CurrencyAndUnitConverterService {
    private const val TAG = "CurrencyUnitConverter"
    private const val PREFS_NAME = "alpha_currency_cache_v1"
    private const val PREFS_KEY_RATES = "rates_by_base"
    private val rateCache = ConcurrentHashMap<String, CachedExchangeRates>()
    @Volatile
    private var persistentPrefs: SharedPreferences? = null

    private val CURRENCY_ALIASES = mapOf(
        "pkr" to "PKR", "rupee" to "PKR", "rupees" to "PKR", "rupay" to "PKR", "rupiya" to "PKR", "rs" to "PKR", "pakistani rupee" to "PKR", "روپے" to "PKR", "روپیہ" to "PKR",
        "usd" to "USD", "dollar" to "USD", "dollars" to "USD", "us dollar" to "USD", "$" to "USD", "ڈالر" to "USD",
        "eur" to "EUR", "euro" to "EUR", "euros" to "EUR", "€" to "EUR", "یورو" to "EUR",
        "gbp" to "GBP", "pound" to "GBP", "pounds" to "GBP", "sterling" to "GBP", "£" to "GBP", "پاؤنڈ" to "GBP",
        "aed" to "AED", "dirham" to "AED", "dirhams" to "AED", "درہم" to "AED",
        "sar" to "SAR", "riyal" to "SAR", "riyals" to "SAR", "ریال" to "SAR",
        "inr" to "INR", "indian rupee" to "INR",
        "cny" to "CNY", "yuan" to "CNY", "rmb" to "CNY",
        "jpy" to "JPY", "yen" to "JPY",
        "cad" to "CAD", "aud" to "AUD", "try" to "TRY", "bdt" to "BDT",
        "afn" to "AFN", "afghani" to "AFN", "افغانی" to "AFN", "افغانیو" to "AFN",
        "irr" to "IRR"
    )

    val KNOWN_CURRENCIES = CURRENCY_ALIASES.values.toSet()

    fun initPersistentCache(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        persistentPrefs = prefs
        loadCacheFromPrefs(prefs)
    }

    fun clearCache() {
        rateCache.clear()
        persistentPrefs?.edit()?.remove(PREFS_KEY_RATES)?.apply()
    }

    private fun persistCacheToPrefs() {
        val prefs = persistentPrefs ?: return
        try {
            val root = JSONObject()
            for ((base, table) in rateCache) {
                val ratesObj = JSONObject()
                table.rates.forEach { (code, value) -> ratesObj.put(code, value) }
                root.put(
                    base,
                    JSONObject().apply {
                        put("baseCurrency", table.baseCurrency)
                        put("rateDateUtc", table.rateDateUtc)
                        put("fetchedAtMillis", table.fetchedAtMillis)
                        put("providerLabel", table.providerLabel)
                        put("rates", ratesObj)
                    }
                )
            }
            prefs.edit().putString(PREFS_KEY_RATES, root.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist currency cache: ${e.message}")
        }
    }

    private fun loadCacheFromPrefs(prefs: SharedPreferences) {
        val raw = prefs.getString(PREFS_KEY_RATES, null) ?: return
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val base = keys.next().uppercase()
                val obj = root.optJSONObject(base) ?: continue
                val ratesObj = obj.optJSONObject("rates") ?: continue
                val map = mutableMapOf<String, Double>()
                val rKeys = ratesObj.keys()
                while (rKeys.hasNext()) {
                    val c = rKeys.next().uppercase()
                    val v = ratesObj.optDouble(c, Double.NaN)
                    if (!v.isNaN() && !v.isInfinite() && v > 0.0) map[c] = v
                }
                if (map.isNotEmpty()) {
                    rateCache[base] = CachedExchangeRates(
                        baseCurrency = obj.optString("baseCurrency", base),
                        rates = map,
                        rateDateUtc = obj.optString("rateDateUtc", "Unknown date"),
                        fetchedAtMillis = obj.optLong("fetchedAtMillis", 0L),
                        providerLabel = obj.optString("providerLabel", "ExchangeRate-API Open Access (open.er-api.com)")
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load persisted currency cache: ${e.message}")
        }
    }

    fun resolveCurrencyCode(raw: String): String? {
        val cleaned = raw.trim().lowercase()
        return CURRENCY_ALIASES[cleaned]
            ?: cleaned.uppercase().takeIf { it.matches(Regex("^[A-Z]{3}$")) }
    }

    fun getCachedCurrency(
        amount: Double,
        fromCurrency: String,
        toCurrency: String,
        maxAgeMs: Long = 60L * 60L * 1000L,
        nowMillis: Long = System.currentTimeMillis()
    ): CurrencyConversionOutcome? {
        if (amount.isNaN() || amount.isInfinite() || amount < 0.0) return null
        val from = resolveCurrencyCode(fromCurrency) ?: return null
        val to = resolveCurrencyCode(toCurrency) ?: return null
        if (from == to) {
            return CurrencyConversionOutcome.Success(
                CurrencyConversionResult(
                    amount = amount,
                    fromCurrency = from,
                    toCurrency = to,
                    convertedAmount = amount,
                    rate = 1.0,
                    rateDateUtc = "Identity rate",
                    isCached = false,
                    cachedAtMillis = null,
                    providerLabel = "Local"
                )
            )
        }
        val directCached = rateCache[from]
        val candidateCached = when {
            directCached != null && nowMillis - directCached.fetchedAtMillis <= maxAgeMs -> directCached
            else -> {
                val usdCached = rateCache["USD"]
                if (usdCached != null && nowMillis - usdCached.fetchedAtMillis <= maxAgeMs) {
                    deriveCrossRates(usdCached, from)
                } else null
            }
        }
        if (directCached != null && nowMillis - directCached.fetchedAtMillis > maxAgeMs) {
            rateCache.remove(from)
            persistCacheToPrefs()
        }
        val rate = candidateCached?.rates?.get(to) ?: return null
        return CurrencyConversionOutcome.Success(
            CurrencyConversionResult(
                amount = amount,
                fromCurrency = from,
                toCurrency = to,
                convertedAmount = amount * rate,
                rate = rate,
                rateDateUtc = candidateCached.rateDateUtc,
                isCached = true,
                cachedAtMillis = candidateCached.fetchedAtMillis,
                providerLabel = "${candidateCached.providerLabel} (Cached)"
            )
        )
    }

    suspend fun convertCurrency(
        amount: Double,
        fromCurrency: String,
        toCurrency: String,
        config: CurrencyEndpointConfig = CurrencyEndpointConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): CurrencyConversionOutcome = withContext(Dispatchers.IO) {
        if (amount.isNaN() || amount.isInfinite() || amount < 0.0) {
            return@withContext CurrencyConversionOutcome.Failed("Please provide a valid non-negative amount.")
        }
        val from = resolveCurrencyCode(fromCurrency)
            ?: return@withContext CurrencyConversionOutcome.Failed("Unknown source currency: $fromCurrency")
        val to = resolveCurrencyCode(toCurrency)
            ?: return@withContext CurrencyConversionOutcome.Failed("Unknown target currency: $toCurrency")

        if (from == to) {
            return@withContext CurrencyConversionOutcome.Success(
                CurrencyConversionResult(
                    amount = amount,
                    fromCurrency = from,
                    toCurrency = to,
                    convertedAmount = amount,
                    rate = 1.0,
                    rateDateUtc = "Identity rate",
                    isCached = false,
                    cachedAtMillis = null,
                    providerLabel = "Local"
                )
            )
        }

        val url = "${config.exchangeRateApiBaseUrl.trimEnd('/')}/$from"
        try {
            val jsonStr = httpGet(url, config.connectTimeoutMs, config.readTimeoutMs)
            val parsed = parseExchangeRatesResponse(jsonStr, from, nowMillis)
            rateCache[from] = parsed
            persistCacheToPrefs()
            val rate = parsed.rates[to]
                ?: return@withContext CurrencyConversionOutcome.Failed("Exchange rate for $to is unavailable from provider.")
            CurrencyConversionOutcome.Success(
                CurrencyConversionResult(
                    amount = amount,
                    fromCurrency = from,
                    toCurrency = to,
                    convertedAmount = amount * rate,
                    rate = rate,
                    rateDateUtc = parsed.rateDateUtc,
                    isCached = false,
                    cachedAtMillis = null,
                    providerLabel = parsed.providerLabel
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Live exchange rate lookup failed for $from->$to: ${e.message}")
            val directCached = rateCache[from]
            val candidateCached = when {
                directCached != null && nowMillis - directCached.fetchedAtMillis <= config.cacheTtlMs -> directCached
                else -> {
                    val usdCached = rateCache["USD"]
                    if (usdCached != null && nowMillis - usdCached.fetchedAtMillis <= config.cacheTtlMs) {
                        deriveCrossRates(usdCached, from)
                    } else null
                }
            }
            val hadExpiredEntry = (directCached != null && nowMillis - directCached.fetchedAtMillis > config.cacheTtlMs) ||
                (directCached == null && rateCache["USD"]?.let { nowMillis - it.fetchedAtMillis > config.cacheTtlMs } == true)
            if (directCached != null && nowMillis - directCached.fetchedAtMillis > config.cacheTtlMs) {
                rateCache.remove(from)
                persistCacheToPrefs()
            }
            val rate = candidateCached?.rates?.get(to)
            if (candidateCached != null && rate != null) {
                CurrencyConversionOutcome.Success(
                    CurrencyConversionResult(
                        amount = amount,
                        fromCurrency = from,
                        toCurrency = to,
                        convertedAmount = amount * rate,
                        rate = rate,
                        rateDateUtc = candidateCached.rateDateUtc,
                        isCached = true,
                        cachedAtMillis = candidateCached.fetchedAtMillis,
                        providerLabel = "${candidateCached.providerLabel} (Cached)"
                    )
                )
            } else if (hadExpiredEntry) {
                CurrencyConversionOutcome.Failed(
                    "Live exchange rates are unreachable (${e.localizedMessage ?: "network unavailable"}) and the cached rate for $from→$to has expired (older than ${config.cacheTtlMs / 60_000L} min). Refusing to display an expired rate as current."
                )
            } else {
                CurrencyConversionOutcome.Failed(
                    "Could not fetch live exchange rates (${e.localizedMessage ?: "network unavailable"}) and no cached rate is stored for $from→$to."
                )
            }
        }
    }

    internal fun parseExchangeRatesResponse(
        jsonStr: String,
        requestedBase: String,
        nowMillis: Long = System.currentTimeMillis()
    ): CachedExchangeRates {
        val obj = JSONObject(jsonStr)
        val resultTag = obj.optString("result", "success")
        if (!resultTag.equals("success", ignoreCase = true)) {
            val errType = obj.optString("error-type", "provider error")
            throw IllegalStateException("Exchange rate API error: $errType")
        }
        val base = obj.optString("base_code", requestedBase).uppercase().ifBlank { requestedBase }
        val dateUtc = obj.optString("time_last_update_utc").ifBlank {
            obj.optString("date", "Unknown date")
        }
        val ratesObj = obj.getJSONObject("rates")
        val map = mutableMapOf<String, Double>()
        val keys = ratesObj.keys()
        while (keys.hasNext()) {
            val code = keys.next().uppercase()
            val v = ratesObj.optDouble(code, Double.NaN)
            if (!v.isNaN() && !v.isInfinite() && v > 0.0) {
                map[code] = v
            }
        }
        if (map.isEmpty()) {
            throw IllegalStateException("Exchange rate provider returned no rates.")
        }
        return CachedExchangeRates(
            baseCurrency = base,
            rates = map,
            rateDateUtc = dateUtc,
            fetchedAtMillis = nowMillis
        )
    }

    private fun deriveCrossRates(baseTable: CachedExchangeRates, newBase: String): CachedExchangeRates? {
        val newBaseRate = baseTable.rates[newBase] ?: return null
        if (newBaseRate <= 0.0) return null
        val derived = baseTable.rates.mapValues { (_, v) -> v / newBaseRate }
        return baseTable.copy(baseCurrency = newBase, rates = derived)
    }

    // --- Offline Deterministic Unit Conversion Engine ---
    private data class LinearUnit(val canonical: String, val category: String, val toBaseFactor: Double)

    private val LINEAR_UNITS: Map<String, LinearUnit> = buildMap {
        // Length (base: meter)
        fun len(factor: Double, canonical: String, vararg aliases: String) {
            val u = LinearUnit(canonical, "Length", factor)
            put(canonical, u); aliases.forEach { put(it, u) }
        }
        len(0.001, "mm", "millimeter", "millimeters", "millimetre", "millimetres")
        len(0.01, "cm", "centimeter", "centimeters", "centimetre", "centimetres")
        len(1.0, "m", "meter", "meters", "metre", "metres")
        len(1000.0, "km", "kilometer", "kilometers", "kilometre", "kilometres")
        len(0.0254, "in", "inch", "inches")
        len(0.3048, "ft", "foot", "feet")
        len(0.9144, "yd", "yard", "yards", "gaz")
        len(1609.344, "mi", "mile", "miles")

        // Weight / Mass (base: kilogram)
        fun mass(factor: Double, canonical: String, vararg aliases: String) {
            val u = LinearUnit(canonical, "Weight", factor)
            put(canonical, u); aliases.forEach { put(it, u) }
        }
        mass(0.000001, "mg", "milligram", "milligrams")
        mass(0.001, "g", "gram", "grams", "gm")
        mass(1.0, "kg", "kilogram", "kilograms", "kilo", "kilos")
        mass(1000.0, "t", "ton", "tons", "tonne", "tonnes", "metric ton")
        mass(0.45359237, "lb", "lbs", "pound", "pounds")
        mass(0.028349523125, "oz", "ounce", "ounces")
        mass(40.0, "maund", "mann", "man")

        // Volume (base: liter)
        fun vol(factor: Double, canonical: String, vararg aliases: String) {
            val u = LinearUnit(canonical, "Volume", factor)
            put(canonical, u); aliases.forEach { put(it, u) }
        }
        vol(0.001, "ml", "milliliter", "milliliters", "millilitre")
        vol(1.0, "l", "liter", "liters", "litre", "litres")
        vol(3.785411784, "gal", "gallon", "gallons")
        vol(0.2365882365, "cup", "cups")

        // Area (base: sq meter, includes Pakistani marla & kanal)
        fun area(factor: Double, canonical: String, vararg aliases: String) {
            val u = LinearUnit(canonical, "Area", factor)
            put(canonical, u); aliases.forEach { put(it, u) }
        }
        area(1.0, "sqm", "m2", "sq m", "square meter", "square meters")
        area(1_000_000.0, "sqkm", "km2", "sq km", "square kilometer", "square kilometers")
        area(0.09290304, "sqft", "ft2", "sq ft", "square foot", "square feet")
        area(25.29285264, "marla", "marlas")
        area(505.8570528, "kanal", "kanals")
        area(4046.8564224, "acre", "acres")

        // Speed (base: m/s)
        fun spd(factor: Double, canonical: String, vararg aliases: String) {
            val u = LinearUnit(canonical, "Speed", factor)
            put(canonical, u); aliases.forEach { put(it, u) }
        }
        spd(1.0, "m/s", "mps")
        spd(1.0 / 3.6, "km/h", "kmh", "kph")
        spd(0.44704, "mph")

        // Data Storage (base: byte, decimal SI)
        fun data(factor: Double, canonical: String, vararg aliases: String) {
            val u = LinearUnit(canonical, "Data", factor)
            put(canonical, u); aliases.forEach { put(it, u) }
        }
        data(1.0, "b", "byte", "bytes")
        data(1000.0, "kb", "kilobyte", "kilobytes")
        data(1_000_000.0, "mb", "megabyte", "megabytes")
        data(1_000_000_000.0, "gb", "gigabyte", "gigabytes")
        data(1_000_000_000_000.0, "tb", "terabyte", "terabytes")

        // Time (base: second)
        fun time(factor: Double, canonical: String, vararg aliases: String) {
            val u = LinearUnit(canonical, "Time", factor)
            put(canonical, u); aliases.forEach { put(it, u) }
        }
        time(1.0, "sec", "s", "second", "seconds")
        time(60.0, "min", "minute", "minutes")
        time(3600.0, "hr", "h", "hour", "hours")
        time(86400.0, "day", "days")
    }

    private fun resolveTempUnit(raw: String): String? = when (raw.trim().lowercase()) {
        "c", "°c", "celsius", "centigrade" -> "°C"
        "f", "°f", "fahrenheit" -> "°F"
        "k", "kelvin" -> "K"
        else -> null
    }

    fun convertUnit(amount: Double, fromUnitRaw: String, toUnitRaw: String): Result<UnitConversionResult> {
        if (amount.isNaN() || amount.isInfinite()) {
            return Result.failure(IllegalArgumentException("Amount must be a finite number."))
        }
        val fromTemp = resolveTempUnit(fromUnitRaw)
        val toTemp = resolveTempUnit(toUnitRaw)
        if (fromTemp != null && toTemp != null) {
            val celsius = when (fromTemp) {
                "°C" -> amount
                "°F" -> (amount - 32.0) * 5.0 / 9.0
                else -> amount - 273.15
            }
            val result = when (toTemp) {
                "°C" -> celsius
                "°F" -> celsius * 9.0 / 5.0 + 32.0
                else -> celsius + 273.15
            }
            return Result.success(UnitConversionResult(amount, fromTemp, toTemp, result, "Temperature"))
        }

        val from = LINEAR_UNITS[fromUnitRaw.trim().lowercase()]
            ?: return Result.failure(IllegalArgumentException("Unsupported unit: $fromUnitRaw"))
        val to = LINEAR_UNITS[toUnitRaw.trim().lowercase()]
            ?: return Result.failure(IllegalArgumentException("Unsupported unit: $toUnitRaw"))
        if (from.category != to.category) {
            return Result.failure(IllegalArgumentException("Cannot convert ${from.category} (${from.canonical}) to ${to.category} (${to.canonical})."))
        }
        val baseVal = amount * from.toBaseFactor
        val converted = baseVal / to.toBaseFactor
        return Result.success(UnitConversionResult(amount, from.canonical, to.canonical, converted, from.category))
    }

    sealed interface ParsedConversionQuery {
        data class Currency(val amount: Double, val from: String, val to: String) : ParsedConversionQuery
        data class Unit(val amount: Double, val from: String, val to: String) : ParsedConversionQuery
    }

    /**
     * Parses natural-language currency/unit conversion queries in English, Roman Urdu, Urdu & Pashto.
     * Examples: "100 USD to PKR", "convert 50 eur into pkr", "5 km to miles", "25 c to f",
     * "100 dollar pkr mein kitne", "10 marla to sqft".
     */
    fun parseConversionQuery(prompt: String): ParsedConversionQuery? {
        val trimmed = prompt.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()

        // Avoid hijacking code conversion requests like "convert python code to kotlin"
        if (lower.contains("code") || lower.contains("kotlin") || lower.contains("python") ||
            lower.contains("java") || lower.contains("javascript") || lower.contains("html") ||
            lower.contains("pdf") || lower.contains("json") || lower.contains("xml")
        ) return null

        val regex = Regex(
            "(?:convert\\s+)?(\\d+(?:,\\d{3})*(?:\\.\\d+)?)\\s*([a-zA-Z°/\\u0600-\\u06FF]+(?:\\s+(?:meter|meters|foot|feet|rupee|rupees|dollar|dollars|ton))?)\\s+(?:to|into|in|=|mein|me|ته|په)\\s+([a-zA-Z°/\\u0600-\\u06FF]+(?:\\s+(?:meter|meters|foot|feet|rupee|rupees|dollar|dollars|ton))?)",
            RegexOption.IGNORE_CASE
        )
        val match = regex.find(trimmed)
        if (match != null) {
            val amount = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
            val rawFrom = match.groupValues[2].trim()
            val rawTo = match.groupValues[3].trim()

            val fromCurr = resolveCurrencyCode(rawFrom)
            val toCurr = resolveCurrencyCode(rawTo)
            if (fromCurr != null && toCurr != null && (fromCurr in KNOWN_CURRENCIES || toCurr in KNOWN_CURRENCIES)) {
                return ParsedConversionQuery.Currency(amount, fromCurr, toCurr)
            }
            if ((resolveTempUnit(rawFrom) != null && resolveTempUnit(rawTo) != null) ||
                (LINEAR_UNITS.containsKey(rawFrom.lowercase()) && LINEAR_UNITS.containsKey(rawTo.lowercase()))
            ) {
                return ParsedConversionQuery.Unit(amount, rawFrom, rawTo)
            }
        }

        // Urdu & Pashto postposition word order: "100 dollar pkr mein kitne", "50 euro pkr me", "100 ڈالر په افغانیو کې", "100 usd pkr ته"
        val postpositionRegex = Regex(
            "(\\d+(?:,\\d{3})*(?:\\.\\d+)?)\\s*([a-zA-Z°/\\u0600-\\u06FF]+)\\s+(?:په\\s+)?([a-zA-Z°/\\u0600-\\u06FF]+)\\s+(?:mein|me|mai|ma|میں|ته|کې|کی)(?:\\s+(?:kitne|kitna|kitni|ktne|کتنے|څومره))?",
            RegexOption.IGNORE_CASE
        )
        val postMatch = postpositionRegex.find(trimmed)
        if (postMatch != null) {
            val amount = postMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
            val rawFrom = postMatch.groupValues[2].trim()
            val rawTo = postMatch.groupValues[3].trim()
            val fromCurr = resolveCurrencyCode(rawFrom)
            val toCurr = resolveCurrencyCode(rawTo)
            if (fromCurr != null && toCurr != null && (fromCurr in KNOWN_CURRENCIES || toCurr in KNOWN_CURRENCIES)) {
                return ParsedConversionQuery.Currency(amount, fromCurr, toCurr)
            }
            if ((resolveTempUnit(rawFrom) != null && resolveTempUnit(rawTo) != null) ||
                (LINEAR_UNITS.containsKey(rawFrom.lowercase()) && LINEAR_UNITS.containsKey(rawTo.lowercase()))
            ) {
                return ParsedConversionQuery.Unit(amount, rawFrom, rawTo)
            }
        }

        // Common bare rate question: "usd to pkr", "dollar rate in pakistan", "pound rate pkr"
        val pairRegex = Regex("\\b([a-zA-Z]{3})\\s+(?:to|in|vs|rate\\s+in)\\s+([a-zA-Z]{3})\\b", RegexOption.IGNORE_CASE)
        pairRegex.find(lower)?.let { m ->
            val from = resolveCurrencyCode(m.groupValues[1])
            val to = resolveCurrencyCode(m.groupValues[2])
            if (from != null && to != null && from in KNOWN_CURRENCIES && to in KNOWN_CURRENCIES) {
                return ParsedConversionQuery.Currency(1.0, from, to)
            }
        }
        if (lower.contains("dollar rate") || lower.contains("usd rate") || lower.contains("ڈالر ریٹ")) {
            return ParsedConversionQuery.Currency(1.0, "USD", "PKR")
        }
        if (lower.contains("euro rate") || lower.contains("eur rate")) {
            return ParsedConversionQuery.Currency(1.0, "EUR", "PKR")
        }
        if (lower.contains("pound rate") || lower.contains("gbp rate")) {
            return ParsedConversionQuery.Currency(1.0, "GBP", "PKR")
        }
        return null
    }

    fun formatNumber(value: Double): String {
        val symbols = DecimalFormatSymbols(Locale.US)
        val pattern = if (kotlin.math.abs(value) >= 100.0) "#,##0.00" else "#,##0.####"
        return DecimalFormat(pattern, symbols).format(value)
    }

    fun formatCurrencyReply(outcome: CurrencyConversionOutcome): String = when (outcome) {
        is CurrencyConversionOutcome.Success -> {
            val r = outcome.result
            val statusBadge = if (r.isCached) "**CACHED RATE** (live API unavailable)" else "**LIVE RATE**"
            buildString {
                append("### Currency Conversion\n")
                append("**${formatNumber(r.amount)} ${r.fromCurrency} = ${formatNumber(r.convertedAmount)} ${r.toCurrency}**\n\n")
                append("- **Rate:** 1 ${r.fromCurrency} = ${formatNumber(r.rate)} ${r.toCurrency}\n")
                append("- **Status:** $statusBadge\n")
                append("- **Rate Date (UTC):** ${r.rateDateUtc}\n")
                append("- **Source:** ${r.providerLabel}")
            }
        }
        is CurrencyConversionOutcome.Failed ->
            "Could not complete currency conversion: ${outcome.reason}"
    }

    fun formatUnitReply(result: Result<UnitConversionResult>): String = result.fold(
        onSuccess = { u ->
            "### Unit Conversion (${u.category})\n" +
                "**${formatNumber(u.amount)} ${u.fromUnit} = ${formatNumber(u.convertedAmount)} ${u.toUnit}**\n\n" +
                "- Calculated offline using exact standard conversion factors."
        },
        onFailure = { e -> "Could not convert units: ${e.localizedMessage ?: "Unsupported units."}" }
    )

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
                throw IllegalStateException("Currency API HTTP $code")
            }
            body
        } finally {
            conn.disconnect()
        }
    }
}
