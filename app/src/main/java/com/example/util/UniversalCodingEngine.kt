package com.example.util

import com.example.data.network.SecureCodeSandboxService

data class CodingLanguageSpec(
    val id: String,
    val displayName: String,
    val primaryExtension: String,
    val aliases: List<String>,
    val supportsGeneration: Boolean = true,
    val supportsExplanation: Boolean = true,
    val supportsDebugging: Boolean = true,
    val supportsErrorCorrection: Boolean = true,
    val supportsConversion: Boolean = true,
    val supportsMultiFileProjects: Boolean = true,
    val supportsSyntaxCheck: Boolean = true,
    val supportsHtmlLivePreview: Boolean = false,
    val executionModelNote: String
)

enum class CodingTaskKind(val label: String) {
    GENERATE("Code Generation"),
    EXPLAIN("Code Explanation"),
    DEBUG("Debugging & Root Cause"),
    FIX_ERROR("Error Correction"),
    CONVERT("Language Conversion"),
    MULTI_FILE_PROJECT("Multi-File Project Creation"),
    SYNTAX_CHECK("Static Syntax & Structure Check")
}

data class SyntaxIssue(
    val line: Int,
    val severity: String, // "ERROR" or "WARNING"
    val message: String
)

data class SyntaxCheckReport(
    val language: CodingLanguageSpec,
    val isSyntacticallyClean: Boolean,
    val issues: List<SyntaxIssue>,
    val summary: String,
    val remoteExecutionAvailable: Boolean
)

data class CodeConversionRequest(
    val sourceLanguage: CodingLanguageSpec?,
    val targetLanguage: CodingLanguageSpec
)

/**
 * System 6 — Universal Coding Engine supporting all 16 core languages:
 * Python, Kotlin, Java, JavaScript, TypeScript, HTML, CSS, C, C++, C#, PHP, Go, Rust, SQL, Dart, Swift.
 */
object UniversalCodingEngine {

    val SUPPORTED_LANGUAGES: List<CodingLanguageSpec> = listOf(
        CodingLanguageSpec(
            id = "python",
            displayName = "Python",
            primaryExtension = "py",
            aliases = listOf("python", "python3", "py"),
            executionModelNote = "Remote isolated sandbox required for runtime execution."
        ),
        CodingLanguageSpec(
            id = "kotlin",
            displayName = "Kotlin",
            primaryExtension = "kt",
            aliases = listOf("kotlin", "kt", "kts"),
            executionModelNote = "Remote isolated sandbox required for runtime execution."
        ),
        CodingLanguageSpec(
            id = "java",
            displayName = "Java",
            primaryExtension = "java",
            aliases = listOf("java"),
            executionModelNote = "Remote isolated sandbox required for compilation/execution."
        ),
        CodingLanguageSpec(
            id = "javascript",
            displayName = "JavaScript",
            primaryExtension = "js",
            aliases = listOf("javascript", "js", "node", "nodejs"),
            executionModelNote = "Remote isolated sandbox required for Node/JS runtime execution."
        ),
        CodingLanguageSpec(
            id = "typescript",
            displayName = "TypeScript",
            primaryExtension = "ts",
            aliases = listOf("typescript", "ts", "tsx"),
            executionModelNote = "Remote isolated sandbox required for TypeScript compilation/execution."
        ),
        CodingLanguageSpec(
            id = "html",
            displayName = "HTML",
            primaryExtension = "html",
            aliases = listOf("html", "htm", "html5"),
            supportsHtmlLivePreview = true,
            executionModelNote = "Interactive browser/WebView preview supported; server scripts require sandbox."
        ),
        CodingLanguageSpec(
            id = "css",
            displayName = "CSS",
            primaryExtension = "css",
            aliases = listOf("css", "css3"),
            supportsHtmlLivePreview = true,
            executionModelNote = "Combined with HTML for live UI preview; not standalone server code."
        ),
        CodingLanguageSpec(
            id = "c",
            displayName = "C",
            primaryExtension = "c",
            aliases = listOf("c", "clang", "gcc"),
            executionModelNote = "Remote isolated sandbox required for C compilation & execution."
        ),
        CodingLanguageSpec(
            id = "cpp",
            displayName = "C++",
            primaryExtension = "cpp",
            aliases = listOf("c++", "cpp", "cxx", "cc", "hpp"),
            executionModelNote = "Remote isolated sandbox required for C++ compilation & execution."
        ),
        CodingLanguageSpec(
            id = "csharp",
            displayName = "C#",
            primaryExtension = "cs",
            aliases = listOf("c#", "csharp", "cs", "dotnet"),
            executionModelNote = "Remote isolated sandbox required for .NET C# execution."
        ),
        CodingLanguageSpec(
            id = "php",
            displayName = "PHP",
            primaryExtension = "php",
            aliases = listOf("php"),
            executionModelNote = "Remote isolated sandbox required for PHP runtime execution."
        ),
        CodingLanguageSpec(
            id = "go",
            displayName = "Go",
            primaryExtension = "go",
            aliases = listOf("go", "golang"),
            executionModelNote = "Remote isolated sandbox required for Go compilation & execution."
        ),
        CodingLanguageSpec(
            id = "rust",
            displayName = "Rust",
            primaryExtension = "rs",
            aliases = listOf("rust", "rs", "cargo"),
            executionModelNote = "Remote isolated sandbox required for Rust compilation & execution."
        ),
        CodingLanguageSpec(
            id = "sql",
            displayName = "SQL",
            primaryExtension = "sql",
            aliases = listOf("sql", "sqlite", "postgres", "postgresql", "mysql"),
            executionModelNote = "Remote isolated sandbox required for database query execution."
        ),
        CodingLanguageSpec(
            id = "dart",
            displayName = "Dart",
            primaryExtension = "dart",
            aliases = listOf("dart", "flutter"),
            executionModelNote = "Remote isolated sandbox required for Dart VM execution."
        ),
        CodingLanguageSpec(
            id = "swift",
            displayName = "Swift",
            primaryExtension = "swift",
            aliases = listOf("swift", "swiftui"),
            executionModelNote = "Remote isolated sandbox required for Swift compilation & execution."
        )
    )

