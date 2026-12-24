package com.example.model

data class UserProfile(
    val id: String = "local_user_1",
    val email: String = "user@alphaai.local",
    val displayName: String = "Alpha User",
    val preferredName: String = "Friend",
    val photoUrl: String? = null,
    val isAuthenticated: Boolean = false,
    val accountStatus: String = "Personalized Active Profile"
)

data class AppSettings(
    val language: String = SupportedLanguages.AUTO_OPTION,
    val speechLanguageCode: String = "auto",
    val autoDetectLanguage: Boolean = true,
    val preferredLanguage: String = SupportedLanguages.AUTO_OPTION,
    val secondaryTranslationLanguage: String = SupportedLanguages.OPTIONAL_NONE,
    val alwaysShowTranslation: Boolean = false,
    val dataSaving: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val memoryEnabled: Boolean = true,
    val preferredName: String = "",
    val defaultWeatherCity: String = "Islamabad",
    val preferredPersonalityId: String = SmartPersonality.AUTO.id,
    val pollinationsImageGenerationEnabled: Boolean = false
) {
    fun resolvedPreferredPersonality(): SmartPersonality = SmartPersonality.fromId(preferredPersonalityId)
}

data class MemoryRecord(
    val id: String,
    val userId: String,
    val key: String,
    val category: String, // preferred_name, preference, project, learning, personal
    val content: String,
    val isDeleted: Boolean = false,
    val deletedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class CreatorInfo(
    val name: String = "Habibullah",
    val role: String = "Creator and developer of Alpha AI",
    val country: String = "Pakistan",
    val background: String = "Pashtun",
    val age: Int = 17,
    val education: String = "Grade 10",
    val subject: String = "Computer Science",
    val bio: String = "Habibullah is a 17-year-old Pashtun developer from Pakistan studying Computer Science in Grade 10. He designed and built the Alpha AI project."
)

data class WeatherInfo(
    val cityName: String,
    val temperatureC: Double,
    val windSpeed: Double,
    val weatherCode: Int,
    val conditionDescription: String,
    val timestamp: Long = System.currentTimeMillis(),
    val humidityPercent: Int? = null,
    val apparentTempC: Double? = null,
    val country: String? = null,
    val adminArea: String? = null,
    val observedTime: String? = null,
    val isCached: Boolean = false,
    val fetchedAtMillis: Long = timestamp
)

data class PendingAttachment(
    val uriString: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isImage: Boolean,
    val isVideo: Boolean = false,
    val durationMs: Long? = null
)


