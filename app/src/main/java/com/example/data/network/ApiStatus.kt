package com.example.data.network

/**
 * Honest execution status shared across Phase 7A external internet services.
 */
enum class ExternalApiStatus(val label: String) {
    SUCCESS("Success"),
    CACHED("Cached"),
    UNCONFIGURED("Unconfigured"),
    QUOTA_EXCEEDED("QuotaExceeded"),
    FAILED("Failed")
}
