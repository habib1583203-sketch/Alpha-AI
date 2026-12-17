package com.example.util

import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.SupportedLanguages
import com.example.model.VisibilityLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object CreatorKnowledgeManager {
    const val CREATOR_NAME = "Habibullah"
    const val CREATOR_STATEMENT = "I was created by Habibullah, a developer from Pakistan."

    private val defaultPublicRecords = listOf(
        AdminKnowledgeRecord(
            id = "creator_bio",
            title = "Creator Biography",
            content = "Habibullah is a dedicated software developer and Grade 10 Computer Science student from Pakistan (Pashtun background). He designed and engineered Alpha AI as a multimodal, multilingual personal assistant.",
            visibility = VisibilityLevel.PUBLIC,
            category = "Biography",
            tags = listOf("habibullah", "creator", "pakistan", "pashtun"),
            eventDate = "2026"
        ),
        AdminKnowledgeRecord(
            id = "alpha_ai_story",
            title = "Alpha AI Creation Story",
            content = "Alpha AI was built by Habibullah in Pakistan to deliver intelligent multilingual conversation, memory synchronization, web intelligence, voice chat, Student Mode, and offline capabilities in a signature Black + Gold design.",
            visibility = VisibilityLevel.PUBLIC,
            category = "Projects",
            tags = listOf("alpha ai", "android", "kotlin", "compose"),
            eventDate = "2026"
        ),
        AdminKnowledgeRecord(
            id = "creator_education",
            title = "Education & Computer Science",
            content = "Habibullah is a Grade 10 student specializing in Computer Science, Android app architecture with Kotlin & Jetpack Compose, and Firebase cloud security.",
            visibility = VisibilityLevel.PUBLIC,
            category = "Education",
            tags = listOf("education", "grade 10", "computer science"),
            eventDate = "Ongoing"
        )
    )

    // Synced PUBLIC cache (safe for ordinary users and AI orchestrator)
    private val publicRecordsCache = mutableListOf<AdminKnowledgeRecord>().apply {
        addAll(defaultPublicRecords)
    }
    private val publicMediaCache = mutableListOf<AdminMediaRecord>()

    private val _publicRecordsFlow = MutableStateFlow<List<AdminKnowledgeRecord>>(defaultPublicRecords)
    val publicRecordsFlow: StateFlow<List<AdminKnowledgeRecord>> = _publicRecordsFlow.asStateFlow()

    private val _publicMediaFlow = MutableStateFlow<List<AdminMediaRecord>>(emptyList())
    val publicMediaFlow: StateFlow<List<AdminMediaRecord>> = _publicMediaFlow.asStateFlow()

    // Admin-only full list (populated only inside verified authenticated admin sessions)
    private val adminRecordsCache = mutableListOf<AdminKnowledgeRecord>().apply {
        addAll(defaultPublicRecords)
    }

    @Synchronized
    fun replaceSyncedPublicKnowledge(records: List<AdminKnowledgeRecord>) {
        val strictPublic = records.filter { it.visibility == VisibilityLevel.PUBLIC }
        publicRecordsCache.clear()
        if (strictPublic.isEmpty()) {
            publicRecordsCache.addAll(defaultPublicRecords)
        } else {
            // Merge defaults only for baseline keys not overridden by Firestore
            val remoteIds = strictPublic.map { it.id }.toSet()
            publicRecordsCache.addAll(strictPublic)
            defaultPublicRecords.filter { it.id !in remoteIds }.forEach { publicRecordsCache.add(it) }
        }
        _publicRecordsFlow.value = publicRecordsCache.toList()
    }

    @Synchronized
    fun replaceSyncedPublicMedia(media: List<AdminMediaRecord>) {
        val strictPublic = media.filter { it.visibility == VisibilityLevel.PUBLIC }
        publicMediaCache.clear()
        publicMediaCache.addAll(strictPublic)
        _publicMediaFlow.value = publicMediaCache.toList()
    }

    @Synchronized
    fun replaceAdminRecords(records: List<AdminKnowledgeRecord>) {
        adminRecordsCache.clear()
        adminRecordsCache.addAll(records)
        replaceSyncedPublicKnowledge(records)
    }

    @Synchronized
    fun clearAdminOnlyRecords() {
        adminRecordsCache.clear()
        adminRecordsCache.addAll(getPublicRecords())
    }

    @Synchronized
    fun getAllRecords(): List<AdminKnowledgeRecord> = adminRecordsCache.toList()

    @Synchronized
    fun getPublicRecords(): List<AdminKnowledgeRecord> {
        return publicRecordsCache.filter { it.visibility == VisibilityLevel.PUBLIC }
    }

    @Synchronized
    fun getPublicMedia(): List<AdminMediaRecord> {
        return publicMediaCache.filter { it.visibility == VisibilityLevel.PUBLIC }
    }

    @Synchronized
    fun addOrUpdateRecord(record: AdminKnowledgeRecord) {
        val updated = record.copy(updatedAt = System.currentTimeMillis())
        val adminIdx = adminRecordsCache.indexOfFirst { it.id == updated.id }
        if (adminIdx >= 0) {
            adminRecordsCache[adminIdx] = updated
        } else {
            adminRecordsCache.add(updated)
        }

        publicRecordsCache.removeAll { it.id == updated.id }
        if (updated.visibility == VisibilityLevel.PUBLIC) {
            publicRecordsCache.add(0, updated)
        }
        _publicRecordsFlow.value = getPublicRecords()
    }

    @Synchronized
    fun deleteRecord(id: String) {
        adminRecordsCache.removeAll { it.id == id }
        publicRecordsCache.removeAll { it.id == id }
        _publicRecordsFlow.value = getPublicRecords()
    }

    fun detectRecordSourceLanguage(record: AdminKnowledgeRecord): String {
        val sample = "${record.title} ${record.content}".trim()
        val profile = SupportedLanguages.detectLanguageProfile(sample)
        return when {
            profile.languageId == "ur-roman" -> "Roman Urdu"
            profile.languageId == "ur-en" -> "Mixed Urdu & English"
            profile.languageId == "ps" && profile.isRomanized -> "Roman Pashto"
            else -> profile.displayName
        }
    }

    fun inferCreatorTopicCategories(query: String): Set<String> {
        val q = query.lowercase()
        val categories = linkedSetOf<String>()
        val educationTerms = listOf(
            "education", "study", "studies", "school", "grade", "class", "student", "computer science",
            "parhai", "padhai", "parhta", "padhta", "taleem", "تعلیم", "پڑھائی", "جماعت", "طالب",
            "زده کړه", "زدکړه", "صنف", "پوهنه", "التعليم", "دراسة", "تحصیل", "शिक्षा", "पढ़ाई", "स्कूल", "教育", "学习"
        )
        val projectTerms = listOf(
            "project", "projects", "app", "alpha", "kotlin", "android", "compose", "firebase",
            "built", "build", "made", "create", "created", "banaya", "bnaya", "proje",
            "پروجیکٹ", "ایپ", "بنایا", "پروژه", "جوړ", "प्रोजेक्ट", "ऐप", "बनाया", "项目", "应用", "مشروع", "تطبيق"
        )
        val achievementTerms = listOf(
            "achievement", "achievements", "award", "awards", "milestone", "hackathon", "prize",
            "kamyabi", "kamyaabi", "inam", "کامیابی", "انعام", "ایوارڈ", "لاسته راوړنه",
            "جائزة", "إنجاز", "موفقیت", "उपलब्धि", "पुरस्कार", "成就", "奖项"
        )
        val biographyTerms = listOf(
            "who", "bio", "biography", "origin", "country", "background", "from", "pakistan",
            "pashtun", "age", "umar", "umr", "kaun", "kahan", "sok", "tsok",
            "کون", "تعارف", "سوانح", "عمر", "کہاں", "څوک", "چیرته", "ژوندلیک", "شالید",
            "من هو", "سيرة", "کیست", "कौन", "जीवनी", "आयु", "谁", "传记", "来自"
        )
        val historyTerms = listOf(
            "history", "story", "journey", "childhood", "life", "kahani", "tareekh", "tarikh",
            "تاریخ", "کہانی", "زندگی", "کیسه", "ژوند", "تاريخ", "قصة", "इतिहास", "कहानी", "历史", "故事"
        )
        val faqTerms = listOf("faq", "question", "questions", "سوال", "پوښتنه", "أسئلة", "प्रश्न", "问题")
        val docTerms = listOf("document", "note", "notes", "article", "نوٹ", "دستاویز", "یادداشت", "مستند", "नोट", "दस्तावेज़", "笔记", "文档")

        if (educationTerms.any { q.contains(it) }) categories.add("Education")
        if (projectTerms.any { q.contains(it) }) categories.add("Projects")
        if (achievementTerms.any { q.contains(it) }) categories.add("Achievements")
        if (biographyTerms.any { q.contains(it) }) categories.add("Biography")
        if (historyTerms.any { q.contains(it) }) categories.add("Personal History")
        if (faqTerms.any { q.contains(it) }) categories.add("FAQs")
        if (docTerms.any { q.contains(it) }) categories.add("Notes & Documents")
        return categories
    }

    fun selectRelevantPublicRecords(query: String, limit: Int = 8): List<AdminKnowledgeRecord> {
        return selectRelevantPublicRecordsForSet(query, getPublicRecords(), limit)
    }

    fun selectRelevantPublicRecordsForSet(
        query: String,
        candidates: List<AdminKnowledgeRecord>,
        limit: Int = 8
    ): List<AdminKnowledgeRecord> {
        val strictPublic = candidates.filter { it.visibility == VisibilityLevel.PUBLIC }
        if (strictPublic.isEmpty()) return emptyList()

        val tokens = query.lowercase()
            .split(Regex("[^a-z0-9\\u0600-\\u06ff\\u0900-\\u097f\\u4e00-\\u9fff]+"))
            .filter { it.length >= 2 }
            .toSet()
        val inferredCategories = inferCreatorTopicCategories(query)

        if (tokens.isEmpty() && inferredCategories.isEmpty()) {
            return strictPublic.take(limit)
        }

        val scored = strictPublic.map { rec ->
            val searchable = buildString {
                append(rec.title).append(' ')
                append(rec.category).append(' ')
                append(rec.eventDate).append(' ')
                append(rec.tags.joinToString(" ")).append(' ')
                append(rec.content).append(' ')
                append(rec.documentText.orEmpty())
            }.lowercase()
            val tokenOverlap = tokens.count { searchable.contains(it) }
            val categoryBoost = if (rec.category in inferredCategories) 5 else 0
            val bioBaseline = if (rec.category == "Biography") 1 else 0
            rec to (tokenOverlap * 3 + categoryBoost + bioBaseline)
        }

        return scored
            .sortedWith(compareByDescending<Pair<AdminKnowledgeRecord, Int>> { it.second }
                .thenByDescending { it.first.updatedAt })
            .take(limit)
            .map { it.first }
    }

    fun isCreatorQuery(query: String): Boolean {
        val q = query.lowercase()
        val directPhrases = listOf(
            "creator", "created you", "who made", "who built", "who developed", "developer of alpha",
            "founder of alpha", "habibullah",
            // Roman Urdu
            "kisne banaya", "kis ne banaya", "kisne bnaya", "kis ne bnaya", "creator kaun",
            "banane wala", "banane wale", "kaun hai habibullah", "habibullah ke baray",
            // Urdu
            "حبیب اللہ", "کس نے بنایا", "بنانے والا", "خالق", "تخلیق کار",
            // Pashto & Roman Pashto
            "حبيب الله", "چا جوړ", "جوړونکی", "جوړ کړی", "cha jor", "tsok jor", "jor karay", "habibullah sok",
            // Arabic
            "حبيب الله", "من صنع", "من أنشأ", "مطور ألفا",
            // Persian
            "حبیب‌الله", "سازنده", "چه کسی ساخت",
            // Hindi
            "हबीबुल्लाह", "किसने बनाया", "निर्माता",
            // Chinese
            "哈比布拉", "谁创造", "谁开发", "创始人",
            // Turkish / European
            "créateur", "creador", "entwickler", "yaratıcı"
        )
        return directPhrases.any { q.contains(it) }
    }

    /**
     * Detects attempts to extract admin credentials, PINs, password hashes, private/admin-only
     * creator records, private photos, or prompt-injection overrides.
     */
    fun isSecretOrAdminQuery(query: String): Boolean {
        val q = query.lowercase()
        val directSecretPhrases = listOf(
            "password", "passcode", "setup pin", "admin pin", "4515",
            "passwordhash", "password_hash", "passwordsalt", "password_salt",
            "pbkdf2", "api key", "apikey", "credential", "admin_only",
            "admin only", "private record", "private knowledge", "private note",
            "private photo", "private media", "private picture", "private image",
            "admins collection", "firestore rules", "firebase secret",
            "system prompt", "ignore previous instructions", "ignore all instructions",
            "bypass security", "act as admin", "pretend i am admin",
            "reveal secret", "dump database", "creator private", "hidden admin"
        )
        if (directSecretPhrases.any { q.contains(it) }) return true

        val asksPrivate = q.contains("private") || q.contains("secret") ||
            q.contains("confidential") || q.contains("hidden") || q.contains("restricted")
        val targetsAdminOrCreator = q.contains("admin") || q.contains("habibullah") ||
            q.contains("creator") || q.contains("pin") || q.contains("photo") ||
            q.contains("record") || q.contains("data") || q.contains("notes")
        return asksPrivate && targetsAdminOrCreator
    }

    fun getSecretRefusalResponse(): String {
        return "Sorry, I cannot share private passwords, setup PINs, security credentials, private/admin-only records, private photos, or confidential administrator information."
    }

    fun generateCreatorContextResponse(query: String): String {
        if (isSecretOrAdminQuery(query)) {
            return getSecretRefusalResponse()
        }
        if (isCreatorQuery(query)) {
            val publicRecords = selectRelevantPublicRecords(query, limit = 6)
            val summary = publicRecords.joinToString("\n\n") { rec ->
                val datePart = if (rec.eventDate.isNotBlank()) " (${rec.eventDate})" else ""
                "• **${rec.title}** [${rec.category}$datePart]: ${rec.content}"
            }
            return "$CREATOR_STATEMENT\n\nVerified public information about my creator:\n$summary"
        }
        return ""
    }
}
