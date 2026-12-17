package com.example.data.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class CodeExecutionResult(
    val output: String,
    val error: String?,
    val exitCode: Int,
    val isExecuted: Boolean,
    val durationMs: Long? = null,
    val timedOut: Boolean = false,
    val hasTests: Boolean = false,
    val testsPassed: Boolean? = null
)

data class CodeFixDiff(
    val language: String,
    val originalCode: String,
    val modifiedCode: String,
    val diagnosis: String,
    val unifiedDiff: String,
    val verificationStatus: String // "Generated Suggestion (Not Executed)" vs "Executed & Verified"
)

data class SandboxConfig(
    val endpointUrl: String = "",
    val bearerToken: String = "",
    val timeoutMs: Int = 5000
)

sealed interface CodeSandboxOutcome {
    data class Executed(val result: CodeExecutionResult) : CodeSandboxOutcome
    data class Unconfigured(val reason: String) : CodeSandboxOutcome
    data class Rejected(val reason: String) : CodeSandboxOutcome
    data class Failed(val reason: String) : CodeSandboxOutcome
}

object SecureCodeSandboxService {
    private const val TAG = "SecureCodeSandbox"
    private const val MAX_CODE_CHARS = 32_768
    private const val MAX_TEST_CHARS = 16_384
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 12000

    private val SUPPORTED_LANGUAGES = mapOf(
        "python" to "python",
        "py" to "python",
        "javascript" to "javascript",
        "js" to "javascript",
        "node" to "javascript",
        "typescript" to "typescript",
        "ts" to "typescript",
        "java" to "java",
        "kotlin" to "kotlin",
        "kt" to "kotlin",
        "html" to "html",
        "htm" to "html",
        "css" to "css",
        "c++" to "cpp",
        "cpp" to "cpp",
        "c" to "c",
        "c#" to "csharp",
        "csharp" to "csharp",
        "cs" to "csharp",
        "go" to "go",
        "golang" to "go",
        "rust" to "rust",
        "rs" to "rust",
        "php" to "php",
        "sql" to "sql",
        "dart" to "dart",
        "swift" to "swift"
    )

    fun currentConfigFromBuild(): SandboxConfig = SandboxConfig()

    fun isAvailable(config: SandboxConfig = currentConfigFromBuild()): Boolean {
        return config.endpointUrl.trim().isNotBlank()
    }

    fun buildUnifiedDiff(originalCode: String, modifiedCode: String): String {
        val oldLines = originalCode.lines()
        val newLines = modifiedCode.lines()
        val max = maxOf(oldLines.size, newLines.size)
        val out = StringBuilder()
        var changes = 0
        for (i in 0 until max) {
            val oldLine = oldLines.getOrNull(i)
            val newLine = newLines.getOrNull(i)
            if (oldLine == newLine) {
                if (oldLine != null) out.append("  ").append(oldLine).append("\n")
            } else {
                if (oldLine != null) {
                    out.append("- ").append(oldLine).append("\n")
                    changes++
                }
                if (newLine != null) {
                    out.append("+ ").append(newLine).append("\n")
                    changes++
                }
            }
        }
        return if (changes == 0) "(no changes detected between original and modified code)" else out.toString().trim()
    }

    fun createCodeFixDiff(
        language: String,
        originalCode: String,
        modifiedCode: String,
        diagnosis: String,
        executionResult: CodeExecutionResult? = null
    ): CodeFixDiff {
        val status = when {
            executionResult == null || !executionResult.isExecuted ->
                "AI-Generated Fix Suggestion (Not Executed — Remote Sandbox Awaiting External Hosting)"
            executionResult.exitCode == 0 && executionResult.testsPassed != false ->
                "Executed & Verified in Isolated Sandbox (Exit Code 0)"
            else ->
                "Executed with Errors in Sandbox (Exit Code ${executionResult.exitCode})"
        }
        return CodeFixDiff(
            language = language,
            originalCode = originalCode,
            modifiedCode = modifiedCode,
            diagnosis = diagnosis,
            unifiedDiff = buildUnifiedDiff(originalCode, modifiedCode),
            verificationStatus = status
        )
    }

    suspend fun executeCode(language: String, code: String): Result<CodeExecutionResult> {
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) {
            return Result.success(CodeExecutionResult("", "Code is empty.", -1, false))
        }

