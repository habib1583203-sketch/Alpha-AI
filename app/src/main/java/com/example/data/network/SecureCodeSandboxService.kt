package com.example.data.network

import android.util.Log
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
    val isExecuted: Boolean
)

object SecureCodeSandboxService {
    private const val TAG = "SecureCodeSandbox"

    suspend fun executeCode(language: String, code: String): Result<CodeExecutionResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanLang = language.trim().lowercase()
            val cleanCode = code.trim()
            if (cleanCode.isBlank()) {
                return@runCatching CodeExecutionResult("", "Code is empty.", -1, false)
            }

            // Using Piston API (public open sandboxed code execution engine)
            val url = URL("https://emkc.org/api/v2/piston/execute")
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.doOutput = true

            val langMap = mapOf(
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
                "php" to "php",
                "sql" to "sqlite3",
                "ruby" to "ruby",
                "rust" to "rust"
            )

            val pistonLang = langMap[cleanLang] ?: cleanLang
            val pistonVersion = when (pistonLang) {
                "python" -> "3.10.0"
                "javascript" -> "18.15.0"
                "typescript" -> "5.0.3"
                "java" -> "15.0.2"
                "kotlin" -> "1.8.20"
                "cpp" -> "10.2.0"
                "c" -> "10.2.0"
                "php" -> "8.2.3"
                "sqlite3" -> "3.36.0"
                "ruby" -> "3.2.0"
                "rust" -> "1.68.2"
                else -> "*"
            }

            val jsonBody = JSONObject().apply {
                put("language", pistonLang)
                put("version", pistonVersion)
                put("files", org.json.JSONArray().put(JSONObject().put("content", cleanCode)))
            }

            OutputStreamWriter(connection.outputStream).use { it.write(jsonBody.toString()) }

            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                return@runCatching CodeExecutionResult(
                    output = "",
                    error = "Sandbox HTTP error code $responseCode. Ensure internet is enabled.",
                    exitCode = responseCode,
                    isExecuted = false
                )
            }

            val responseStr = connection.inputStream.bufferedReader().use(BufferedReader::readText)
            val resObj = JSONObject(responseStr)
            val runObj = resObj.optJSONObject("run") ?: resObj

            val stdout = runObj.optString("stdout", "")
            val stderr = runObj.optString("stderr", "")
            val codeOut = runObj.optInt("code", 0)
            val outputCombined = runObj.optString("output", stdout.ifBlank { stderr })

            CodeExecutionResult(
                output = outputCombined.ifBlank { stdout },
                error = stderr.takeIf { it.isNotBlank() },
                exitCode = codeOut,
                isExecuted = true
            )
        }.onFailure { e ->
            Log.e(TAG, "Secure code sandbox execution failed", e)
        }
    }
}
