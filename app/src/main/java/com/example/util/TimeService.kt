package com.example.util

import com.example.model.SupportedLanguages
import java.text.SimpleDateFormat
import java.util.*

object TimeService {

    data class ResolvedCityTime(
        val city: String,
        val time12h: String,
        val time24h: String,
        val dateString: String,
        val timeZoneName: String,
        val timeZoneOffset: String
    )

    private val PAKISTAN_CITIES = setOf(
        "haripur", "islamabad", "rawalpindi", "peshawar", "lahore", "karachi",
        "abbottabad", "mardan", "swat", "quetta", "multan", "faisalabad",
        "gujranwala", "sialkot", "hyderabad", "mansehra", "pakistan"
    )

    fun resolveTimeForPrompt(prompt: String): ResolvedCityTime? {
        val lower = prompt.lowercase()
        val detectedCity = findCityInText(lower) ?: return null

        val tz = getTimeZoneForCity(detectedCity)
        val now = Date()

        val format12 = SimpleDateFormat("hh:mm:ss a", Locale.ENGLISH).apply { timeZone = tz }
        val format24 = SimpleDateFormat("HH:mm:ss", Locale.ENGLISH).apply { timeZone = tz }
        val formatDate = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.ENGLISH).apply { timeZone = tz }

        val offsetHours = tz.getOffset(now.time) / (1000 * 60 * 60)
        val offsetSign = if (offsetHours >= 0) "+$offsetHours" else "$offsetHours"

        val tzName = when {
            tz.id == "Asia/Karachi" -> "Pakistan Standard Time (PKT, UTC+5)"
            tz.id == "Asia/Dubai" -> "Gulf Standard Time (GST, UTC+4)"
            tz.id == "Asia/Riyadh" -> "Arabia Standard Time (AST, UTC+3)"
            tz.id == "Europe/London" -> "Greenwich Mean Time (GMT, UTC+0)"
            tz.id == "America/New_York" -> "Eastern Time (ET, UTC-5)"
            else -> tz.displayName
        }

