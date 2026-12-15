package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.local.MessageEntity
import com.example.data.repository.AiRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.IntentType
import com.example.model.AppSettings
import com.example.model.SupportedLanguages
import com.example.ui.screens.chat.MessageItem
import com.example.ui.screens.settings.SettingsScreen
import com.example.ui.theme.AlphaAITheme
import com.example.util.TtsHelper
import com.example.util.VoiceHelper
import com.example.viewmodel.SettingsViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class MultilingualTranslationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var aiRepo: AiRepository
    private lateinit var db: AlphaDatabase
    private lateinit var chatRepo: ChatRepository

    @Before
    fun setUp() {
        aiRepo = AiRepository()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        chatRepo = ChatRepository(db.alphaDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun allThirtyRequestedLanguagesAreRegisteredWithValidLocales() {
        val expectedNames = listOf(
            "English", "Urdu", "Pashto", "Arabic", "Hindi", "Punjabi", "Persian (Farsi)",
            "Turkish", "Chinese", "Japanese", "Korean", "French", "German", "Spanish",
            "Portuguese", "Russian", "Italian", "Bengali", "Indonesian", "Malay",
            "Dutch", "Thai", "Vietnamese", "Swahili", "Greek", "Polish",
            "Tamil", "Telugu", "Marathi", "Nepali"
        )
        assertTrue(SupportedLanguages.ALL.size >= 30)
        for (name in expectedNames) {
            val found = SupportedLanguages.findByNameOrCode(name)
            assertNotNull("Missing supported language: $name", found)
            assertTrue("Missing speechTag for $name", found!!.speechTag.isNotBlank())
            assertTrue("Missing ttsTag for $name", found.ttsTag.isNotBlank())
        }
    }

    @Test
    fun automaticLanguageDetectionAcrossWorldScriptsAndRomanizedForms() {
        assertEquals("en", aiRepo.detectLanguageProfile("Hello, could you help me plan my day?").languageId)
        assertEquals("ur", aiRepo.detectLanguageProfile("آج موسم بہت خوشگوار ہے، آپ کیسے ہیں؟").languageId)
        assertEquals("ps", aiRepo.detectLanguageProfile("ستاسو ورځ څنګه تېره شوه؟ زه پښتون یم").languageId)
        assertEquals("ar", aiRepo.detectLanguageProfile("مرحبا يا صديقي، كيف حالك اليوم؟").languageId)
        assertEquals("hi", aiRepo.detectLanguageProfile("नमस्ते दोस्त, आज मौसम कैसा है?").languageId)
        assertEquals("pa", aiRepo.detectLanguageProfile("ਸਤ ਸ੍ਰੀ ਅਕਾਲ, ਤੁਹਾਡਾ ਕੀ ਹਾਲ ਹੈ?").languageId)
        assertEquals("fa", aiRepo.detectLanguageProfile("سلام دوست من، حال شما چطور است؟").languageId)
        assertEquals("tr", aiRepo.detectLanguageProfile("Merhaba arkadaşım, nasılsın bugün?").languageId)
        assertEquals("zh", aiRepo.detectLanguageProfile("你好，今天天气怎么样？").languageId)
        assertEquals("ja", aiRepo.detectLanguageProfile("こんにちは、お元気ですか？").languageId)
        assertEquals("ko", aiRepo.detectLanguageProfile("안녕하세요, 오늘 기분이 어때요?").languageId)
        assertEquals("fr", aiRepo.detectLanguageProfile("Bonjour mon ami, comment allez-vous aujourd'hui ?").languageId)
        assertEquals("de", aiRepo.detectLanguageProfile("Hallo Freund, wie geht es dir heute?").languageId)
        assertEquals("es", aiRepo.detectLanguageProfile("Hola amigo, ¿cómo estás hoy?").languageId)
        assertEquals("pt", aiRepo.detectLanguageProfile("Olá amigo, tudo bem com você hoje?").languageId)
        assertEquals("ru", aiRepo.detectLanguageProfile("Привет друг, как твои дела сегодня?").languageId)
        assertEquals("it", aiRepo.detectLanguageProfile("Ciao amico, come stai oggi?").languageId)
        assertEquals("bn", aiRepo.detectLanguageProfile("নমস্কার বন্ধু, আপনি কেমন আছেন?").languageId)
        assertEquals("id", aiRepo.detectLanguageProfile("Halo teman, apa kabar hari ini?").languageId)
        assertEquals("ms", aiRepo.detectLanguageProfile("Apa khabar awak hari ini? Terima kasih").languageId)
        assertEquals("nl", aiRepo.detectLanguageProfile("Hallo vriend, hoe gaat het met jou?").languageId)
        assertEquals("th", aiRepo.detectLanguageProfile("สวัสดีครับ วันนี้เป็นอย่างไรบ้าง").languageId)
        assertEquals("vi", aiRepo.detectLanguageProfile("Xin chào bạn, hôm nay bạn khỏe không?").languageId)
        assertEquals("sw", aiRepo.detectLanguageProfile("Habari rafiki, asante sana kwa msaada").languageId)
        assertEquals("el", aiRepo.detectLanguageProfile("Γεια σου φίλε, τι κάνεις σήμερα;").languageId)
        assertEquals("pl", aiRepo.detectLanguageProfile("Cześć przyjacielu, jak się masz dzisiaj?").languageId)
        assertEquals("ta", aiRepo.detectLanguageProfile("வணக்கம் நண்பா, இன்று எப்படி இருக்கிறீர்கள்?").languageId)
        assertEquals("te", aiRepo.detectLanguageProfile("నమస్కారం మిత్రమా, మీరు ఎలా ఉన్నారు?").languageId)
        assertEquals("mr", aiRepo.detectLanguageProfile("नमस्कार मित्रा, तुम्ही कसे आहात? मला मराठी आवडते").languageId)
        assertEquals("ne", aiRepo.detectLanguageProfile("नमस्ते साथी, तपाईं कस्तो हुनुहुन्छ? म ठीक छु").languageId)

        // Romanized & Mixed
        assertEquals("ur-roman", aiRepo.detectLanguageProfile("Yaar aaj boht thakan ho rahi hai, kya karun?").languageId)
        assertEquals("ps", aiRepo.detectLanguageProfile("Tsanga ye wrora, der kha yam").languageId)
        assertEquals("ur-en", aiRepo.detectLanguageProfile("Yaar mera Android project debug karna hai").languageId)

        // Unsupported script flagged honestly
        val unsupported = aiRepo.detectLanguageProfile("שלום חבר מה נשמע")
        assertFalse(unsupported.isSupported)
    }

    @Test
    fun translationRequestParsingCoversRequiredLanguagePairsAndLongParagraphs() {
        // Urdu -> English
        val urduToEnglish = aiRepo.detectTranslationRequest("Iska English mein tarjuma karo: آج بارش ہو رہی ہے")
        assertNotNull(urduToEnglish)
        assertEquals("English", urduToEnglish?.targetLanguage)

        // English -> Pashto
        val englishToPashto = aiRepo.detectTranslationRequest("Translate this into Pashto: Knowledge is light.")
        assertNotNull(englishToPashto)
        assertEquals("Pashto", englishToPashto?.targetLanguage)

        // Pashto -> Urdu
        val pashtoToUrdu = aiRepo.detectTranslationRequest("Translate Pashto to Urdu: پوهه رڼا ده")
        assertNotNull(pashtoToUrdu)
        assertEquals("Pashto", pashtoToUrdu?.sourceLanguage)
        assertEquals("Urdu", pashtoToUrdu?.targetLanguage)

        // Arabic -> English
        val arabicToEnglish = aiRepo.detectTranslationRequest("Translate Arabic to English: العلم نور والجهل ظلام")
        assertNotNull(arabicToEnglish)
        assertEquals("Arabic", arabicToEnglish?.sourceLanguage)
        assertEquals("English", arabicToEnglish?.targetLanguage)

        // Roman Urdu request
        val romanReq = aiRepo.detectTranslationRequest("Iska Urdu tarjuma karo")
        assertNotNull(romanReq)
        assertEquals("Urdu", romanReq?.targetLanguage)
        assertEquals(IntentType.TRANSLATION, aiRepo.detectIntent("Iska Urdu tarjuma karo"))

        // Long paragraph translation prompt preserves context/tone instruction
        val longParagraph = "Translate this paragraph into French: " +
            "Technology connects communities across mountains and oceans, yet true understanding " +
            "still depends on empathy, patience, and listening closely to each other's stories."
        val instruction = aiRepo.buildSystemInstruction(
            intent = aiRepo.detectIntent(longParagraph),
            userPrompt = longParagraph
        )
        assertTrue(instruction.contains("ACTIVE TRANSLATION REQUEST"))
        assertTrue(instruction.contains("French"))
        assertTrue(instruction.contains("meaning and context rather than word-for-word"))
    }

    @Test
    fun automaticLanguageSwitchingAndPreferredLanguageDirectivesInSystemInstruction() {
        val pashtoInstruction = aiRepo.buildSystemInstruction(
            intent = IntentType.GENERAL,
            userPrompt = "ستاسو نوم څه دی؟",
            autoDetectLanguage = true,
            preferredLanguage = "Auto"
        )
        assertTrue(pashtoInstruction.contains("Detected: Pashto"))
        assertTrue(pashtoInstruction.contains("SAME language and script"))

        val switchedToSpanish = aiRepo.buildSystemInstruction(
            intent = IntentType.GENERAL,
            userPrompt = "Hola amigo, ¿cómo estás hoy?",
            autoDetectLanguage = true,
            preferredLanguage = "Auto"
        )
        assertTrue(switchedToSpanish.contains("Detected: Spanish"))

        val fixedPreferred = aiRepo.buildSystemInstruction(
            intent = IntentType.GENERAL,
            userPrompt = "Hello there",
            autoDetectLanguage = false,
            preferredLanguage = "Urdu"
        )
        assertTrue(fixedPreferred.contains("Preferred response language is set to Urdu"))
    }

    @Test
    fun voiceAndTtsLocaleResolutionAcrossMultilingualSettings() {
        // Auto-detect with Auto preference leaves recognizer free to auto-detect
        assertNull(VoiceHelper.resolveSpeechLocaleTag(AppSettings(autoDetectLanguage = true, preferredLanguage = "Auto")))

        // Specific preferred language resolves exact BCP-47 speech tag
        assertEquals(
            "ps-AF",
            VoiceHelper.resolveSpeechLocaleTag(AppSettings(autoDetectLanguage = true, preferredLanguage = "Pashto", speechLanguageCode = "ps-AF"))
        )
        assertEquals(
            "ar-SA",
            VoiceHelper.resolveSpeechLocaleTag(AppSettings(autoDetectLanguage = false, preferredLanguage = "Arabic", speechLanguageCode = "ar-SA"))
        )

        // TTS locale resolution from detected text & explicit hint
        val (arLocale, arLabel) = TtsHelper.resolveLocaleAndLabel("مرحبا بكم في ألفا", "Arabic")
        assertEquals("ar", arLocale.language)
        assertEquals("Arabic", arLabel)

        val (jaLocale, jaLabel) = TtsHelper.resolveLocaleAndLabel("こんにちは、お元気ですか？", "auto")
        assertEquals("ja", jaLocale.language)
        assertEquals("Japanese", jaLabel)

        val (urLocale, urLabel) = TtsHelper.resolveLocaleAndLabel("آپ کیسے ہیں؟", null)
        assertEquals("ur", urLocale.language)
        assertEquals("Urdu", urLabel)
    }

    @Test
    fun roomPersistsDualLanguageTranslationFieldsCleanly() = runBlocking {
        val convId = chatRepo.createConversation("Multilingual Test")
        chatRepo.addMessage(
            conversationId = convId,
            role = "assistant",
            content = "زه ستاسو سره مرسته کولی شم.",
            detectedLanguage = "Pashto",
            translatedContent = "I can help you.",
            translationTargetLanguage = "English"
        )

        val saved = chatRepo.getMessages(convId).first()
        assertEquals(1, saved.size)
        assertEquals("Pashto", saved[0].detectedLanguage)
        assertEquals("I can help you.", saved[0].translatedContent)
        assertEquals("English", saved[0].translationTargetLanguage)
    }

    @Test
    fun settingsViewModelAndScreenReflectMultilingualDefaultsAndControls() {
        val vm = SettingsViewModel()
        val initial = vm.settings.value
        assertTrue(initial.autoDetectLanguage)
        assertEquals("Auto", initial.preferredLanguage)
        assertEquals("", initial.secondaryTranslationLanguage)
        assertFalse(initial.alwaysShowTranslation)

        vm.updatePreferredLanguage("Urdu", "ur-PK")
        vm.updateSecondaryTranslationLanguage("English")
        vm.toggleAlwaysShowTranslation(true)

        val updated = vm.settings.value
        assertEquals("Urdu", updated.preferredLanguage)
        assertEquals("ur-PK", updated.speechLanguageCode)
        assertEquals("English", updated.secondaryTranslationLanguage)
        assertTrue(updated.alwaysShowTranslation)

        composeRule.setContent {
            AlphaAITheme {
                SettingsScreen(
                    settings = AppSettings(),
                    onUpdateLanguage = { _, _ -> },
                    onToggleAutoDetectLanguage = {},
                    onUpdateSecondaryTranslationLanguage = {},
                    onToggleAlwaysShowTranslation = {},
                    onToggleDataSaving = {},
                    onToggleNotifications = {},
                    onOpenLiveVoice = {},
                    onOpenProfile = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("Automatic Language Detection"))
        composeRule.onNodeWithText("Automatic Language Detection").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("Preferred Language"))
        composeRule.onNodeWithText("Preferred Language").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("Secondary Translation Language"))
        composeRule.onNodeWithText("Secondary Translation Language").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("Always Show Translation"))
        composeRule.onNodeWithText("Always Show Translation").assertIsDisplayed()

        // Tap Preferred Language to verify 30+ languages picker opens
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasText("Preferred Language"))
        composeRule.onNodeWithText("Preferred Language").performClick()
        composeRule.onNodeWithText("Auto (Recommended — Match user language)").assertIsDisplayed()
    }

    @Test
    fun dualLanguageMessageCardDisplaysRealOriginalAndTranslationLabelsWithoutPlaceholder() {
        val message = MessageEntity(
            conversationId = "c1",
            role = "assistant",
            content = "آج موسم بہت خوبصورت ہے۔",
            detectedLanguage = "Urdu",
            translatedContent = "The weather is very beautiful today.",
            translationTargetLanguage = "English"
        )

        composeRule.setContent {
            AlphaAITheme {
                MessageItem(
                    message = message,
                    settings = AppSettings(alwaysShowTranslation = true, secondaryTranslationLanguage = "English"),
                    onRegenerate = {}
                )
            }
        }

        composeRule.onNodeWithText("Original (Urdu)").assertIsDisplayed()
        composeRule.onNodeWithText("آج موسم بہت خوبصورت ہے۔").assertIsDisplayed()
        composeRule.onNodeWithText("Translation (English)").assertIsDisplayed()
        composeRule.onNodeWithText("The weather is very beautiful today.").assertIsDisplayed()
    }
}
