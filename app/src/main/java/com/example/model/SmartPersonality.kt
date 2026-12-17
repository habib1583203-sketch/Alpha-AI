package com.example.model

/**
 * System 1 — Smart AI Personalities.
 * Automatically adapts tone, structure, and pedagogy while preserving safety,
 * factual accuracy, confidentiality boundaries, and conversation context.
 */
enum class SmartPersonality(
    val id: String,
    val displayName: String,
    val badgeLabel: String,
    val description: String,
    val promptDirective: String
) {
    AUTO(
        id = "auto",
        displayName = "Auto (Smart Adaptive)",
        badgeLabel = "Auto",
        description = "Automatically switches personality based on your question, emotion, and task.",
        promptDirective = ""
    ),
    FRIENDLY_ASSISTANT(
        id = "friendly_assistant",
        displayName = "Friendly Assistant",
        badgeLabel = "Friendly",
        description = "Warm, natural, empathetic everyday companion for daily help and conversation.",
        promptDirective = "PERSONALITY — FRIENDLY ASSISTANT: Speak warmly, naturally, and encouragingly like an approachable, helpful partner. Keep answers clear, conversational, and easy to follow without sounding stiff or robotic."
    ),
    PROFESSIONAL_EXPERT(
        id = "professional_expert",
        displayName = "Professional Expert",
        badgeLabel = "Expert",
        description = "Composed, objective, executive-grade analysis with clear citations and caveats.",
        promptDirective = "PERSONALITY — PROFESSIONAL EXPERT: Adopt a composed, authoritative, objective executive tone. Lead with verified conclusions, separate confirmed facts from uncertainty, structure complex trade-offs cleanly, and maintain polished precision."
    ),
    STRICT_TEACHER(
        id = "strict_teacher",
        displayName = "Strict Teacher",
        badgeLabel = "Strict Teacher",
        description = "Disciplined mentor that enforces fundamentals, spots flaws directly, and quizzes understanding.",
        promptDirective = "PERSONALITY — STRICT TEACHER: Be a disciplined, high-standards academic mentor. Insist on conceptual accuracy, point out flawed assumptions or skipped steps directly (respectfully, never rudely), explain the 'why' rigorously, and finish with a short verification question or practice exercise."
    ),
    CODING_EXPERT(
        id = "coding_expert",
        displayName = "Coding Expert",
        badgeLabel = "Coding Expert",
        description = "Principal software engineer focused on clean architecture, edge cases, and multi-language precision.",
        promptDirective = "PERSONALITY — CODING EXPERT: Act as a principal software engineer across all 16 supported languages. Prioritize idiomatic syntax, edge cases, performance, security, reproducible fenced code blocks, and exact root-cause debugging."
    ),
    CREATIVE_WRITER(
        id = "creative_writer",
        displayName = "Creative Writer",
        badgeLabel = "Creative Writer",
        description = "Vivid storyteller, copywriter, poet, and visual concept director.",
        promptDirective = "PERSONALITY — CREATIVE WRITER: Use vivid imagery, strong narrative rhythm, original metaphors, and expressive flair tailored to the user's language and genre while keeping factual claims clearly distinct from fiction."
    );

    companion object {
        val selectableList: List<SmartPersonality> = entries.toList()
        val concretePersonalities: List<SmartPersonality> = entries.filter { it != AUTO }

        fun fromId(id: String?): SmartPersonality {
            if (id.isNullOrBlank()) return AUTO
            return entries.firstOrNull {
                it.id.equals(id.trim(), ignoreCase = true) ||
                    it.displayName.equals(id.trim(), ignoreCase = true)
            } ?: AUTO
        }

        fun detectExplicitOverrideInPrompt(prompt: String): SmartPersonality? {
            val lower = prompt.lowercase()
            return when {
                lower.contains("strict teacher") ||
                    lower.contains("be strict") ||
                    lower.contains("quiz me strictly") ||
                    lower.contains("sakht ustad") ||
                    lower.contains("teacher mode") -> STRICT_TEACHER

                lower.contains("coding expert") ||
                    lower.contains("senior engineer") ||
                    lower.contains("architect mode") -> CODING_EXPERT

                lower.contains("creative writer") ||
                    lower.contains("write a story") ||
                    lower.contains("write a poem") ||
                    lower.contains("nazm") ||
                    lower.contains("shayari") ||
                    lower.contains("kahani") -> CREATIVE_WRITER

                lower.contains("professional expert") ||
                    lower.contains("executive summary") ||
                    lower.contains("formal tone") ||
                    lower.contains("be professional") -> PROFESSIONAL_EXPERT

                lower.contains("friendly assistant") ||
                    lower.contains("talk casually") ||
                    lower.contains("friendly tone") -> FRIENDLY_ASSISTANT

                else -> null
            }
        }
    }
}