    fun findLanguage(token: String?): CodingLanguageSpec? {
        if (token.isNullOrBlank()) return null
        val norm = token.trim().lowercase()
        return SUPPORTED_LANGUAGES.firstOrNull { spec ->
            spec.id == norm ||
                spec.displayName.lowercase() == norm ||
                spec.primaryExtension == norm ||
                spec.aliases.any { it == norm }
        }
    }

    fun detectLanguagesInPrompt(prompt: String): List<CodingLanguageSpec> {
        val lower = prompt.lowercase()
        val found = mutableListOf<CodingLanguageSpec>()

        // Exact multi-char punctuation languages first (c++, c#)
        if (Regex("(?<!\\w)c\\+\\+(?!\\w)|\\bcpp\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            findLanguage("cpp")?.let { found.add(it) }
        }
        if (Regex("(?<!\\w)c#(?!\\w)|\\bcsharp\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            findLanguage("csharp")?.let { found.add(it) }
        }

        val words = lower.split(Regex("[\\s,.;:!?()\\[\\]{}\"'`/\\\\]+")).filter { it.isNotBlank() }
        for (w in words) {
            val matched = when (w) {
                "c" -> {
                    // Only treat lone "c" as C language when prompt has coding cues
                    val hasCodingCue = lower.contains("code") || lower.contains("program") ||
                        lower.contains("convert") || lower.contains("syntax") ||
                        lower.contains("compile") || lower.contains("c language") ||
                        lower.contains("in c") || lower.contains("from c") || lower.contains("to c")
                    if (hasCodingCue) findLanguage("c") else null
                }
                else -> findLanguage(w)
            }
            if (matched != null && found.none { it.id == matched.id }) {
                found.add(matched)
            }
        }
        return found
    }

    fun detectConversionRequest(prompt: String): CodeConversionRequest? {
        val lower = prompt.lowercase()
        val asksConvert = lower.contains("convert") || lower.contains("rewrite") ||
            lower.contains("port ") || lower.contains("translate this code") ||
            lower.contains("migrate ")
        if (!asksConvert) return null

        val langs = detectLanguagesInPrompt(prompt)
        return when {
            langs.size >= 2 -> CodeConversionRequest(sourceLanguage = langs[0], targetLanguage = langs[1])
            langs.size == 1 -> CodeConversionRequest(sourceLanguage = null, targetLanguage = langs[0])
            else -> null
        }
    }

    fun detectCodingTaskKind(prompt: String): CodingTaskKind? {
        val lower = prompt.lowercase()
        val mentionedLangs = detectLanguagesInPrompt(prompt)
        val hasCodeFence = prompt.contains("```")
        val hasCodingVocabulary = hasCodeFence ||
            mentionedLangs.isNotEmpty() ||
            lower.contains("code") || lower.contains("function") || lower.contains("class ") ||
            lower.contains("algorithm") || lower.contains("script") || lower.contains("api") ||
            lower.contains("android app") || lower.contains("web app") || lower.contains("syntax") ||
            lower.contains("compile") || lower.contains("stack trace") || lower.contains("exception") ||
            lower.contains("bug") || lower.contains("debug")

        if (!hasCodingVocabulary) return null

        return when {
            detectConversionRequest(prompt) != null -> CodingTaskKind.CONVERT
            lower.contains("multi-file") || lower.contains("multifile") ||
                lower.contains("project structure") || lower.contains("create a project") ||
                lower.contains("build an android app") || lower.contains("starter project") ||
                lower.contains("scaffold") -> CodingTaskKind.MULTI_FILE_PROJECT
            lower.contains("check syntax") || lower.contains("syntax check") || lower.contains("validate syntax") ->
                CodingTaskKind.SYNTAX_CHECK
            lower.contains("fix") || lower.contains("correct this error") || lower.contains("patch") ->
                CodingTaskKind.FIX_ERROR
            lower.contains("debug") || lower.contains("why is this failing") || lower.contains("error") ||
                lower.contains("exception") || lower.contains("traceback") ->
                CodingTaskKind.DEBUG
            lower.contains("explain") || lower.contains("what does this code") || lower.contains("how does this work") ->
                CodingTaskKind.EXPLAIN
            else -> CodingTaskKind.GENERATE
        }
    }

    /**
     * Deterministic, zero-execution static syntax & structural validator across all 16 languages.
     * Respects string literals and comments to avoid false positives, checks delimiter balance,
     * unclosed quotes/comments, Python colon/indentation cues, HTML tag matching, and SQL structure.
     */
    fun checkSyntax(languageToken: String, code: String): SyntaxCheckReport {
        val spec = findLanguage(languageToken)
            ?: CodingLanguageSpec(
                id = languageToken.lowercase().ifBlank { "text" },
                displayName = languageToken.ifBlank { "Code" },
                primaryExtension = "txt",
                aliases = emptyList(),
                executionModelNote = "Unsupported or generic code block."
            )

        val trimmed = code.trim()
        val issues = mutableListOf<SyntaxIssue>()
        if (trimmed.isBlank()) {
            issues.add(SyntaxIssue(1, "ERROR", "Code snippet is empty."))
            return SyntaxCheckReport(
                language = spec,
                isSyntacticallyClean = false,
                issues = issues,
                summary = "Empty ${spec.displayName} snippet.",
                remoteExecutionAvailable = SecureCodeSandboxService.isAvailable()
            )
        }

        when (spec.id) {
            "html" -> checkHtmlStructure(trimmed, issues)
            "sql" -> checkSqlStructure(trimmed, issues)
            "python" -> checkDelimitersAndStrings(trimmed, supportsHashComment = true, supportsSlashComment = false, supportsTripleQuote = true, issues = issues)
                .also { checkPythonBlocks(trimmed, issues) }
            "php" -> {
                if (!trimmed.contains("<?php") && !trimmed.contains("<?=")) {
                    issues.add(SyntaxIssue(1, "WARNING", "PHP script does not include an opening `<?php` tag."))
                }
                checkDelimitersAndStrings(trimmed, supportsHashComment = true, supportsSlashComment = true, supportsTripleQuote = false, issues = issues)
            }
            "css" -> checkDelimitersAndStrings(trimmed, supportsHashComment = false, supportsSlashComment = true, supportsTripleQuote = false, issues = issues)
            else -> checkDelimitersAndStrings(trimmed, supportsHashComment = false, supportsSlashComment = true, supportsTripleQuote = (spec.id == "kotlin" || spec.id == "java" || spec.id == "swift" || spec.id == "dart"), issues = issues)
        }

        val errorCount = issues.count { it.severity == "ERROR" }
        val warningCount = issues.count { it.severity == "WARNING" }
        val clean = errorCount == 0
        val summary = when {
            clean && warningCount == 0 ->
                "${spec.displayName} static syntax & structure check passed (0 errors, 0 warnings)."
            clean ->
                "${spec.displayName} static check found 0 errors and $warningCount warning(s)."
            else ->
                "${spec.displayName} static check detected $errorCount syntax/structural error(s) and $warningCount warning(s)."
        }

        return SyntaxCheckReport(
            language = spec,
            isSyntacticallyClean = clean,
            issues = issues,
            summary = summary,
            remoteExecutionAvailable = SecureCodeSandboxService.isAvailable()
        )
    }

    private fun checkDelimitersAndStrings(
        code: String,
        supportsHashComment: Boolean,
        supportsSlashComment: Boolean,
        supportsTripleQuote: Boolean,
        issues: MutableList<SyntaxIssue>
    ) {
        data class OpenToken(val ch: Char, val line: Int)
        val stack = ArrayDeque<OpenToken>()
        val pairs = mapOf(')' to '(', ']' to '[', '}' to '{')
        val lines = code.lines()

        var inBlockComment = false
        var inDoubleQuote = false
        var inSingleQuote = false
        var inBacktick = false

        lines.forEachIndexed { lineIdx, rawLine ->
            val lineNum = lineIdx + 1
            var i = 0
            while (i < rawLine.length) {
                val ch = rawLine[i]
                val next = rawLine.getOrNull(i + 1)

                if (inBlockComment) {
                    if (ch == '*' && next == '/') {
                        inBlockComment = false
                        i += 2
                        continue
                    }
                    i++
                    continue
                }

                if (!inDoubleQuote && !inSingleQuote && !inBacktick) {
                    if (supportsSlashComment && ch == '/' && next == '/') break
                    if (supportsSlashComment && ch == '/' && next == '*') {
                        inBlockComment = true
                        i += 2
                        continue
                    }
                    if (supportsHashComment && ch == '#') break
                }

                if (ch == '\\' && (inDoubleQuote || inSingleQuote || inBacktick)) {
                    i += 2
                    continue
                }

                if (!inSingleQuote && !inBacktick && ch == '"') {
                    if (supportsTripleQuote && rawLine.startsWith("\"\"\"", i)) {
                        inDoubleQuote = !inDoubleQuote
                        i += 3
                        continue
                    }
                    inDoubleQuote = !inDoubleQuote
                    i++
                    continue
                }
                if (!inDoubleQuote && !inBacktick && ch == '\'') {
                    inSingleQuote = !inSingleQuote
                    i++
                    continue
                }
                if (!inDoubleQuote && !inSingleQuote && ch == '`') {
                    inBacktick = !inBacktick
                    i++
                    continue
                }

                if (!inDoubleQuote && !inSingleQuote && !inBacktick) {
                    if (ch == '(' || ch == '[' || ch == '{') {
                        stack.addLast(OpenToken(ch, lineNum))
                    } else if (ch == ')' || ch == ']' || ch == '}') {
                        val expected = pairs[ch]
                        if (stack.isEmpty()) {
                            issues.add(SyntaxIssue(lineNum, "ERROR", "Unmatched closing '$ch'."))
                        } else if (stack.last().ch != expected) {
                            val top = stack.removeLast()
                            issues.add(SyntaxIssue(lineNum, "ERROR", "Mismatched closing '$ch' (expected match for '${top.ch}' opened on line ${top.line})."))
                        } else {
                            stack.removeLast()
                        }
                    }
                }
                i++
            }
            if (!supportsTripleQuote && inDoubleQuote) {
                issues.add(SyntaxIssue(lineNum, "ERROR", "Unclosed double-quoted string literal."))
                inDoubleQuote = false
            }
            if (inSingleQuote) {
                issues.add(SyntaxIssue(lineNum, "ERROR", "Unclosed single-quoted literal."))
                inSingleQuote = false
            }
        }

        if (inBlockComment) {
            issues.add(SyntaxIssue(lines.size, "ERROR", "Unclosed block comment /* ... */."))
        }
        if (inDoubleQuote) {
            issues.add(SyntaxIssue(lines.size, "ERROR", "Unclosed string literal."))
        }
        if (inBacktick) {
            issues.add(SyntaxIssue(lines.size, "ERROR", "Unclosed template/backtick literal."))
        }
        while (stack.isNotEmpty()) {
            val unclosed = stack.removeLast()
            issues.add(SyntaxIssue(unclosed.line, "ERROR", "Unclosed '${unclosed.ch}' opened on line ${unclosed.line}."))
        }
    }

    private fun checkPythonBlocks(code: String, issues: MutableList<SyntaxIssue>) {
        val blockStartRegex = Regex("^\\s*(def|class|if|elif|else|for|while|try|except|finally|with|async\\s+def|async\\s+for|async\\s+with)\\b.*")
        val lines = code.lines()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
            if (blockStartRegex.matches(trimmed) &&
                !trimmed.endsWith(":") &&
                !trimmed.endsWith("\\") &&
                !trimmed.contains("#") &&
                !(trimmed.count { it == '(' } > trimmed.count { it == ')' })
            ) {
                issues.add(SyntaxIssue(idx + 1, "ERROR", "Missing trailing ':' on Python compound header: `$trimmed`."))
            }
            if (line.contains("\t") && line.startsWith(" ")) {
                issues.add(SyntaxIssue(idx + 1, "WARNING", "Mixed spaces and tabs in indentation."))
            }
        }
    }

    private fun checkHtmlStructure(html: String, issues: MutableList<SyntaxIssue>) {
        val voidTags = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr", "!doctype")
        val tagRegex = Regex("<(/?)([a-zA-Z!][a-zA-Z0-9:-]*)([^>]*)>")
        val stack = ArrayDeque<Pair<String, Int>>()

        tagRegex.findAll(html).forEach { match ->
            val isClosing = match.groupValues[1] == "/"
            val tagName = match.groupValues[2].lowercase()
            val attrs = match.groupValues[3]
            val lineNum = html.substring(0, match.range.first).count { it == '\n' } + 1

            if (tagName in voidTags || attrs.trim().endsWith("/")) return@forEach
            if (tagName == "script" || tagName == "style") return@forEach

            if (!isClosing) {
                stack.addLast(tagName to lineNum)
            } else {
                if (stack.isEmpty()) {
                    issues.add(SyntaxIssue(lineNum, "ERROR", "Unexpected closing </$tagName> tag with no matching opening tag."))
                } else if (stack.last().first != tagName) {
                    val expected = stack.removeLast()
                    issues.add(SyntaxIssue(lineNum, "ERROR", "Mismatched closing </$tagName>; expected </${expected.first}> (opened line ${expected.second})."))
                } else {
                    stack.removeLast()
                }
            }
        }

        while (stack.isNotEmpty()) {
            val (tag, lineNum) = stack.removeLast()
            issues.add(SyntaxIssue(lineNum, "WARNING", "Unclosed <$tag> tag opened on line $lineNum."))
        }
    }

    private fun checkSqlStructure(sql: String, issues: MutableList<SyntaxIssue>) {
        checkDelimitersAndStrings(sql, supportsHashComment = false, supportsSlashComment = true, supportsTripleQuote = false, issues = issues)
        val upper = sql.uppercase()
        val hasSqlKeyword = listOf("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "ALTER", "DROP", "WITH", "PRAGMA", "EXPLAIN").any {
            Regex("\\b$it\\b").containsMatchIn(upper)
        }
        if (!hasSqlKeyword) {
            issues.add(SyntaxIssue(1, "WARNING", "No standard SQL statement keyword (SELECT, INSERT, CREATE, etc.) detected."))
        }
        if (Regex("\\bSELECT\\b").containsMatchIn(upper) &&
            Regex("\\bWHERE\\b").containsMatchIn(upper) &&
            upper.substringAfter("WHERE").trim().isEmpty()
        ) {
            issues.add(SyntaxIssue(sql.lines().size, "ERROR", "Incomplete WHERE clause in SQL query."))
        }
    }

    fun buildCapabilitiesSummaryPromptNote(): String {
        val names = SUPPORTED_LANGUAGES.joinToString(", ") { it.displayName }
        val sandboxNote = if (SecureCodeSandboxService.isAvailable()) {
            "Remote isolated code execution is active."
        } else {
            "Remote isolated sandbox host is currently unconfigured; never pretend code was executed—provide static verification or copyable code honestly."
        }
        return "UNIVERSAL CODING ENGINE (16 Languages: $names): Support generation, explanation, debugging, error correction, cross-language conversion, multi-file project scaffolding, and syntax verification cleanly using fenced markdown blocks labeled with the exact language ID (e.g., ```kotlin, ```python, ```csharp, ```html). $sandboxNote"
    }
}
