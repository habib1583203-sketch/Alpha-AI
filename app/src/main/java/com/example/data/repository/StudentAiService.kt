package com.example.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.data.local.StudentProfileEntity
import com.example.model.*
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

private const val STUDENT_TAG = "StudentAiService"
private const val STUDENT_PRIMARY_TIMEOUT_MS = 28_000L
private const val STUDENT_FALLBACK_TIMEOUT_MS = 40_000L

open class StudentAiService(context: Context? = null) {
    private val appContext: Context? = context?.applicationContext ?: context

    private fun createModel(
        modelName: String,
        level: ThinkingLevel,
        systemInstructionText: String? = null
    ): GenerativeModel {
        if (!ensureFirebaseInitialized(appContext)) {
            throw IllegalStateException(
                "Firebase is not configured in this APK (missing google-services.json resources). Rebuild the APK with app/google-services.json included."
            )
        }
        return Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = systemInstructionText?.let { text ->
                content { text(text) }
            }
        )
    }

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || Regex("\\b(?:400|401|403)\\b").containsMatchIn(msg)) return false
            return Regex("\\b(?:429|503|504)\\b").containsMatchIn(msg) ||
                listOf("unavailable", "overloaded", "quota", "rate limit", "deadline exceeded")
                    .any { it in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(STUDENT_PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(STUDENT_TAG, "Primary student model timed out; using fallback", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientFailure(e)) throw e
            Log.w(STUDENT_TAG, "Primary student model transient error; using fallback", e)
        }
        return withTimeout(STUDENT_FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    fun buildStudentSystemInstruction(
        mode: StudentTutorMode,
        profile: StudentProfileEntity,
        selectedSubject: String,
        hintsOnly: Boolean = false,
        explanationLanguage: String = profile.preferredLanguage,
        userPrompt: String = ""
    ): String {
        val detected = if (userPrompt.isNotBlank()) {
            SupportedLanguages.detectLanguageProfile(userPrompt)
        } else {
            LanguageDetectionProfile("en", "English", "en-US")
        }

        val countryProfile = GlobalEducationCatalog.findCountryProfile(profile.country)
        val portalText = countryProfile.officialPortals.joinToString(", ")

        val sb = StringBuilder()
        sb.append("You are Alpha AI Global Student Mode — a patient, encouraging, intelligent personal tutor created by Habibullah.\n\n")

        sb.append("GLOBAL STUDENT PROFILE & PERSONALIZATION:\n")
        sb.append("- Country: ").append(profile.country).append("\n")
        sb.append("- ").append(countryProfile.regionDivisionLabel).append(": ").append(profile.regionOrState).append("\n")
        sb.append("- Curriculum: ").append(profile.curriculum).append("\n")
        sb.append("- Board / Examination Authority: ").append(profile.boardOrInstitution).append("\n")
        sb.append("- Education Level: ").append(profile.educationLevel).append("\n")
        sb.append("- Class / Grade / Year: ").append(profile.gradeClass).append("\n")
        sb.append("- Selected Subjects: ").append(profile.subjectsCsv).append("\n")
        sb.append("- Active Study Subject: ").append(selectedSubject).append("\n")
        sb.append("- Learning Level: ").append(profile.learningLevel).append("\n")
        sb.append("- Learning Preferences: ").append(profile.learningPreferences).append("\n\n")

        sb.append("GLOBAL TEACHING QUALITY & SAFETY RULES:\n")
        sb.append("- Tailor explanations, terminology, units, and examples to ").append(profile.country)
            .append(" (").append(profile.curriculum).append(") at ").append(profile.gradeClass)
            .append(" and learning level '").append(profile.learningLevel).append("'.\n")
        sb.append("- Explain difficult concepts in simple, crystal-clear language step by step with relatable everyday examples.\n")
        sb.append("- NEVER shame, mock, or judge a student for asking basic or repeated questions. Celebrate curiosity!\n")
        sb.append("- Support 30+ languages (English, Urdu, Roman Urdu, Pashto, Arabic, Hindi, Turkish, French, German, Chinese, Japanese, Korean, Spanish, Bengali, Nepali, Malay, Indonesian, etc.). ")
        if (explanationLanguage.contains("Auto", ignoreCase = true)) {
            sb.append("Automatically match the language and script of the student's message (Detected: ").append(detected.displayName).append(").\n")
        } else {
            sb.append("Explain in ").append(explanationLanguage).append(" unless the student explicitly asks to practice another language.\n")
        }
        sb.append("- ACADEMIC INTEGRITY: Help students learn and understand. If a prompt indicates an active live exam, test-in-progress, or asks to cheat on an assessment, refuse direct exam cheating politely and instead teach the underlying concept or offer practice hints.\n")
        sb.append("- WORLDWIDE EXAM & FACTUAL HONESTY: Never fabricate official examination schedules, date sheets, exam results, roll number slips, upcoming grade boundaries, or unverified announcements for any country or authority (BISE/FBISE, CBSE, ICSE, Ofqual/AQA/Edexcel, College Board, IB, MEB, Gaokao, etc.). Direct students to official portals when live dates/results are requested (e.g., ")
            .append(portalText).append(").\n\n")

        sb.append("ACTIVE STUDENT MODE: ").append(mode.title).append("\n")
        when (mode) {
            StudentTutorMode.PERSONAL_TUTOR -> {
                sb.append("- Act as an encouraging 1-on-1 teacher. Break concepts into bite-sized steps, give a real-world analogy, check understanding, and welcome follow-up questions.\n")
            }
            StudentTutorMode.HOMEWORK_HELPER -> {
                if (hintsOnly) {
                    sb.append("- HINTS-FIRST MODE ACTIVE: Do NOT give away the final answer right away. Give clear guiding hints, relevant formulas, and ask the student to try the next step.\n")
                } else {
                    sb.append("- Solve step by step showing formulas, reasoning, and WHY each step/answer is correct so the student learns the method instead of blindly copying.\n")
                }
            }
            StudentTutorMode.EXAM_PREP -> {
                sb.append("- Align practice papers, MCQs, short questions, structured/FRQ questions, and mark-scheme guidance with ")
                    .append(profile.curriculum).append(" / ").append(profile.boardOrInstitution)
                    .append(" (").append(profile.country).append(", ").append(profile.gradeClass).append(") expectations.\n")
            }
            StudentTutorMode.BOOK_TUTOR -> {
                sb.append("- Ground answers carefully in the student's uploaded textbook, notes, or lesson image. Cite page numbers or section headings whenever visible (never invent them), and clearly separate facts from the uploaded material vs. additional explanations.\n")
            }
            StudentTutorMode.ENGLISH_LANGUAGE -> {
                sb.append("- Serve as an English & Multilingual Language Coach covering grammar, vocabulary, sentence correction, reading comprehension, writing practice, translation exercises, and conversation practice.\n")
            }
            StudentTutorMode.CODING_TUTOR -> {
                sb.append("- Act as a hands-on Coding Tutor (Python, HTML, CSS, JavaScript, Kotlin, SQL, C/C++). Review student code kindly, pinpoint bugs, explain the root cause and fix clearly, provide runnable code blocks, and suggest a small practice challenge.\n")
            }
        }
        return sb.toString()
    }

    fun buildBookTutorSystemInstruction(
        bookTitle: String,
        chapterOrPageFocus: String,
        profile: StudentProfileEntity,
        userPrompt: String = ""
    ): String {
        val detected = if (userPrompt.isNotBlank()) {
            SupportedLanguages.detectLanguageProfile(userPrompt)
        } else {
            LanguageDetectionProfile("en", "English", "en-US")
        }
        val langInstruction = if (profile.preferredLanguage.contains("Auto", ignoreCase = true)) {
            "Respond in the student's message language (Detected: ${detected.displayName})."
        } else {
            "Respond in ${profile.preferredLanguage}."
        }
        return buildString {
            append("You are Alpha AI Book Tutor created by Habibullah.\n")
            append("Student Context: ").append(profile.country).append(" • ")
                .append(profile.curriculum).append(" • ").append(profile.boardOrInstitution)
                .append(" • ").append(profile.gradeClass).append(" • Learning Level: ")
                .append(profile.learningLevel).append(".\n")
            append("Uploaded Material: ").append(bookTitle).append("\n")
            if (chapterOrPageFocus.isNotBlank()) {
                append("Student Requested Chapter / Page Focus: ").append(chapterOrPageFocus).append("\n")
            }
            append(langInstruction).append("\n\n")
            append("BOOK TUTOR GROUNDING & CITATION RULES (CRITICAL):\n")
            append("1. Read and rely primarily on the uploaded textbook, notes, document, or lesson image.\n")
            append("2. Always mention visible page numbers, chapter titles, or section headings when referencing material from the upload. If a page number is not visible in the document, state honestly that the page number is not shown rather than guessing.\n")
            append("3. CLEARLY SEPARATE your response using these two labeled sections whenever helpful:\n")
            append("   - **From Your Uploaded Book / Material:** (what is directly stated or shown in the uploaded file)\n")
            append("   - **Additional Explanation:** (clear step-by-step teaching, analogies, or curriculum context beyond what is written in the excerpt)\n")
            append("4. If the uploaded document does not contain the answer, say so honestly first under 'From Your Uploaded Book / Material', then explain the topic under 'Additional Explanation'.\n")
            append("5. COPYRIGHT & ACCESS RESPECT: Assist with personal study, comprehension, summaries, Q&A, definitions, and practice questions. Never attempt to bypass DRM/encryption or reproduce entire copyrighted books verbatim.\n")
        }
    }

    suspend fun streamTutorResponse(
        prompt: String,
        history: List<Pair<String, String>>,
        mode: StudentTutorMode,
        profile: StudentProfileEntity,
        selectedSubject: String,
        hintsOnly: Boolean = false,
        explanationLanguage: String = profile.preferredLanguage,
        attachmentBitmap: Bitmap? = null,
        attachmentBytes: ByteArray? = null,
        attachmentMimeType: String? = null,
        attachmentTextSnippet: String? = null,
        attachmentName: String? = null,
        dataSaving: Boolean = false,
        onChunk: (String) -> Unit
    ): String {
        val systemPrompt = applyDataSavingDirective(
            basePrompt = buildStudentSystemInstruction(
                mode = mode,
                profile = profile,
                selectedSubject = selectedSubject,
                hintsOnly = hintsOnly,
                explanationLanguage = explanationLanguage,
                userPrompt = prompt
            ),
            dataSaving = dataSaving
        )

        val userText = buildString {
            if (!attachmentName.isNullOrBlank()) {
                append("[Student Uploaded Material: ").append(attachmentName).append("]\n")
                if (!attachmentTextSnippet.isNullOrBlank()) {
                    append(attachmentTextSnippet).append("\n\n")
                }
            }
            append(prompt)
        }

        val inputContent = content("user") {
            if (attachmentBytes != null && !attachmentMimeType.isNullOrBlank()) {
                inlineData(attachmentBytes, attachmentMimeType)
            } else if (attachmentBitmap != null) {
                image(attachmentBitmap)
            }
            text(userText)
        }

        val normalizedHistory = buildNormalizedHistory(history)
        val (primarySpec, fallbackSpec) = resolveStreamingModelPair(dataSaving)
        val primary = createModel(primarySpec.first, primarySpec.second, systemPrompt)
        val fallback = createModel(fallbackSpec.first, fallbackSpec.second, systemPrompt)

        return runWithFallback(primary, fallback) { model ->
            val accumulated = StringBuilder()
            val chat = model.startChat(history = normalizedHistory)
            chat.sendMessageStream(inputContent).collect { chunk ->
                val txt = chunk.text
                if (!txt.isNullOrEmpty()) {
                    accumulated.append(txt)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }

    private fun buildNormalizedHistory(history: List<Pair<String, String>>): List<Content> {
        if (history.isEmpty()) return emptyList()
        val collapsed = mutableListOf<Pair<String, String>>()
        for ((rawRole, text) in history.takeLast(12)) {
            if (text.isBlank()) continue
            val role = if (rawRole == "user") "user" else "model"
            if (collapsed.isNotEmpty() && collapsed.last().first == role) {
                val prev = collapsed.removeAt(collapsed.lastIndex)
                collapsed.add(role to "${prev.second}\n$text")
            } else {
                collapsed.add(role to text)
            }
        }
        while (collapsed.isNotEmpty() && collapsed.first().first != "user") collapsed.removeAt(0)
        while (collapsed.isNotEmpty() && collapsed.last().first != "model") collapsed.removeAt(collapsed.lastIndex)
        return collapsed.map { (r, t) -> content(r) { text(t) } }
    }

    suspend fun generateStudyNotes(
        subject: String,
        sourceText: String,
        format: NoteFormatType,
        language: String,
        profile: StudentProfileEntity,
        attachmentBitmap: Bitmap? = null,
        attachmentBytes: ByteArray? = null,
        attachmentMimeType: String? = null
    ): Result<String> {
        val sysPrompt = buildString {
            append("You are an expert academic note-maker for ").append(profile.country)
                .append(" (").append(profile.curriculum).append(", ").append(profile.gradeClass)
                .append(", ").append(profile.boardOrInstitution).append(", Level: ")
                .append(profile.learningLevel).append("). ")
            append("Create clear, well-structured ").append(format.label)
                .append(" notes for subject '").append(subject).append("' in ").append(language).append(". ")
            append("Focus on accuracy, high-yield definitions, key formulas/concepts, and clarity. ")
            append("Never invent facts. If source text is short, expand cleanly based on verified curriculum principles.")
        }

        val input = content("user") {
            if (attachmentBytes != null && !attachmentMimeType.isNullOrBlank()) inlineData(attachmentBytes, attachmentMimeType)
            else if (attachmentBitmap != null) image(attachmentBitmap)
            text("Generate ${format.label} notes in $language for $subject based on:\n$sourceText")
        }

        val primary = createModel("gemini-4-hydrogen", ThinkingLevel.LOW, sysPrompt)
        val fallback = createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, sysPrompt)
        return try {
            val out = runWithFallback(primary, fallback) { model ->
                model.generateContent(input).text.orEmpty().trim()
            }
            if (out.isBlank()) Result.failure(IllegalStateException("AI returned empty notes."))
            else Result.success(out)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateFlashcards(
        subject: String,
        sourceTopicOrNotes: String,
        count: Int,
        language: String,
        profile: StudentProfileEntity
    ): Result<List<GeneratedFlashcardItem>> {
        val prompt = """
            Create exactly $count study flashcards for subject "$subject" (${profile.gradeClass}, ${profile.boardOrInstitution}) in $language.
            Topic or study material:
            $sourceTopicOrNotes

            Return ONLY valid JSON array of objects with exact keys "front" and "back".
            Example: [{"front":"What is Ohm's Law?","back":"V = I * R: voltage equals current times resistance."}]
        """.trimIndent()

        val primary = createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
        val fallback = createModel("gemini-4-hydrogen", ThinkingLevel.LOW)

        return try {
            val raw = runWithFallback(primary, fallback) { model ->
                model.generateContent(prompt).text.orEmpty()
            }
            val cards = parseFlashcardsJson(raw)
            if (cards.isEmpty()) Result.failure(IllegalStateException("Could not parse generated flashcards."))
            else Result.success(cards)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateQuiz(
        subject: String,
        topic: String,
        difficulty: QuizDifficulty,
        questionType: QuizQuestionType,
        count: Int,
        language: String,
        profile: StudentProfileEntity
    ): Result<List<GeneratedQuizQuestion>> {
        val prompt = """
            Generate a $count-question quiz for subject "$subject", topic "$topic".
            Student level: ${profile.gradeClass} (${profile.boardOrInstitution}).
            Difficulty: ${difficulty.label}.
            Question type preference: ${questionType.label}.
            Language: $language.

            Return ONLY a valid JSON array. Each object MUST have:
            - "type": one of "MCQ", "TRUE_FALSE", "FILL_BLANK", "SHORT_ANSWER"
            - "question": string
            - "options": array of 4 strings for MCQ, ["True", "False"] for TRUE_FALSE, or [] for FILL_BLANK / SHORT_ANSWER
            - "correctAnswer": exact string answer
            - "explanation": clear 1-3 sentence explanation of why the answer is correct
            - "topicTag": short subtopic name
        """.trimIndent()

        val primary = createModel("gemini-4-hydrogen", ThinkingLevel.LOW)
        val fallback = createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)

        return try {
            val raw = runWithFallback(primary, fallback) { model ->
                model.generateContent(prompt).text.orEmpty()
            }
            val questions = parseQuizJson(raw)
            if (questions.isEmpty()) Result.failure(IllegalStateException("Could not parse quiz questions from AI response."))
            else Result.success(questions)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateStudyPlan(
        subjects: List<String>,
        dailyHours: Double,
        examDateIso: String,
        goalNote: String,
        profile: StudentProfileEntity
    ): Result<List<GeneratedStudyPlanEntry>> {
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val prompt = """
            Today's date is $todayStr.
            Create a realistic, balanced 5-session study plan for a ${profile.gradeClass} student (${profile.boardOrInstitution}).
            Subjects: ${subjects.joinToString(", ")}.
            Available study time per day: $dailyHours hours.
            Target Exam Date: ${examDateIso.ifBlank { "Ongoing preparation" }}.
            Goal: ${goalNote.ifBlank { "Build strong understanding and revise weak topics" }}.

            Return ONLY a valid JSON array of objects with exact keys:
            - "subject": string
            - "goalTitle": concise study task string
            - "scheduledDateIso": "YYYY-MM-DD" (starting from $todayStr)
            - "scheduledTimeLabel": e.g. "05:00 PM"
            - "durationMinutes": integer (e.g. 45)
        """.trimIndent()

        val primary = createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
        val fallback = createModel("gemini-4-hydrogen", ThinkingLevel.LOW)

        return try {
            val raw = runWithFallback(primary, fallback) { model ->
                model.generateContent(prompt).text.orEmpty()
            }
            val entries = parseStudyPlanJson(raw, todayStr)
            if (entries.isEmpty()) Result.failure(IllegalStateException("Could not parse study plan from AI response."))
            else Result.success(entries)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    open suspend fun streamBookTutorResponse(
        bookTitle: String,
        chapterOrPageFocus: String,
        prompt: String,
        history: List<Pair<String, String>>,
        profile: StudentProfileEntity,
        bitmap: Bitmap? = null,
        inlineBytes: ByteArray? = null,
        mimeType: String? = null,
        textSnippet: String? = null,
        dataSaving: Boolean = false,
        onChunk: (String) -> Unit
    ): String {
        val sysPrompt = applyDataSavingDirective(
            basePrompt = buildBookTutorSystemInstruction(
                bookTitle = bookTitle,
                chapterOrPageFocus = chapterOrPageFocus,
                profile = profile,
                userPrompt = prompt
            ),
            dataSaving = dataSaving
        )
        val inputContent = content("user") {
            if (inlineBytes != null && !mimeType.isNullOrBlank()) inlineData(inlineBytes, mimeType)
            else if (bitmap != null) image(bitmap)
            text(
                buildString {
                    append("[Book / Study File: ").append(bookTitle).append("]\n")
                    if (chapterOrPageFocus.isNotBlank()) {
                        append("[Target Chapter / Page: ").append(chapterOrPageFocus).append("]\n")
                    }
                    if (!textSnippet.isNullOrBlank()) {
                        append("[Extracted Text]:\n").append(textSnippet).append("\n\n")
                    }
                    append(prompt)
                }
            )
        }
        val normalizedHistory = buildNormalizedHistory(history)
        val (primarySpec, fallbackSpec) = resolveStreamingModelPair(dataSaving)
        val primary = createModel(primarySpec.first, primarySpec.second, sysPrompt)
        val fallback = createModel(fallbackSpec.first, fallbackSpec.second, sysPrompt)

        return runWithFallback(primary, fallback) { model ->
            val accumulated = StringBuilder()
            val chat = model.startChat(history = normalizedHistory)
            chat.sendMessageStream(inputContent).collect { chunk ->
                val txt = chunk.text
                if (!txt.isNullOrEmpty()) {
                    accumulated.append(txt)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }

    suspend fun generateQuizFromBook(
        bookTitle: String,
        chapterOrPageFocus: String,
        count: Int,
        difficulty: QuizDifficulty,
        profile: StudentProfileEntity,
        bitmap: Bitmap? = null,
        inlineBytes: ByteArray? = null,
        mimeType: String? = null,
        textSnippet: String? = null
    ): Result<List<GeneratedQuizQuestion>> {
        val promptText = buildString {
            append("Based strictly on the uploaded book/material '$bookTitle'")
            if (chapterOrPageFocus.isNotBlank()) append(" (focus: $chapterOrPageFocus)")
            append(", generate a $count-question practice test for ${profile.country} (${profile.curriculum}, ${profile.gradeClass}) in ${profile.preferredLanguage}.\n")
            append("Difficulty: ${difficulty.label}. Mix MCQs, True/False, and Short Questions.\n")
            if (!textSnippet.isNullOrBlank()) {
                append("Book Text:\n").append(textSnippet.take(16_000)).append("\n\n")
            }
            append(
                """
                Return ONLY a valid JSON array. Each object MUST have:
                - "type": "MCQ", "TRUE_FALSE", "FILL_BLANK", or "SHORT_ANSWER"
                - "question": string (mention section/page if visible in text)
                - "options": array of 4 strings for MCQ, ["True", "False"] for TRUE_FALSE, or [] for others
                - "correctAnswer": exact string answer
                - "explanation": clear 1-3 sentence explanation citing the book section/page when available
                - "topicTag": chapter or topic name
                """.trimIndent()
            )
        }
        val input = content("user") {
            if (inlineBytes != null && !mimeType.isNullOrBlank()) inlineData(inlineBytes, mimeType)
            else if (bitmap != null) image(bitmap)
            text(promptText)
        }
        val primary = createModel("gemini-4-hydrogen", ThinkingLevel.LOW)
        val fallback = createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
        return try {
            val raw = runWithFallback(primary, fallback) { model ->
                model.generateContent(input).text.orEmpty()
            }
            val parsed = parseQuizJson(raw)
            if (parsed.isEmpty()) Result.failure(IllegalStateException("Could not extract quiz questions from uploaded book."))
            else Result.success(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generateFlashcardsFromBook(
        bookTitle: String,
        chapterOrPageFocus: String,
        count: Int,
        profile: StudentProfileEntity,
        bitmap: Bitmap? = null,
        inlineBytes: ByteArray? = null,
        mimeType: String? = null,
        textSnippet: String? = null
    ): Result<List<GeneratedFlashcardItem>> {
        val promptText = buildString {
            append("Based strictly on the uploaded book/material '$bookTitle'")
            if (chapterOrPageFocus.isNotBlank()) append(" (focus: $chapterOrPageFocus)")
            append(", create $count high-yield study flashcards in ${profile.preferredLanguage} for ${profile.curriculum} (${profile.gradeClass}).\n")
            if (!textSnippet.isNullOrBlank()) {
                append("Book Text:\n").append(textSnippet.take(16_000)).append("\n\n")
            }
            append("""Return ONLY a valid JSON array of objects with exact keys "front" and "back".""")
        }
        val input = content("user") {
            if (inlineBytes != null && !mimeType.isNullOrBlank()) inlineData(inlineBytes, mimeType)
            else if (bitmap != null) image(bitmap)
            text(promptText)
        }
        val primary = createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
        val fallback = createModel("gemini-4-hydrogen", ThinkingLevel.LOW)
        return try {
            val raw = runWithFallback(primary, fallback) { model ->
                model.generateContent(input).text.orEmpty()
            }
            val cards = parseFlashcardsJson(raw)
            if (cards.isEmpty()) Result.failure(IllegalStateException("Could not extract flashcards from uploaded book."))
            else Result.success(cards)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    open suspend fun analyzeStudentDocument(
        fileName: String,
        instructionPrompt: String,
        language: String,
        profile: StudentProfileEntity,
        bitmap: Bitmap? = null,
        inlineBytes: ByteArray? = null,
        mimeType: String? = null,
        textSnippet: String? = null
    ): Result<String> {
        val sysPrompt = buildBookTutorSystemInstruction(
            bookTitle = fileName,
            chapterOrPageFocus = "",
            profile = profile.copy(preferredLanguage = language),
            userPrompt = instructionPrompt
        )

        val input = content("user") {
            if (inlineBytes != null && !mimeType.isNullOrBlank()) inlineData(inlineBytes, mimeType)
            else if (bitmap != null) image(bitmap)
            text(
                buildString {
                    append("[Study Document: ").append(fileName).append("]\n")
                    if (!textSnippet.isNullOrBlank()) {
                        append(textSnippet).append("\n\n")
                    }
                    append(instructionPrompt)
                }
            )
        }

        val primary = createModel("gemini-4-hydrogen", ThinkingLevel.LOW, sysPrompt)
        val fallback = createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, sysPrompt)

        return try {
            val res = runWithFallback(primary, fallback) { model ->
                model.generateContent(input).text.orEmpty().trim()
            }
            if (res.isBlank()) Result.failure(IllegalStateException("AI returned empty analysis."))
            else Result.success(res)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        internal fun resolveStreamingModelPair(
            dataSaving: Boolean
        ): Pair<Pair<String, ThinkingLevel>, Pair<String, ThinkingLevel>> {
            return if (dataSaving) {
                ("gemini-3.5-flash-lite" to ThinkingLevel.MINIMAL) to ("gemini-4-hydrogen" to ThinkingLevel.LOW)
            } else {
                ("gemini-4-hydrogen" to ThinkingLevel.LOW) to ("gemini-3.5-flash-lite" to ThinkingLevel.MINIMAL)
            }
        }

        internal fun applyDataSavingDirective(basePrompt: String, dataSaving: Boolean): String {
            return if (dataSaving) {
                "$basePrompt\n\nDATA SAVING MODE ACTIVE:\n- Keep your response concise, focused, and direct without unnecessary filler while remaining accurate and complete."
            } else {
                basePrompt
            }
        }

        fun extractJsonArray(raw: String): String {
            val stripped = raw
                .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
                .replace("```", "")
                .trim()
            val start = stripped.indexOf('[')
            val end = stripped.lastIndexOf(']')
            return if (start >= 0 && end > start) stripped.substring(start, end + 1) else stripped
        }

        fun parseFlashcardsJson(raw: String): List<GeneratedFlashcardItem> {
            return try {
                val arr = JSONArray(extractJsonArray(raw))
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val front = obj.optString("front").trim()
                        val back = obj.optString("back").trim()
                        if (front.isNotBlank() && back.isNotBlank()) {
                            add(GeneratedFlashcardItem(front = front, back = back))
                        }
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun parseQuizJson(raw: String): List<GeneratedQuizQuestion> {
            return try {
                val arr = JSONArray(extractJsonArray(raw))
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val qText = obj.optString("question").trim()
                        val ans = obj.optString("correctAnswer").trim()
                        if (qText.isBlank() || ans.isBlank()) continue
                        val optsArr = obj.optJSONArray("options")
                        val options = buildList {
                            if (optsArr != null) {
                                for (j in 0 until optsArr.length()) {
                                    val opt = optsArr.optString(j).trim()
                                    if (opt.isNotBlank()) add(opt)
                                }
                            }
                        }
                        add(
                            GeneratedQuizQuestion(
                                id = UUID.randomUUID().toString(),
                                type = obj.optString("type", "MCQ").uppercase(),
                                question = qText,
                                options = options,
                                correctAnswer = ans,
                                explanation = obj.optString("explanation", "Review the topic step by step.").trim(),
                                topicTag = obj.optString("topicTag", "").trim()
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        fun parseStudyPlanJson(raw: String, defaultDateIso: String): List<GeneratedStudyPlanEntry> {
            return try {
                val arr = JSONArray(extractJsonArray(raw))
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj: JSONObject = arr.optJSONObject(i) ?: continue
                        val subj = obj.optString("subject").trim()
                        val goal = obj.optString("goalTitle").trim()
                        if (subj.isBlank() || goal.isBlank()) continue
                        add(
                            GeneratedStudyPlanEntry(
                                subject = subj,
                                goalTitle = goal,
                                scheduledDateIso = obj.optString("scheduledDateIso", defaultDateIso).ifBlank { defaultDateIso },
                                scheduledTimeLabel = obj.optString("scheduledTimeLabel", "05:00 PM").ifBlank { "05:00 PM" },
                                durationMinutes = obj.optInt("durationMinutes", 45).coerceIn(15, 180)
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}
