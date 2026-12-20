package com.example.util

import java.net.URI

data class ScannedLinkEvaluation(
    val rawValue: String,
    val isUrl: Boolean,
    val isSafeExternalLink: Boolean,
    val host: String?,
    val warningMessage: String?
)

object QrLinkSafetyHelper {
    private val ALLOWED_SCHEMES = setOf("http", "https")
    private val DANGEROUS_SCHEMES = setOf("javascript", "file", "content", "intent", "data", "vbscript")

    fun evaluate(rawText: String): ScannedLinkEvaluation {
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) {
            return ScannedLinkEvaluation(
                rawValue = "",
                isUrl = false,
                isSafeExternalLink = false,
                host = null,
                warningMessage = "Empty scan result."
            )
        }

        val schemeMatch = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):").find(trimmed)
        val scheme = schemeMatch?.groupValues?.getOrNull(1)?.lowercase()
        val hasAuthority = trimmed.contains("://")
        val isKnownNonHttpUriScheme = scheme in setOf("mailto", "tel", "sms", "geo", "market")

        if (scheme == null || (scheme !in DANGEROUS_SCHEMES && !hasAuthority && !isKnownNonHttpUriScheme)) {
            return ScannedLinkEvaluation(
                rawValue = trimmed,
                isUrl = false,
                isSafeExternalLink = false,
                host = null,
                warningMessage = null
            )
        }

        if (scheme in DANGEROUS_SCHEMES) {
            return ScannedLinkEvaluation(
                rawValue = trimmed,
                isUrl = true,
                isSafeExternalLink = false,
                host = null,
                warningMessage = "Blocked potentially unsafe '$scheme:' link. You can inspect the text below, but it will not be opened automatically."
            )
        }

        if (scheme !in ALLOWED_SCHEMES) {
            return ScannedLinkEvaluation(
                rawValue = trimmed,
                isUrl = true,
                isSafeExternalLink = false,
                host = null,
                warningMessage = "Unsupported link scheme '$scheme:'. Only http:// and https:// links can be opened after confirmation."
            )
        }

        return try {
            val uri = URI(trimmed)
            val host = uri.host?.takeIf { it.isNotBlank() }
            if (host == null) {
                ScannedLinkEvaluation(
                    rawValue = trimmed,
                    isUrl = true,
                    isSafeExternalLink = false,
                    host = null,
                    warningMessage = "Malformed web link (missing host)."
                )
            } else {
                val warnings = mutableListOf<String>()
                val hasUserInfo = !uri.rawUserInfo.isNullOrEmpty()
                if (hasUserInfo) {
                    warnings.add(
                        "Warning: this link includes embedded credentials/userinfo before '@'. Actual destination host is '$host'."
                    )
                }
                if (scheme == "http") {
                    warnings.add(
                        "This link uses unencrypted HTTP (not HTTPS). Confirm carefully before opening."
                    )
                }
                ScannedLinkEvaluation(
                    rawValue = trimmed,
                    isUrl = true,
                    isSafeExternalLink = true,
                    host = host,
                    warningMessage = warnings.takeIf { it.isNotEmpty() }?.joinToString(" ")
                )
            }
        } catch (_: Exception) {
            ScannedLinkEvaluation(
                rawValue = trimmed,
                isUrl = true,
                isSafeExternalLink = false,
                host = null,
                warningMessage = "Malformed URL format."
            )
        }
    }

    fun formatBarcodeName(formatCode: Int): String = when (formatCode) {
        256 -> "QR Code"
        1 -> "Code 128"
        2 -> "Code 39"
        4 -> "Code 93"
        8 -> "Codabar"
        16 -> "Data Matrix"
        32 -> "EAN-13"
        64 -> "EAN-8"
        128 -> "ITF"
        512 -> "UPC-A"
        1024 -> "UPC-E"
        2048 -> "PDF417"
        4096 -> "Aztec"
        else -> "Barcode"
    }

    fun isQrScannerPrompt(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return lower.contains("scan qr") ||
            lower.contains("qr scanner") ||
            lower.contains("qr code scanner") ||
            lower.contains("barcode scanner") ||
            lower.contains("scan barcode") ||
            lower.contains("open scanner") ||
            lower.contains("کیو آر اسکین") ||
            lower.contains("بارکوڈ اسکین") ||
            lower.contains("qr scan karo")
    }
}
