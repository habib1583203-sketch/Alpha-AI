package com.example

import com.example.data.repository.AiRepository
import com.example.data.repository.IntentType
import com.example.model.AppSettings
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun testIntentDetection() {
        val aiRepo = AiRepository()

        assertEquals(IntentType.TRANSLATION, aiRepo.detectIntent("Can you translate this to Urdu?"))
        assertEquals(IntentType.DICTIONARY, aiRepo.detectIntent("What is the meaning of ubiquitous in English and Urdu?"))
        assertEquals(IntentType.ENGLISH_LEARNING, aiRepo.detectIntent("Please correct my English grammar"))
        assertEquals(IntentType.CODING, aiRepo.detectIntent("Write a Kotlin Jetpack Compose function"))
        assertEquals(IntentType.DEBUGGING, aiRepo.detectIntent("Fix this bug and error in my code"))
        assertEquals(IntentType.APP_PLANNING, aiRepo.detectIntent("I have an app idea for a food delivery startup"))
        assertEquals(IntentType.RESEARCH, aiRepo.detectIntent("Search web for latest AI news"))
        assertEquals(IntentType.APP_SEARCH, aiRepo.detectIntent("Find play store app for photo editing"))
        assertEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Show me your creator's photo"))
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent("Who created you?"))
        assertEquals(IntentType.WEATHER, aiRepo.detectIntent("What is the weather in Islamabad today?"))
        assertEquals(IntentType.TIME_DATE, aiRepo.detectIntent("What time is it right now?"))
        assertEquals(IntentType.GENERAL, aiRepo.detectIntent("Hello, how are you today?"))
    }

    @Test
    fun testAppSettingsDefaults() {
        val settings = AppSettings()
        assertEquals("English (US)", settings.language)
        assertEquals("en-US", settings.speechLanguageCode)
        assertFalse(settings.alwaysShowTranslation)
        assertFalse(settings.dataSaving)
        assertTrue(settings.notificationsEnabled)
    }

    @Test
    fun testSystemInstructionPresence() {
        val aiRepo = AiRepository()
        for (intent in IntentType.values()) {
            val instruction = aiRepo.buildSystemInstruction(intent)
            assertTrue("Instruction for $intent should not be blank", instruction.isNotBlank())
            assertTrue(instruction.contains("Alpha AI"))
        }
    }
}
