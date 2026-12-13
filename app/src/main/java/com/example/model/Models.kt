package com.example.model

data class UserProfile(
    val id: String = "local_user_1",
    val email: String = "user@alphaai.local",
    val displayName: String = "Alpha User",
    val photoUrl: String? = null,
    val isAuthenticated: Boolean = false,
    val accountStatus: String = "Authenticated (Phase 3 Voice & Multilingual)"
)

data class AppSettings(
    val language: String = "English (US)",
    val speechLanguageCode: String = "en-US",
    val alwaysShowTranslation: Boolean = false,
    val dataSaving: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val memoryEnabled: Boolean = true
)
