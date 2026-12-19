package com.example.util

import com.example.model.DiagnosticCategory
import com.example.model.SystemHealthCommand

/**
 * Parses authorized Admin natural-language commands for System Self-Inspection & Health Check.
 * Returns null for ordinary chat messages so normal conversations are never intercepted.
 */
object SystemHealthCommandParser {

    val QUICK_COMMANDS: List<SystemHealthCommand> = listOf(
        SystemHealthCommand(DiagnosticCategory.FULL_REPORT, "Check complete system", "Check your complete system."),
        SystemHealthCommand(DiagnosticCategory.ERRORS, "Find all errors", "Find all errors in your project."),
        SystemHealthCommand(DiagnosticCategory.DATABASE, "Check database", "Check your database."),
        SystemHealthCommand(DiagnosticCategory.API, "Check APIs", "Check your APIs."),
        SystemHealthCommand(DiagnosticCategory.SECURITY, "Check security", "Check your security."),
        SystemHealthCommand(DiagnosticCategory.FEATURES, "Check features", "Check which features are working."),
        SystemHealthCommand(DiagnosticCategory.TESTING, "Run health test", "Run a complete health test."),
        SystemHealthCommand(DiagnosticCategory.FULL_REPORT, "Prepare report", "Prepare a system health report.")
    )

    fun parse(rawInput: String): SystemHealthCommand? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase().replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        // Explicit full report / complete system commands
        if (matchesAny(
                lower,
                "prepare a system health report",
                "prepare system health report",
                "generate system health report",
                "system health report",
                "full diagnostic report",
                "health check report"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.FULL_REPORT, "Prepare Health Report", trimmed)
        }

        if (matchesAny(
                lower,
                "check your complete system",
                "check complete system",
                "inspect your complete system",
                "complete system check",
                "full system check",
                "system self inspection",
                "check your whole system"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.FULL_REPORT, "Check Complete System", trimmed)
        }

        if (matchesAny(
                lower,
                "run a complete health test",
                "run complete health test",
                "run health test",
                "run system tests",
                "run self test",
                "run all health tests",
                "run diagnostic tests"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.TESTING, "Run Health Tests", trimmed)
        }

        if (matchesAny(
                lower,
                "find all errors in your project",
                "find all errors",
                "find project errors",
                "check for errors",
                "check project errors",
                "scan for bugs",
                "find bugs in your project"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.ERRORS, "Find Project Errors", trimmed)
        }

        if (matchesAny(
                lower,
                "check your database",
                "check database",
                "database health",
                "inspect database",
                "check room database",
                "check firestore database"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.DATABASE, "Check Database", trimmed)
        }

        if (matchesAny(
                lower,
                "check your apis",
                "check your api",
                "check apis",
                "api health",
                "inspect apis",
                "check api connectivity",
                "check network services"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.API, "Check APIs", trimmed)
        }

        if (matchesAny(
                lower,
                "check your security",
                "check security",
                "security inspection",
                "security audit",
                "inspect security",
                "check permissions and security"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.SECURITY, "Check Security", trimmed)
        }

        if (matchesAny(
                lower,
                "check which features are working",
                "which features are working",
                "check feature health",
                "check features",
                "feature status",
                "list working features"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.FEATURES, "Check Feature Health", trimmed)
        }

        if (matchesAny(
                lower,
                "inspect your architecture",
                "check project architecture",
                "inspect project structure",
                "check project files"
            )
        ) {
            return SystemHealthCommand(DiagnosticCategory.PROJECT, "Project Architecture", trimmed)
        }

        return null
    }

    private fun matchesAny(normalized: String, vararg phrases: String): Boolean {
        return phrases.any { phrase ->
            normalized == phrase || normalized.startsWith("$phrase ") || normalized.contains(" $phrase ") || normalized.endsWith(" $phrase")
        }
    }
}
