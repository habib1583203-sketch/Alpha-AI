package com.example.model

enum class StudentTutorMode(val title: String, val subtitle: String) {
    PERSONAL_TUTOR("AI Personal Tutor", "Step-by-step simple teaching with everyday examples"),
    HOMEWORK_HELPER("Homework Helper", "Explain steps, formulas & hints (no exam cheating)"),
    EXAM_PREP("Exam Preparation", "Practice papers, MCQs, chapter tests & revision plans"),
    BOOK_TUTOR("Book AI Tutor", "Study directly from your uploaded textbooks & notes"),
    ENGLISH_LANGUAGE("English & Languages", "Grammar, vocabulary, writing & 30+ language practice"),
    CODING_TUTOR("Coding Tutor", "Python, HTML/CSS/JS, code review & debugging")
}

enum class BookTutorAction(val label: String) {
    ASK_QUESTION("Answer Question from Book"),
    EXPLAIN_CHAPTER("Explain Selected Chapter / Section"),
    CHAPTER_SUMMARY("Generate Chapter Summary"),
    IMPORTANT_DEFINITIONS("Identify Important Definitions"),
    CREATE_MCQS("Create MCQs & Practice Test"),
    GENERATE_FLASHCARDS("Generate Flashcards")
}

enum class QuizDifficulty(val label: String) {
    EASY("Easy"),
    MEDIUM("Medium"),
    HARD("Hard")
}

enum class QuizQuestionType(val label: String) {
    MIXED("Mixed Types"),
    MCQ("Multiple Choice"),
    TRUE_FALSE("True / False"),
    FILL_BLANK("Fill in the Blanks"),
    SHORT_ANSWER("Short Questions")
}

enum class NoteFormatType(val label: String) {
    SUMMARY("Chapter Summary"),
    DEFINITIONS("Important Definitions"),
    KEY_CONCEPTS("Key Concepts"),
    REVISION("Revision Notes"),
    QA_NOTES("Q&A Notes")
}

data class GeneratedQuizQuestion(
    val id: String,
    val type: String, // "MCQ", "TRUE_FALSE", "FILL_BLANK", "SHORT_ANSWER"
    val question: String,
    val options: List<String> = emptyList(),
    val correctAnswer: String,
    val explanation: String,
    val topicTag: String = ""
)

data class GeneratedFlashcardItem(
    val front: String,
    val back: String
)

data class GeneratedStudyPlanEntry(
    val subject: String,
    val goalTitle: String,
    val scheduledDateIso: String,
    val scheduledTimeLabel: String,
    val durationMinutes: Int
)

data class StudentSubjectGroup(
    val category: String,
    val subjects: List<String>
)

data class StudentSubjectOutline(
    val subject: String,
    val category: String,
    val sampleTopics: List<String>
)

object PakistanEducationCatalog {
    val BOARDS: List<String> = listOf(
        "Abbottabad Board (BISE Abbottabad)",
        "Peshawar Board (BISE Peshawar)",
        "Federal Board (FBISE Islamabad)",
        "Lahore Board (BISE Lahore)",
        "Rawalpindi Board (BISE Rawalpindi)",
        "Gujranwala Board (BISE Gujranwala)",
        "Multan Board (BISE Multan)",
        "Faisalabad Board (BISE Faisalabad)",
        "Sargodha Board (BISE Sargodha)",
        "Bahawalpur Board (BISE Bahawalpur)",
        "Mardan Board (BISE Mardan)",
        "Swat Board (BISE Swat)",
        "Kohat Board (BISE Kohat)",
        "Malakand Board (BISE Malakand)",
        "Bannu Board (BISE Bannu)",
        "D.I. Khan Board (BISE D.I. Khan)",
        "Karachi Board (BSEK / BIEK)",
        "Hyderabad Board (BISE Hyderabad)",
        "Quetta Board (BISE Quetta)",
        "Mirpur AJK Board (BISE AJK)",
        "Cambridge / O & A Levels",
        "University / Higher Education",
        "Self-Learner / International"
    )

    val EDUCATION_LEVELS: List<String> = listOf(
        "Primary (Class 1–5)",
        "Middle (Class 6–8)",
        "Matric (Class 9–10)",
        "Intermediate (Class 11–12)",
        "FA (Arts & Humanities)",
        "FSc Pre-Medical",
        "FSc Pre-Engineering",
        "ICS (Computer Science)",
        "I.Com (Commerce)",
        "University / Undergraduate",
        "Self-Learner"
    )

    val CLASSES_GRADES: List<String> = listOf(
        "Class 1", "Class 2", "Class 3", "Class 4", "Class 5",
        "Class 6", "Class 7", "Class 8", "Class 9 (Matric I)",
        "Class 10 (Matric II)", "Class 11 (1st Year)", "Class 12 (2nd Year)",
        "BS / Undergraduate", "Graduate / Self-Study"
    )

    val OFFICIAL_BOARD_PORTALS: Map<String, String> = mapOf(
        "Abbottabad Board" to "biseatd.edu.pk",
        "Peshawar Board" to "bisep.edu.pk",
        "Federal Board" to "fbise.edu.pk",
        "Lahore Board" to "biselahore.com",
        "Rawalpindi Board" to "biserwp.edu.pk",
        "Gujranwala Board" to "bisegrw.edu.pk",
        "Multan Board" to "web.bisemultan.edu.pk",
        "Faisalabad Board" to "bisefsd.edu.pk",
        "Sargodha Board" to "bisesargodha.edu.pk",
        "Bahawalpur Board" to "bisebwp.edu.pk"
    )