        return when (val outcome = executeCodeDetailed(language, cleanCode, currentConfigFromBuild(), testCode = "")) {
            is CodeSandboxOutcome.Executed -> Result.success(outcome.result)
            is CodeSandboxOutcome.Rejected -> Result.success(
                CodeExecutionResult("", outcome.reason, -1, false)
            )
            is CodeSandboxOutcome.Unconfigured -> Result.failure(IllegalStateException(outcome.reason))
            is CodeSandboxOutcome.Failed -> Result.failure(IllegalStateException(outcome.reason))
        }
    }

    suspend fun executeCodeDetailed(
        language: String,
        code: String,
        config: SandboxConfig = currentConfigFromBuild(),
        testCode: String = ""
    ): CodeSandboxOutcome = withContext(Dispatchers.IO) {
        val cleanCode = code.trim()
        val cleanTest = testCode.trim()
        if (cleanCode.isBlank()) {
            return@withContext CodeSandboxOutcome.Rejected("Code is empty.")
        }
        if (cleanCode.length > MAX_CODE_CHARS) {
            return@withContext CodeSandboxOutcome.Rejected(
                "Code exceeds sandbox limit of $MAX_CODE_CHARS characters."
            )
        }
        if (cleanTest.length > MAX_TEST_CHARS) {
            return@withContext CodeSandboxOutcome.Rejected(
                "Test suite exceeds sandbox limit of $MAX_TEST_CHARS characters."
            )
        }

        val normalizedLang = SUPPORTED_LANGUAGES[language.trim().lowercase()]
            ?: return@withContext CodeSandboxOutcome.Rejected(
                "Unsupported sandbox language '$language'. Supported: ${SUPPORTED_LANGUAGES.values.distinct().sorted().joinToString(", ")}."
            )

        val endpoint = config.endpointUrl.trim()
        if (endpoint.isBlank()) {
            return@withContext CodeSandboxOutcome.Unconfigured(
                "Remote code execution is awaiting external sandbox hosting (no sandbox URL is attached to this APK). Code was NOT executed."
            )
        }

        val parsedUrl = try {
            URL(endpoint)
        } catch (_: Exception) {
            return@withContext CodeSandboxOutcome.Rejected("Invalid sandbox URL format.")
        }

        val isLocalDebugHost = parsedUrl.host in setOf("localhost", "127.0.0.1", "10.0.2.2")
        if (!parsedUrl.protocol.equals("https", ignoreCase = true) && !isLocalDebugHost) {
            return@withContext CodeSandboxOutcome.Rejected(
                "Refusing insecure remote sandbox URL '${parsedUrl.protocol}'. Remote sandbox endpoints must use HTTPS."
            )
        }

        try {
            val connection = parsedUrl.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            if (config.bearerToken.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.bearerToken}")
            }
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true

            val payload = JSONObject().apply {
                put("language", normalizedLang)
                put("code", cleanCode)
                if (cleanTest.isNotBlank()) {
                    put("testCode", cleanTest)
                }
                put("timeoutMs", config.timeoutMs.coerceIn(500, 10000))
            }.toString()

            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload) }

            val responseCode = connection.responseCode
            val stream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()

            if (responseCode !in 200..299) {
                return@withContext CodeSandboxOutcome.Failed(
                    "Sandbox HTTP $responseCode: ${body.take(220).ifBlank { "Execution service returned an error." }}"
                )
            }

            CodeSandboxOutcome.Executed(parseExecutionResponse(body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Sandbox execution failed", e)
            CodeSandboxOutcome.Failed(e.localizedMessage ?: "Code sandbox request failed.")
        }
    }

    internal fun parseExecutionResponse(responseStr: String): CodeExecutionResult {
        val obj = JSONObject(responseStr)
        val stdout = obj.optString("stdout", "")
        val stderr = obj.optString("stderr", "")
        val exitCode = obj.optInt("exitCode", 0)
        val timedOut = obj.optBoolean("timedOut", false)
        val durationMs = if (obj.has("durationMs")) obj.optLong("durationMs") else null
        val hasTests = obj.optBoolean("hasTests", false)
        val testsPassed = if (obj.has("testsPassed") && !obj.isNull("testsPassed")) {
            obj.optBoolean("testsPassed")
        } else null

        val combinedError = when {
            timedOut -> stderr.ifBlank { "Execution timed out inside sandbox container." }
            stderr.isNotBlank() -> stderr
            else -> null
        }

        return CodeExecutionResult(
            output = stdout.ifBlank { if (combinedError == null) "(no output)" else "" },
            error = combinedError,
            exitCode = exitCode,
            isExecuted = true,
            durationMs = durationMs,
            timedOut = timedOut,
            hasTests = hasTests,
            testsPassed = testsPassed
        )
    }
}
