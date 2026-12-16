package com.example.data.network

import android.util.Log
import com.aistudio.alphaai.phrone.BuildConfig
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
    val timedOut: Boolean = false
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
        "c++" to "cpp",
        "cpp" to "cpp",
        "c" to "c",
        "go" to "go",
        "golang" to "go",
        "rust" to "rust",
        "ruby" to "ruby",
        "php" to "php",
        "sql" to "sql"
    )

    private fun sanitizeSecret(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank() ||
            trimmed.equals("UNCONFIGURED", ignoreCase = true) ||
            trimmed.equals("NONE", ignoreCase = true) ||
            trimmed.startsWith("MY_", ignoreCase = true)
        ) {
            return ""
        }
        return trimmed
    }

    fun currentConfigFromBuild(): SandboxConfig {
        return SandboxConfig(
            endpointUrl = sanitizeSecret(BuildConfig.CODE_SANDBOX_URL),
            bearerToken = sanitizeSecret(BuildConfig.CODE_SANDBOX_TOKEN)
        )
    }

    suspend fun executeCode(language: String, code: String): Result<CodeExecutionResult> {
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) {
            return Result.success(CodeExecutionResult("", "Code is empty.", -1, false))
        }

        return when (val outcome = executeCodeDetailed(language, cleanCode, currentConfigFromBuild())) {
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
        config: SandboxConfig = currentConfigFromBuild()
    ): CodeSandboxOutcome = withContext(Dispatchers.IO) {
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) {
            return@withContext CodeSandboxOutcome.Rejected("Code is empty.")
        }
        if (cleanCode.length > MAX_CODE_CHARS) {
            return@withContext CodeSandboxOutcome.Rejected(
                "Code exceeds sandbox limit of $MAX_CODE_CHARS characters."
            )
        }

        val normalizedLang = SUPPORTED_LANGUAGES[language.trim().lowercase()]
            ?: return@withContext CodeSandboxOutcome.Rejected(
                "Unsupported sandbox language '$language'. Supported: ${SUPPORTED_LANGUAGES.values.distinct().sorted().joinToString(", ")}."
            )

        val endpoint = config.endpointUrl.trim()
        if (endpoint.isBlank()) {
            return@withContext CodeSandboxOutcome.Unconfigured(
                "Isolated code sandbox backend is not configured. Deploy the self-hosted container sandbox (see docs/WEB_SEARCH_AND_SANDBOX_SETUP.md) and set CODE_SANDBOX_URL & CODE_SANDBOX_TOKEN in AI Studio Secrets / .env."
            )
        }

        val parsedUrl = try {
            URL(endpoint)
        } catch (_: Exception) {
            return@withContext CodeSandboxOutcome.Rejected("Invalid CODE_SANDBOX_URL format.")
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
            timedOut = timedOut
        )
    }
}
