package com.example.util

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
}