        return ResolvedCityTime(
            city = detectedCity.replaceFirstChar { it.uppercase() },
            time12h = format12.format(now),
            time24h = format24.format(now),
            dateString = formatDate.format(now),
            timeZoneName = tzName,
            timeZoneOffset = "UTC$offsetSign"
        )
    }

    fun getPakistanTimeSummary(): String {
        val now = Date()
        val pktZone = TimeZone.getTimeZone("Asia/Karachi")

        val format12 = SimpleDateFormat("hh:mm a", Locale.ENGLISH).apply { timeZone = pktZone }
        val format24 = SimpleDateFormat("HH:mm", Locale.ENGLISH).apply { timeZone = pktZone }
        val formatDate = SimpleDateFormat("EEEE, MMMM dd, yyyy", Locale.ENGLISH).apply { timeZone = pktZone }

        return "Pakistan Time (PKT, UTC+5): ${format12.format(now)} (${format24.format(now)} hrs) • ${formatDate.format(now)}"
    }

    private fun findCityInText(text: String): String? {
        // Direct match against known cities
        if (text.contains("haripur")) return "Haripur"
        if (text.contains("abbottabad")) return "Abbottabad"
        if (text.contains("islamabad")) return "Islamabad"
        if (text.contains("peshawar")) return "Peshawar"
        if (text.contains("lahore")) return "Lahore"
        if (text.contains("karachi")) return "Karachi"
        if (text.contains("rawalpindi")) return "Rawalpindi"
        if (text.contains("mardan")) return "Mardan"
        if (text.contains("swat")) return "Swat"
        if (text.contains("quetta")) return "Quetta"
        if (text.contains("pakistan")) return "Pakistan"
        if (text.contains("dubai")) return "Dubai"
        if (text.contains("riyadh") || text.contains("saudi")) return "Riyadh"
        if (text.contains("london")) return "London"
        if (text.contains("new york")) return "New York"

        // Regex pattern: "time in <city>" or "time of <city>"
        val regex = Regex("(?:time|waqt|time kya hai)\\s+(?:in|of|at|for|ka|ki)?\\s*([a-zA-Z]+)", RegexOption.IGNORE_CASE)
        val match = regex.find(text)
        if (match != null) {
            val candidate = match.groupValues[1].lowercase().trim()
            if (candidate !in setOf("now", "today", "hai", "kya", "batao", "bataiye", "please")) {
                return candidate
            }
        }
        return null
    }

    private fun getTimeZoneForCity(city: String): TimeZone {
        val c = city.lowercase()
        return when {
            PAKISTAN_CITIES.contains(c) -> TimeZone.getTimeZone("Asia/Karachi")
            c.contains("dubai") || c.contains("uae") -> TimeZone.getTimeZone("Asia/Dubai")
            c.contains("riyadh") || c.contains("saudi") || c.contains("makkah") || c.contains("medina") -> TimeZone.getTimeZone("Asia/Riyadh")
            c.contains("london") || c.contains("uk") -> TimeZone.getTimeZone("Europe/London")
            c.contains("new york") || c.contains("nyc") -> TimeZone.getTimeZone("America/New_York")
            c.contains("california") || c.contains("los angeles") -> TimeZone.getTimeZone("America/Los_Angeles")
            c.contains("tokyo") || c.contains("japan") -> TimeZone.getTimeZone("Asia/Tokyo")
            else -> TimeZone.getTimeZone("Asia/Karachi") // Default to PKT for regional context
        }
    }

    private val DIRECT_TIME_DATE_EXCLUSIONS = listOf(
        "time complexity", "time management", "manage time", "prayer time", "namaz",
        "fajr", "zuhr", "dhuhr", "asr", "maghrib", "isha", "hijri", "qibla",
        "convert ", "difference between", "explain", "why ", "how do time zones",
        "history of", "write ", "story", "poem", "code", "algorithm", "schedule a",
        "remind me", "reminder", "alarm"
    )

    private val DIRECT_TIME_DATE_TRIGGERS = listOf(
        "what time", "current time", "time now", "what's the time", "whats the time", "tell me the time",
        "what is today's date", "what is the date", "what date", "today's date", "todays date",
        "what day is it", "what day is today", "current date",
        "waqt kya", "kya waqt", "time kya", "time batao", "baje hain", "kitne baje",
        "aaj kya tarikh", "aaj ki tarikh", "aaj tarikh", "date kya",
        "وقت کیا", "آج کیا تاریخ", "کتنے بجے",
        "اوس څو بجې", "څو بجې دي", "نن څه نېټه", "نن تاریخ",
        "os tso baje", "tso baje", "nan sa neta"
    )

    fun isSimpleTimeOrDateQuery(prompt: String): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isBlank() || trimmed.length > 100) return false
        val lower = trimmed.lowercase()
        if (DIRECT_TIME_DATE_EXCLUSIONS.any { lower.contains(it) }) return false
        if (lower in setOf("time", "date", "today date", "current time", "current date", "waqt", "tarikh")) {
            return true
        }
        if (DIRECT_TIME_DATE_TRIGGERS.any { lower.contains(it) }) return true
        // Explicit "<city> time" pattern (e.g. "Haripur time", "London time")
        return resolveTimeForPrompt(trimmed) != null &&
            (lower.contains("time") || lower.contains("date") || lower.contains("waqt") || lower.contains("tarikh"))
    }

    fun buildDirectTimeDateReply(prompt: String, nowMillis: Long = System.currentTimeMillis()): String? {
        if (!isSimpleTimeOrDateQuery(prompt)) return null

        val lang = SupportedLanguages.detectLanguageProfile(prompt)
        val cityResolved = resolveTimeForPrompt(prompt)
        val now = Date(nowMillis)
        val localTz = TimeZone.getDefault()
        val time12 = SimpleDateFormat("hh:mm:ss a", Locale.ENGLISH).apply { timeZone = localTz }.format(now)
        val time24 = SimpleDateFormat("HH:mm:ss", Locale.ENGLISH).apply { timeZone = localTz }.format(now)
        val dateStr = SimpleDateFormat("EEEE, MMMM dd, yyyy", Locale.ENGLISH).apply { timeZone = localTz }.format(now)
        val pktSummary = getPakistanTimeSummary()

        return buildString {
            when {
                lang.languageId == "ur" -> {
                    append("### موجودہ وقت اور تاریخ\n")
                    if (cityResolved != null) {
                        append("- **شہر:** ${cityResolved.city}\n")
                        append("- **وقت:** ${cityResolved.time12h} (${cityResolved.time24h})\n")
                        append("- **تاریخ:** ${cityResolved.dateString}\n")
                        append("- **ٹائم زون:** ${cityResolved.timeZoneName}\n")
                    } else {
                        append("- **مقامی وقت:** $time12 ($time24)\n")
                        append("- **تاریخ:** $dateStr\n")
                        append("- **$pktSummary**\n")
                    }
                }
                lang.languageId == "ps" && !lang.isRomanized -> {
                    append("### اوسنی وخت او نېټه\n")
                    if (cityResolved != null) {
                        append("- **ښار:** ${cityResolved.city}\n")
                        append("- **وخت:** ${cityResolved.time12h} (${cityResolved.time24h})\n")
                        append("- **نېټه:** ${cityResolved.dateString}\n")
                        append("- **وخت سیمه:** ${cityResolved.timeZoneName}\n")
                    } else {
                        append("- **محلي وخت:** $time12 ($time24)\n")
                        append("- **نېټه:** $dateStr\n")
                        append("- **$pktSummary**\n")
                    }
                }
                lang.languageId == "ur-roman" || lang.languageId == "ur-en" -> {
                    append("### Abhi ka Waqt aur Tarikh\n")
                    if (cityResolved != null) {
                        append("- **Shehar:** ${cityResolved.city}\n")
                        append("- **Waqt:** ${cityResolved.time12h} (${cityResolved.time24h})\n")
                        append("- **Tarikh:** ${cityResolved.dateString}\n")
                        append("- **Time Zone:** ${cityResolved.timeZoneName}\n")
                    } else {
                        append("- **Local Waqt:** $time12 ($time24)\n")
                        append("- **Tarikh:** $dateStr\n")
                        append("- **$pktSummary**\n")
                    }
                }
                lang.languageId == "ps" && lang.isRomanized -> {
                    append("### Osany Wakht aw Neta\n")
                    if (cityResolved != null) {
                        append("- **Khaar:** ${cityResolved.city}\n")
                        append("- **Wakht:** ${cityResolved.time12h} (${cityResolved.time24h})\n")
                        append("- **Neta:** ${cityResolved.dateString}\n")
                        append("- **Time Zone:** ${cityResolved.timeZoneName}\n")
                    } else {
                        append("- **Local Wakht:** $time12 ($time24)\n")
                        append("- **Neta:** $dateStr\n")
                        append("- **$pktSummary**\n")
                    }
                }
                else -> {
                    append("### Current Time & Date\n")
                    if (cityResolved != null) {
                        append("- **City:** ${cityResolved.city}\n")
                        append("- **Time:** ${cityResolved.time12h} (${cityResolved.time24h})\n")
                        append("- **Date:** ${cityResolved.dateString}\n")
                        append("- **Time Zone:** ${cityResolved.timeZoneName}\n")
                    } else {
                        append("- **Device Time:** $time12 ($time24)\n")
                        append("- **Date:** $dateStr\n")
                        append("- **$pktSummary**\n")
                    }
                }
            }
            append("\n**Source:** On-device Clock & IANA Time Zones (Zero AI call)")
        }
    }
}
