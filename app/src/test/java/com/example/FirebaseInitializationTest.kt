package com.example

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.repository.AiRepository
import com.example.data.repository.StudentAiService
import com.example.util.configureAppCheck
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.ai.ai
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FirebaseInitializationTest {

    @Test
    fun firebaseOptionsFromResourcesArePresentForPackage() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("com.aistudio.alphaai.phrone", context.packageName)

        val options = FirebaseOptions.fromResource(context)
        assertNotNull("FirebaseOptions.fromResource must resolve google_app_id from google-services.json", options)
        assertEquals("1:357860242935:android:85d849c1c9b82c4a706af2", options?.applicationId)
        assertEquals("gen-lang-client-0640735706", options?.projectId)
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
        val activity = controller.get()
        assertFalse(FirebaseApp.getApps(activity).isEmpty())
        assertNotNull(Firebase.ai.generativeModel("gemini-4-hydrogen"))
    }
}
