package com.example.model

enum class VisibilityLevel {
    PUBLIC,
    PRIVATE,
    ADMIN_ONLY
}

object CreatorKnowledgeCategories {
    val ALL = listOf(
        "Biography",
        "Personal History",
        "Education",
        "Projects",
        "Achievements",
        "FAQs",
        "Notes & Documents"
    )
}

object CreatorMediaCategories {
    val ALL = listOf(
        "Profile",
        "Projects",
        "Certificates",
        "Workspace",
        "Gallery",
        "General"
    )
}

data class AdminKnowledgeRecord(
    val id: String = java.util.UUID.randomUUID().toString().replace("-", "_"),
    val title: String,
    val content: String,
    val visibility: VisibilityLevel = VisibilityLevel.PUBLIC,
    val category: String = "Biography",
    val tags: List<String> = emptyList(),
    val eventDate: String = "",
    val linkedMediaIds: List<String> = emptyList(),
    val documentName: String? = null,
    val documentText: String? = null,
    val authorUid: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class AdminMediaRecord(
    val id: String = java.util.UUID.randomUUID().toString().replace("-", "_"),
    val title: String,
    val url: String,
    val storagePath: String = "",
    val mimeType: String = "image/jpeg",
    val caption: String = "",
    val category: String = "General",
    val visibility: VisibilityLevel = VisibilityLevel.PUBLIC,
    val linkedKnowledgeIds: List<String> = emptyList(),
    val authorUid: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class AdminAccountState(
    val adminUid: String = "",
    val adminEmail: String = "",
    val isAdmin: Boolean = false,
    val passwordHash: String = "",
    val passwordSalt: String = "",
    val hashAlgorithm: String = "PBKDF2WithHmacSHA256",
    val mustChangeInitialPin: Boolean = true,
    val sessionTimeoutMinutes: Int = 15,
    val updatedAtMs: Long = 0L,
    val verifiedOwnerUid: String = "",
    val ownerLocked: Boolean = false
)

data class AdminActivityEntry(
    val id: String,
    val action: String,
    val details: String,
    val timestampMs: Long
)

data class AdminUserSummary(
    val userId: String,
    val displayName: String,
    val email: String,
    val updatedAtMs: Long
)

data class AdminDashboardStats(
    val totalUsers: Int = 0,
    val activeUsers: Int = 0,
    val totalPublicKnowledge: Int = 0,
    val totalPrivateKnowledge: Int = 0,
    val totalAdminOnlyKnowledge: Int = 0,
    val totalPublicMedia: Int = 0,
    val totalRestrictedMedia: Int = 0,
    val totalMedia: Int = 0,
    val securityStatus: String = "Verifying backend role..."
)
