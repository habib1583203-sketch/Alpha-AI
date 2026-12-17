package com.example.util

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class PasswordValidationResult(
    val isValid: Boolean,
    val errorMessage: String? = null
)

data class HashedPasswordPayload(
    val hashHex: String,
    val saltHex: String,
    val algorithm: String = PasswordSecurityHelper.ALGORITHM_PBKDF2
)

object PasswordSecurityHelper {
    const val ALGORITHM_PBKDF2 = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16

    // SHA-256 digest of the temporary one-time initial setup PIN so no plaintext PIN literal exists in code.
    private const val INITIAL_SETUP_PIN_SHA256 =
        "136040f6ccedf6eee620407451ceefe7c93172d4386a0099758eff8e7ef1bbfe"

    private val secureRandom = SecureRandom()

    fun verifyInitialSetupPin(inputPin: String): Boolean {
        val trimmed = inputPin.trim()
        if (trimmed.isEmpty()) return false
        val actualDigest = sha256Bytes(trimmed.toByteArray(Charsets.UTF_8))
        val expectedDigest = hexToBytes(INITIAL_SETUP_PIN_SHA256)
        return MessageDigest.isEqual(actualDigest, expectedDigest)
    }

    fun validateStrongPassword(password: String): PasswordValidationResult {
        if (password.length < 10) {
            return PasswordValidationResult(
                isValid = false,
                errorMessage = "Password must be at least 10 characters long."
            )
        }
        if (verifyInitialSetupPin(password) || password.all { it.isDigit() }) {
            return PasswordValidationResult(
                isValid = false,
                errorMessage = "Do not use a numeric PIN as a permanent password."
            )
        }
        val hasUpper = password.any { it.isUpperCase() }
        val hasLower = password.any { it.isLowerCase() }
        val hasDigit = password.any { it.isDigit() }
        val hasSymbol = password.any { !it.isLetterOrDigit() }

        if (!hasUpper || !hasLower || !hasDigit || !hasSymbol) {
            return PasswordValidationResult(
                isValid = false,
                errorMessage = "Include uppercase, lowercase, a number, and a special symbol."
            )
        }
        val weakWords = listOf("password", "alphaai123", "qwerty", "123456")
        if (weakWords.any { password.lowercase().contains(it) }) {
            return PasswordValidationResult(
                isValid = false,
                errorMessage = "Choose a stronger passphrase without common predictable sequences."
            )
        }
        return PasswordValidationResult(isValid = true)
    }

    fun hashPassword(password: String): HashedPasswordPayload {
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        val derived = derivePbkdf2(password, salt)
        return HashedPasswordPayload(
            hashHex = bytesToHex(derived),
            saltHex = bytesToHex(salt),
            algorithm = ALGORITHM_PBKDF2
        )
    }

    fun verifyPassword(
        candidate: String,
        storedHashHex: String,
        storedSaltHex: String
    ): Boolean {
        if (candidate.isEmpty() || storedHashHex.isBlank() || storedSaltHex.isBlank()) {
            return false
        }
        val saltBytes = runCatching { hexToBytes(storedSaltHex) }.getOrNull() ?: return false
        val expectedBytes = runCatching { hexToBytes(storedHashHex) }.getOrNull() ?: return false
        if (saltBytes.isEmpty() || expectedBytes.isEmpty()) return false
        val actualBytes = derivePbkdf2(candidate, saltBytes)
        return MessageDigest.isEqual(actualBytes, expectedBytes)
    }

    private fun derivePbkdf2(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(ALGORITHM_PBKDF2)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun sha256Bytes(bytes: ByteArray): ByteArray {
        return MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex length" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val high = Character.digit(clean[i * 2], 16)
            val low = Character.digit(clean[i * 2 + 1], 16)
            require(high >= 0 && low >= 0) { "Invalid hex character" }
            out[i] = ((high shl 4) or low).toByte()
        }
        return out
    }
}
