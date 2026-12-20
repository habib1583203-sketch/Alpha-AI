package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.aistudio.alphaai.phrone.BuildConfig
import com.aistudio.alphaai.phrone.R
import com.example.data.local.AlphaDatabase
import com.example.data.repository.AiRepository
import com.example.data.repository.StudentAiService
import com.example.util.AppCheckProviderKind
import com.example.util.configureAppCheck
import com.example.util.configureAppCheckWithResult
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.ai.ai
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FirebaseInitializationTest {

    @Before
    fun setUp() {
        AlphaDatabase.resetInstanceForTesting()
    }

    @After
    fun tearDown() {
        AlphaDatabase.resetInstanceForTesting()
        FirebaseApp.clearInstancesForTest()
    }

    @Test
    fun firebaseOptionsFromResourcesArePresentForPackage() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("com.aistudio.alphaai.phrone", context.packageName)

        val expectedAppId = context.getString(R.string.google_app_id)
        val expectedProjectId = context.getString(R.string.project_id)
        val expectedApiKey = context.getString(R.string.google_api_key)

        val options = FirebaseOptions.fromResource(context)
        assertNotNull("FirebaseOptions.fromResource must resolve google_app_id from google-services.json", options)
        assertTrue("google_app_id must not be blank", expectedAppId.isNotBlank())
        assertTrue("project_id must not be blank", expectedProjectId.isNotBlank())
        assertTrue("google_api_key must not be blank", expectedApiKey.isNotBlank())
        assertEquals(expectedAppId, options?.applicationId)
        assertEquals(expectedProjectId, options?.projectId)
        assertEquals(expectedApiKey, options?.apiKey)
    }

    @Test
    fun configureAppCheckInitializesFirebaseAndAiLogic() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        configureAppCheck(context, Intent())

        val apps = FirebaseApp.getApps(context)
        assertFalse("FirebaseApp should be initialized", apps.isEmpty())
        assertNotNull(FirebaseApp.getInstance())
        assertNotNull(Firebase.ai.generativeModel("gemini-4-hydrogen"))
    }

    @Test
    fun ensureFirebaseInitializedReinitializesDefaultAppIfCleared() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        FirebaseApp.clearInstancesForTest()
        assertTrue(FirebaseApp.getApps(context).isEmpty())

        assertTrue(ensureFirebaseInitialized(context))
        assertFalse(FirebaseApp.getApps(context).isEmpty())
        assertNotNull(FirebaseApp.getInstance())
        assertNotNull(AiRepository(context))
        assertNotNull(StudentAiService(context))
    }

    @Test
    fun mainActivityLaunchInitializesDefaultFirebaseApp() {
        val controller = Robolectric.buildActivity(com.aistudio.alphaai.phrone.MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertFalse(FirebaseApp.getApps(activity).isEmpty())
            assertNotNull(Firebase.ai.generativeModel("gemini-4-hydrogen"))
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun configureAppCheck_debugAndReleaseProviderSelectionIsStrict() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertTrue("Unit test suite runs against debug variant", BuildConfig.DEBUG)

        // 1. Recaptcha site key resource is present for Release builds
        val recaptchaResId = context.resources.getIdentifier("recaptcha_site_key", "string", context.packageName)
        assertTrue("recaptcha_site_key resource must exist for release App Check", recaptchaResId != 0)
        assertTrue("recaptcha_site_key must not be blank", context.getString(recaptchaResId).isNotBlank())

        // 2. Debug branch selects Debug provider
        val debugStatus = configureAppCheckWithResult(context, Intent(), allowDebugProvider = true)
        assertTrue(debugStatus.firebaseInitialized)
        assertTrue(debugStatus.isDebugBuildEffective)
        assertEquals(AppCheckProviderKind.DEBUG, debugStatus.providerKind)

        // 3. Release gate (allowDebugProvider = false) NEVER selects DEBUG provider and NEVER persists intent debug token
        FirebaseApp.clearInstancesForTest()
        assertTrue(ensureFirebaseInitialized(context))
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val debugStore = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store.$persistenceKey",
            Context.MODE_PRIVATE
        )
        debugStore.edit().clear().commit()

        val forgedIntent = Intent().putExtra("FIREBASE_APPCHECK_DEBUG_TOKEN", "forged-release-debug-token-0000")
        val releaseStatus = configureAppCheckWithResult(context, forgedIntent, allowDebugProvider = false)
        assertTrue(releaseStatus.firebaseInitialized)
        assertFalse(releaseStatus.isDebugBuildEffective)
        assertTrue(releaseStatus.recaptchaSiteKeyPresent)
        assertFalse(
            "Release App Check branch must NEVER install Debug provider",
            releaseStatus.providerKind == AppCheckProviderKind.DEBUG
        )
        assertEquals(
            "Release App Check branch must NEVER consume debug token Intent extra",
            null,
            debugStore.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null)
        )
    }
}