    val SUBJECT_OUTLINES: List<StudentSubjectOutline> = listOf(
        // Mathematics
        StudentSubjectOutline("Arithmetic", "Mathematics", listOf("Fractions & Decimals", "Percentages & Ratios", "Profit & Loss", "Number Systems")),
        StudentSubjectOutline("Algebra", "Mathematics", listOf("Linear Equations", "Quadratic Equations", "Polynomials & Factorization", "Matrices & Determinants")),
        StudentSubjectOutline("Geometry", "Mathematics", listOf("Triangles & Congruence", "Circle Theorems", "Coordinate Geometry", "Area & Volume")),
        StudentSubjectOutline("Trigonometry", "Mathematics", listOf("Trigonometric Ratios", "Identities & Equations", "Heights & Distances", "Inverse Trigonometry")),
        StudentSubjectOutline("Statistics", "Mathematics", listOf("Mean, Median & Mode", "Variance & Standard Deviation", "Probability Basics", "Data Graphs")),
        StudentSubjectOutline("Calculus", "Mathematics", listOf("Limits & Continuity", "Derivatives & Rules", "Applications of Derivatives", "Integration Basics")),

        // Science
        StudentSubjectOutline("Physics", "Science", listOf("Kinematics & Motion", "Newton's Laws", "Work, Energy & Power", "Electricity & Magnetism", "Waves & Optics")),
        StudentSubjectOutline("Chemistry", "Science", listOf("Atomic Structure", "Chemical Bonding", "Stoichiometry & Mole", "Acids, Bases & Salts", "Organic Chemistry")),
        StudentSubjectOutline("Biology", "Science", listOf("Cell Structure & Function", "Enzymes & Bioenergetics", "Human Physiology", "Genetics & Inheritance", "Ecology")),
        StudentSubjectOutline("General Science", "Science", listOf("Matter & Energy", "Solar System", "Human Health", "Environment & Ecosystems")),

        // Computer Science
        StudentSubjectOutline("Programming", "Computer Science", listOf("Variables & Data Types", "Control Flow & Loops", "Functions & Recursion", "Data Structures & OOP")),
        StudentSubjectOutline("HTML, CSS, JavaScript", "Computer Science", listOf("Semantic HTML5", "CSS Flexbox & Grid", "DOM Manipulation", "Async JavaScript")),
        StudentSubjectOutline("Python", "Computer Science", listOf("Python Basics & Lists", "Dictionaries & File I/O", "Functions & Modules", "Problem Solving in Python")),
        StudentSubjectOutline("Computer Fundamentals", "Computer Science", listOf("CPU, Memory & Storage", "Binary & Logic Gates", "Operating Systems", "Software vs Hardware")),
        StudentSubjectOutline("Databases", "Computer Science", listOf("Relational Model & Keys", "SQL Queries & Joins", "Normalization", "Transactions")),
        StudentSubjectOutline("Networking", "Computer Science", listOf("OSI & TCP/IP Layers", "IP Addressing & DNS", "Routers & Switches", "Cybersecurity Basics")),

        // Other Subjects
        StudentSubjectOutline("English", "Languages & Humanities", listOf("Tenses & Grammar", "Active/Passive & Narration", "Essay & Comprehension", "Vocabulary & Idioms")),
        StudentSubjectOutline("Urdu", "Languages & Humanities", listOf("Urdu Grammar (Qawaid)", "Nazm & Ghazal Tashreeh", "Mazmoon & Khulasa", "Essay & Letter Writing")),
        StudentSubjectOutline("Pashto", "Languages & Humanities", listOf("Pashto Script & Phonetics", "Grammar & Tenses", "Pashto Poetry & Adab", "Reading & Translation")),
        StudentSubjectOutline("Islamic Studies", "Languages & Humanities", listOf("Quranic Verses & Translation", "Hadith Studies", "Seerat-un-Nabi (SAW)", "Islamic Ethics & History")),
        StudentSubjectOutline("Pakistan Studies", "Languages & Humanities", listOf("Ideology of Pakistan", "1940–1947 Movement", "Constitutional History", "Geography & Economy of Pakistan")),
        StudentSubjectOutline("History", "Languages & Humanities", listOf("Ancient Civilizations", "South Asian History", "Modern World History", "Historical Analysis")),
        StudentSubjectOutline("Geography", "Languages & Humanities", listOf("Physical Geography", "Climate & Weather", "Maps & GIS", "Resources & Population")),
        StudentSubjectOutline("Economics", "Commerce & Social", listOf("Demand & Supply", "Market Structures", "National Income (GDP)", "Inflation & Monetary Policy")),
        StudentSubjectOutline("Accounting", "Commerce & Social", listOf("Accounting Equation", "Journal & Ledger", "Trial Balance", "Financial Statements")),
        StudentSubjectOutline("Business Studies", "Commerce & Social", listOf("Forms of Business", "Marketing & Management", "Entrepreneurship", "Business Ethics")),
        StudentSubjectOutline("Literature", "Languages & Humanities", listOf("Literary Devices", "Poetry Analysis", "Prose & Drama", "Critical Appreciation"))
    )

    val ALL_SUBJECTS: List<String> = SUBJECT_OUTLINES.map { it.subject }

    val EXPLANATION_LANGUAGES: List<String> = listOf(
        "Auto (Match My Message)",
        "English",
        "Urdu (اردو)",
        "Roman Urdu",
        "Pashto (پښتو)",
        "Arabic (العربية)",
        "Hindi (हिन्दी)",
        "Persian (فارسی)"
    ) + SupportedLanguages.ALL.map { it.displayName }.filter {
        it !in setOf("English", "Urdu", "Pashto", "Arabic", "Hindi", "Persian (Farsi)")
    }
}
