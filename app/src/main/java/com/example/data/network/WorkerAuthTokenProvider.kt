package com.example.data.network

import android.content.Context
import android.util.Log
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

data class WorkerAuthTokens(
    val firebaseIdToken: String,
    val appCheckToken: String,
    val isLimitedUseAppCheck: Boolean
)

sealed interface WorkerAuthTokenResult {
    data class Available(val tokens: WorkerAuthTokens) : WorkerAuthTokenResult
    data class NotSignedIn(val reason: String) : WorkerAuthTokenResult
    data class TokenError(val reason: String) : WorkerAuthTokenResult
}

interface WorkerAuthTokenProvider {
    fun isUserSignedIn(): Boolean

    suspend fun acquireTokens(
        forceRefreshIdToken: Boolean = false,
        preferLimitedUseAppCheck: Boolean = false,
        requireLimitedUseAppCheck: Boolean = false
    ): WorkerAuthTokenResult
}

/**
 * Production token provider backed by Firebase Auth and Firebase App Check.
 * Never caches limited-use App Check tokens and always mints a fresh pair on 401 retry.
 */
class FirebaseWorkerAuthTokenProvider(context: Context) : WorkerAuthTokenProvider {
    private val appContext = context.applicationContext ?: context

    override fun isUserSignedIn(): Boolean {
        if (!ensureFirebaseInitialized(appContext)) return false
        return runCatching { FirebaseAuth.getInstance().currentUser != null }.getOrDefault(false)
    }

    override suspend fun acquireTokens(
        forceRefreshIdToken: Boolean,
        preferLimitedUseAppCheck: Boolean,
        requireLimitedUseAppCheck: Boolean
    ): WorkerAuthTokenResult {
        if (!ensureFirebaseInitialized(appContext)) {
            return WorkerAuthTokenResult.TokenError(
                "Firebase is not initialized in this runtime."
            )
        }
        val currentUser = try {
            FirebaseAuth.getInstance().currentUser
        } catch (e: Exception) {
            return WorkerAuthTokenResult.TokenError(
                e.localizedMessage ?: "Firebase Auth is unavailable."
            )
        } ?: return WorkerAuthTokenResult.NotSignedIn(
            "Sign in with Google to authenticate Cloudflare Worker requests."
        )

        val idToken = try {
            currentUser.getIdToken(forceRefreshIdToken).await().token?.trim().orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire Firebase ID token: ${e.message}")
            return WorkerAuthTokenResult.TokenError(
                e.localizedMessage ?: "Could not obtain Firebase ID token."
            )
        }
        if (idToken.isBlank()) {
            return WorkerAuthTokenResult.TokenError("Firebase returned an empty ID token.")
        }

        val appCheck = try {
            FirebaseAppCheck.getInstance()
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseAppCheck unavailable: ${e.message}")
            return WorkerAuthTokenResult.TokenError(
                e.localizedMessage ?: "Firebase App Check is not initialized."
            )
        }

        var usedLimitedUse = false
        var appCheckToken = ""

        if (requireLimitedUseAppCheck || preferLimitedUseAppCheck) {
            try {
                val limitedResult = appCheck.limitedUseAppCheckToken.await()
                val candidate = limitedResult.token.trim()
                if (candidate.isNotBlank()) {
                    appCheckToken = candidate
                    usedLimitedUse = true
                } else if (requireLimitedUseAppCheck) {
                    return WorkerAuthTokenResult.TokenError(
                        "Limited-use Firebase App Check token returned empty; refusing standard token fallback."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requireLimitedUseAppCheck) {
                    Log.w(TAG, "Limited-use App Check token failed for protected endpoint: ${e.message}")
                    return WorkerAuthTokenResult.TokenError(
                        e.localizedMessage
                            ?: "Could not obtain a limited-use Firebase App Check token for this protected image request."
                    )
                }
                Log.d(TAG, "Limited-use App Check token unavailable, falling back to standard token: ${e.message}")
            }
        }

        if (appCheckToken.isBlank()) {
            appCheckToken = try {
                appCheck.getAppCheckToken(forceRefreshIdToken).await().token.trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to obtain App Check token: ${e.message}")
                return WorkerAuthTokenResult.TokenError(
                    e.localizedMessage ?: "Could not obtain Firebase App Check token."
                )
            }
        }

        if (appCheckToken.isBlank()) {
            return WorkerAuthTokenResult.TokenError("Firebase App Check returned an empty token.")
        }

        return WorkerAuthTokenResult.Available(
            WorkerAuthTokens(
                firebaseIdToken = idToken,
                appCheckToken = appCheckToken,
                isLimitedUseAppCheck = usedLimitedUse
            )
        )
    }

    companion object {
        private const val TAG = "FirebaseWorkerAuth"
    }
}
