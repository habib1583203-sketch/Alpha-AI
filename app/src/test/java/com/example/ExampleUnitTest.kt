package com.example

import com.example.data.repository.AiRepository
import com.example.data.repository.IntentType
import com.example.model.AppSettings
import com.example.model.CreatorInfo
import com.example.model.WeatherInfo
import com.example.util.TimeService
import org.junit.Assert.*
import org.junit.Test

class ExampleUnitTest {
    private val aiRepo = AiRepository()

    @Test
    fun testIntentDetection() {
        assertEquals(IntentType.TRANSLATION, aiRepo.detectIntent("Can you translate this to Urdu?"))
        assertEquals(IntentType.DICTIONARY, aiRepo.detectIntent("What is the meaning of ubiquitous in English and Urdu?"))
        assertEquals(IntentType.ENGLISH_LEARNING, aiRepo.detectIntent("Please correct my English grammar"))
        assertEquals(IntentType.CODING, aiRepo.detectIntent("Write a Kotlin Jetpack Compose function"))
        assertEquals(IntentType.DEBUGGING, aiRepo.detectIntent("Fix this bug and error in my code"))
        assertEquals(IntentType.APP_PLANNING, aiRepo.detectIntent("I have an app idea for a food delivery startup"))
        assertEquals(IntentType.RESEARCH, aiRepo.detectIntent("Search web for latest AI news"))
        assertEquals(IntentType.APP_SEARCH, aiRepo.detectIntent("Find play store app for photo editing"))
        assertEquals(IntentType.IMAGE_SEARCH, aiRepo.detectIntent("Find image of Karakoram mountains"))
        assertEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Show me your creator's photo"))
        assertEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Send Habibullah's picture"))
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent("Who created you?"))
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent("Who is your creator?"))
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent("What does your creator study?"))
        assertEquals(IntentType.WEATHER, aiRepo.detectIntent("What is the weather in Islamabad today?"))
        assertEquals(IntentType.TIME_DATE, aiRepo.detectIntent("What time is it right now?"))
        assertEquals(IntentType.TIME_DATE, aiRepo.detectIntent("Haripur ka time kya hai?"))
        assertEquals(IntentType.GAPSHUP, aiRepo.detectIntent("Yaar thodi gapshup lagao"))
        assertEquals(IntentType.GAPSHUP, aiRepo.detectIntent("Aur sunao bhai kya chal raha hai?"))
        assertEquals(IntentType.GENERAL, aiRepo.detectIntent("Hello, how are you today?"))
    }

    @Test
    fun testHaripurAndWorldTimeResolution() {
        val resolvedHaripur = TimeService.resolveTimeForPrompt("Haripur ka time kya hai?")
        assertNotNull(resolvedHaripur)
        assertEquals("Haripur", resolvedHaripur?.city)
        assertEquals("UTC+5", resolvedHaripur?.timeZoneOffset)
        assertTrue(resolvedHaripur?.timeZoneName?.contains("Pakistan") == true)
        assertTrue(resolvedHaripur?.time12h?.isNotBlank() == true)

        val resolvedPeshawar = TimeService.resolveTimeForPrompt("Peshawar time right now")
        assertNotNull(resolvedPeshawar)
        assertEquals("Peshawar", resolvedPeshawar?.city)
        assertEquals("UTC+5", resolvedPeshawar?.timeZoneOffset)

        val resolvedDubai = TimeService.resolveTimeForPrompt("What is the time in Dubai?")
        assertNotNull(resolvedDubai)
        assertEquals("Dubai", resolvedDubai?.city)
        assertEquals("UTC+4", resolvedDubai?.timeZoneOffset)

        val instruction = aiRepo.buildSystemInstruction(
            intent = IntentType.TIME_DATE,
            userPrompt = "Haripur ka time kya hai?"
        )
        assertTrue(instruction.contains("EXACT LIVE TIME FOR REQUESTED CITY (Haripur)"))
        assertTrue(instruction.contains("Pakistan Standard Time"))
    }

    @Test
    fun testGapshupMode() {
        val instruction = aiRepo.buildSystemInstruction(
            intent = IntentType.GAPSHUP,
            userPrompt = "Yaar thodi gapshup lagao"
        )
        assertTrue(instruction.contains("Gapshup"))
        assertTrue(instruction.contains("friend"))
    }

    @Test
    fun testCreatorIdentityPolicy() {
        val creator = CreatorInfo()
        assertEquals("Habibullah", creator.name)
        assertEquals("Pakistan", creator.country)
        assertEquals("Pashtun", creator.background)
        assertEquals(17, creator.age)
        assertEquals("Grade 10", creator.education)
        assertEquals("Computer Science", creator.subject)

        val instruction = aiRepo.buildSystemInstruction(IntentType.CREATOR_QUERY)
        assertTrue(instruction.contains("Habibullah"))
        assertTrue(instruction.contains("Pakistan"))
        assertTrue(instruction.contains("Pashtun"))
        assertTrue(instruction.contains("Grade 10"))
        assertTrue(instruction.contains("Computer Science"))
        assertTrue(instruction.contains("Never claim that Habibullah trained the foundation model from scratch"))
    }

    @Test
    fun testCreatorPhotoGating() {
        // Normal conversation must NOT trigger creator photo
        assertNotEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Can you write a poem about rain?"))
        assertNotEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("How do I fix a NullPointerException in Java?"))

        // Explicit creator photo requests must trigger CREATOR_PHOTO
        assertEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Show me your creator's photo"))
        assertEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Send Habibullah's picture"))
        assertEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Habibullah ka photo send karo"))

        // Roman Urdu creator query and follow-up photo request
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent("Aapko kisne banaya hai?"))
        val history = listOf(
            "user" to "Aapko kisne banaya hai?",
            "assistant" to "Mujhe Habibullah ne banaya hai."
        )
        assertEquals(IntentType.CREATOR_PHOTO, aiRepo.detectIntent("Uska photo send karo", history))

        val photoInstruction = aiRepo.buildSystemInstruction(IntentType.CREATOR_PHOTO)
        assertTrue(photoInstruction.contains("[CREATOR_PHOTO]"))
    }

    @Test
    fun testPersonalizationAndMemoryInjection() {
        val preferredName = "Jani"
        val memories = listOf("User loves Jetpack Compose", "Prefers concise code without boilerplate")
        val instruction = aiRepo.buildSystemInstruction(
            intent = IntentType.GENERAL,
            preferredName = preferredName,
            activeMemories = memories
        )

        assertTrue(instruction.contains("Jani"))
        assertTrue(instruction.contains("User loves Jetpack Compose"))
        assertTrue(instruction.contains("Prefers concise code without boilerplate"))
    }

    @Test
    fun testWeatherAndDeviceTimeGrounding() {
        val weather = WeatherInfo(
            cityName = "Islamabad",
            temperatureC = 22.5,
            windSpeed = 12.0,
            weatherCode = 1,
            conditionDescription = "Mainly clear 🌤️"
        )

        val instruction = aiRepo.buildSystemInstruction(
            intent = IntentType.WEATHER,
            weatherContext = weather
        )

        assertTrue(instruction.contains("ACCURATE REAL-TIME CLOCK"))
        assertTrue(instruction.contains("Islamabad"))
        assertTrue(instruction.contains("22.5°C"))
        assertTrue(instruction.contains("Mainly clear 🌤️"))
    }

    @Test
    fun testLengthAndLanguageDirectives() {
        val instruction = aiRepo.buildSystemInstruction(IntentType.GENERAL)
        assertTrue(instruction.contains("in complete detail"))
        assertTrue(instruction.contains("short answer"))
        assertTrue(instruction.contains("just give me one answer"))
        assertTrue(instruction.contains("step by step"))
        assertTrue(instruction.contains("explain like I am a beginner"))
        assertTrue(instruction.contains("Urdu"))
        assertTrue(instruction.contains("Pashto"))
        assertTrue(instruction.contains("Roman Urdu"))
    }

    @Test
    fun testAppSettingsDefaults() {
        val settings = AppSettings()
        assertTrue(settings.autoDetectLanguage)
        assertEquals("Auto", settings.preferredLanguage)
        assertEquals("Auto", settings.language)
        assertEquals("auto", settings.speechLanguageCode)
        assertEquals("", settings.secondaryTranslationLanguage)
        assertFalse(settings.alwaysShowTranslation)
        assertFalse(settings.dataSaving)
        assertTrue(settings.notificationsEnabled)
    }
}
