package com.example.util

import android.content.Context
import android.content.Intent
import android.util.Log
import com.aistudio.alphaai.phrone.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

@Volatile
private var cachedAppContext: Context? = null

@Synchronized
fun ensureFirebaseInitialized(context: Context? = null): Boolean {
    val resolvedContext = context?.applicationContext ?: context ?: cachedAppContext
    if (resolvedContext == null) {
        return try {
            FirebaseApp.getInstance()
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    cachedAppContext = resolvedContext

    if (FirebaseApp.getApps(resolvedContext).isNotEmpty()) {
        return true
    }

    // 1. Standard google-services resource initialization
    val defaultInit = try {
        FirebaseApp.initializeApp(resolvedContext)
    } catch (e: Exception) {
        Log.e(TAG, "Standard FirebaseApp.initializeApp threw an error", e)
        null
    }
    if (defaultInit != null || FirebaseApp.getApps(resolvedContext).isNotEmpty()) {
        return true
    }

    // 2. Direct package resource fallback in case StringResourceValueReader fails to resolve package
    val fallbackOptions = buildFirebaseOptionsFromPackageResources(resolvedContext)
    if (fallbackOptions != null) {
        return try {
            FirebaseApp.initializeApp(resolvedContext, fallbackOptions)
            Log.d(TAG, "Initialized FirebaseApp via direct package resource fallback.")
            true
        } catch (e: IllegalStateException) {
            // Already initialized concurrently
            FirebaseApp.getApps(resolvedContext).isNotEmpty()
        } catch (e: Exception) {
            Log.e(TAG, "Fallback FirebaseApp.initializeApp(context, options) failed", e)
            false
        }
    }

    Log.e(
        TAG,
        "FirebaseApp could not initialize because google_app_id / google_api_key resources are missing in ${resolvedContext.packageName}. Ensure app/google-services.json is included at build time."
    )
    return false
}

private fun buildFirebaseOptionsFromPackageResources(context: Context): FirebaseOptions? {
    fun readStringResource(name: String): String? {
        val id = context.resources.getIdentifier(name, "string", context.packageName)
        if (id == 0) return null
        return context.getString(id).takeIf { it.isNotBlank() }
    }

    val appId = readStringResource("google_app_id") ?: return null
    val apiKey = readStringResource("google_api_key") ?: return null
    val builder = FirebaseOptions.Builder()
        .setApplicationId(appId)
        .setApiKey(apiKey)

    readStringResource("project_id")?.let { builder.setProjectId(it) }
    readStringResource("gcm_defaultSenderId")?.let { builder.setGcmSenderId(it) }
    readStringResource("google_storage_bucket")?.let { builder.setStorageBucket(it) }
    readStringResource("firebase_database_url")?.let { builder.setDatabaseUrl(it) }
    readStringResource("ga_trackingId")?.let { builder.setGaTrackingId(it) }

    return builder.build()
}

internal enum class AppCheckProviderKind {
    DEBUG,
    RECAPTCHA_ENTERPRISE,
    UNCONFIGURED
}

internal data class AppCheckConfigurationResult(
    val firebaseInitialized: Boolean,
    val providerKind: AppCheckProviderKind,
    val isDebugBuildEffective: Boolean,
    val recaptchaSiteKeyPresent: Boolean
)

fun configureAppCheck(context: Context, intent: Intent?) {
    configureAppCheckWithResult(context, intent, BuildConfig.DEBUG)
}

internal fun configureAppCheckWithResult(
    context: Context,
    intent: Intent?,
    allowDebugProvider: Boolean = BuildConfig.DEBUG
): AppCheckConfigurationResult {
    val useDebugProvider = BuildConfig.DEBUG && allowDebugProvider
    return try {
        // 1. Ensure FirebaseApp is initialized before accessing FirebaseApp or FirebaseAppCheck
        if (!ensureFirebaseInitialized(context)) {
            Log.e(TAG, "Skipping App Check setup: default FirebaseApp is not initialized.")
            return AppCheckConfigurationResult(
                firebaseInitialized = false,
                providerKind = AppCheckProviderKind.UNCONFIGURED,
                isDebugBuildEffective = useDebugProvider,
                recaptchaSiteKeyPresent = false
            )
        }

        if (BuildConfig.DEBUG && useDebugProvider) {
            // 2. Debug only: Read debug token from Intent extra (never active in release builds)
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // CRITICAL: MUST use commit() instead of apply() so the secret is written
                // synchronously before DebugAppCheckProviderFactory reads it.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
            AppCheckConfigurationResult(
                firebaseInitialized = true,
                providerKind = AppCheckProviderKind.DEBUG,
                isDebugBuildEffective = true,
                recaptchaSiteKeyPresent = false
            )
        } else {
            // 3. Release: Look up recaptcha_site_key safely without throwing Resources.NotFoundException
            val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
            if (resId != 0) {
                val siteKey = context.getString(resId)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                    AppCheckConfigurationResult(
                        firebaseInitialized = true,
                        providerKind = AppCheckProviderKind.RECAPTCHA_ENTERPRISE,
                        isDebugBuildEffective = false,
                        recaptchaSiteKeyPresent = true
                    )
                } else {
                    Log.e(TAG, "recaptcha_site_key resource string is blank.")
                    AppCheckConfigurationResult(
                        firebaseInitialized = true,
                        providerKind = AppCheckProviderKind.UNCONFIGURED,
                        isDebugBuildEffective = false,
                        recaptchaSiteKeyPresent = false
                    )
                }
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found in package.")
                AppCheckConfigurationResult(
                    firebaseInitialized = true,
                    providerKind = AppCheckProviderKind.UNCONFIGURED,
                    isDebugBuildEffective = false,
                    recaptchaSiteKeyPresent = false
                )
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
        val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
        val hasKey = resId != 0 && runCatching { context.getString(resId).isNotBlank() }.getOrDefault(false)
        AppCheckConfigurationResult(
            firebaseInitialized = FirebaseApp.getApps(context).isNotEmpty(),
            providerKind = AppCheckProviderKind.UNCONFIGURED,
            isDebugBuildEffective = useDebugProvider,
            recaptchaSiteKeyPresent = hasKey
        )
    }
}
