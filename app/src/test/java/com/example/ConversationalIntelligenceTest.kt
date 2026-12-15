package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.repository.AdaptiveStyle
import com.example.data.repository.AiRepository
import com.example.data.repository.ConversationLanguage
import com.example.data.repository.EmotionalCue
import com.example.data.repository.IntentType
import com.example.data.repository.MemoryRepository
import com.example.viewmodel.SmartMemoryExtractor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ConversationalIntelligenceTest {

    private lateinit var aiRepo: AiRepository
    private lateinit var db: AlphaDatabase
    private lateinit var memoryRepo: MemoryRepository

    @Before
    fun setUp() {
        aiRepo = AiRepository()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryRepo = MemoryRepository(db.alphaDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun multilingualDetectionSupportsUrduRomanUrduPashtoEnglishAndMixed() {
        assertEquals(
            ConversationLanguage.URDU_SCRIPT,
            aiRepo.detectLanguage("آج میرا دن بہت اچھا گزرا ہے، تم کیسے ہو؟")
        )
        assertEquals(
            ConversationLanguage.ROMAN_URDU,
            aiRepo.detectLanguage("Yaar aaj boht maza aaya, kya haal hai?")
        )
        assertEquals(
            ConversationLanguage.PASHTO,
            aiRepo.detectLanguage("ستاسو نوم څه دی؟ زه پښتون یم")
        )
        assertEquals(
            ConversationLanguage.PASHTO,
            aiRepo.detectLanguage("Tsanga ye wrora, der kha yam")
        )
        assertEquals(
            ConversationLanguage.ENGLISH,
            aiRepo.detectLanguage("Hey there, how is your day going?")
        )
        assertEquals(
            ConversationLanguage.MIXED_URDU_ENGLISH,
            aiRepo.detectLanguage("Yaar aaj mera Android project boht smooth chal raha hai")
        )
    }

    @Test
    fun emotionalDetectionRecognizesAllRequestedCues() {
        assertEquals(EmotionalCue.SAD_DOWN, aiRepo.detectEmotion("I feel really sad and lonely today"))
        assertEquals(EmotionalCue.SAD_DOWN, aiRepo.detectEmotion("Aaj dil bohat udaas hai yaar"))
        assertEquals(EmotionalCue.HAPPY_EXCITED, aiRepo.detectEmotion("Alhamdulillah, I got selected! So happy!"))
        assertEquals(EmotionalCue.FRUSTRATED_ANGRY, aiRepo.detectEmotion("I'm so frustrated, this bug is driving me mad"))
        assertEquals(EmotionalCue.STRESSED_ANXIOUS, aiRepo.detectEmotion("Bohat tension ho rahi hai exam ki"))
        assertEquals(EmotionalCue.DISAPPOINTED, aiRepo.detectEmotion("I failed my interview and feel disappointed"))
        assertEquals(EmotionalCue.CONFUSED, aiRepo.detectEmotion("Mujhe bilkul samajh nahi aa raha yeh concept"))
        assertEquals(EmotionalCue.PLAYFUL_HUMOR, aiRepo.detectEmotion("Haha that joke was hilarious 😂 tell me another one"))
    }

    @Test
    fun adaptivePersonalitySelectsAppropriateStyle() {
        assertEquals(
            AdaptiveStyle.SUPPORTIVE_EMPATHETIC,
            aiRepo.selectAdaptiveStyle("I feel sad today", IntentType.GENERAL, EmotionalCue.SAD_DOWN)
        )
        assertEquals(
            AdaptiveStyle.TECHNICAL_CODING,
            aiRepo.selectAdaptiveStyle("Fix this Kotlin coroutine error", IntentType.DEBUGGING, EmotionalCue.NEUTRAL)
        )
        assertEquals(
            AdaptiveStyle.FRIENDLY_CASUAL,
            aiRepo.selectAdaptiveStyle("Aur sunao yaar kya chal raha hai?", IntentType.GAPSHUP, EmotionalCue.NEUTRAL)
        )
        assertEquals(
            AdaptiveStyle.EDUCATIONAL_DETAILED,
            aiRepo.selectAdaptiveStyle("Explain recursion step by step", IntentType.GENERAL, EmotionalCue.NEUTRAL)
        )
        assertEquals(
            AdaptiveStyle.CREATIVE_BRAINSTORMING,
            aiRepo.selectAdaptiveStyle("Let's brainstorm a creative story idea", IntentType.GENERAL, EmotionalCue.NEUTRAL)
        )
        assertEquals(
            AdaptiveStyle.PROFESSIONAL_SERIOUS,
            aiRepo.selectAdaptiveStyle("Help me write a formal resume summary", IntentType.GENERAL, EmotionalCue.NEUTRAL)
        )
    }

    @Test
    fun systemInstructionIncludesHonestAiIdentityAndNaturalConversationGuidelines() {
        val instruction = aiRepo.buildSystemInstruction(
            intent = IntentType.GAPSHUP,
            userPrompt = "Yaar aaj dil udaas hai, kuch samajh nahi aa raha",
            preferredName = "Jani",
            activeMemories = listOf("Ongoing project: Alpha AI")
        )

        assertTrue(instruction.contains("never a real human"))
        assertTrue(instruction.contains("without claiming personal human emotions"))
        assertTrue(instruction.contains("SAD_DOWN"))
        assertTrue(instruction.contains("SUPPORTIVE_EMPATHETIC"))
        assertTrue(instruction.contains("ROMAN_URDU"))
        assertTrue(instruction.contains("Jani"))
        assertTrue(instruction.contains("Ongoing project: Alpha AI"))
        assertTrue(instruction.contains("do NOT use unnecessary headings or bullet points"))
    }

    @Test
    fun normalizedChatHistoryPreservesAlternatingTurnsAndContext() {
        val rawHistory = listOf(
            "assistant" to "Old stray greeting",
            "user" to "Hi, I am learning Kotlin",
            "user" to "specifically Jetpack Compose",
            "assistant" to "Nice! Compose is great for modern Android UI. [CREATOR_PHOTO]",
            "user" to "Trailing unsent user turn"
        )

        val normalized = aiRepo.buildNormalizedChatHistory(rawHistory)
        assertEquals(2, normalized.size)
        assertEquals("user", normalized[0].role)
        assertEquals("model", normalized[1].role)
    }

    @Test
    fun smartMemoryExtractorIgnoresCasualFeelingsAndCapturesExplicitCommands() {
        assertTrue(SmartMemoryExtractor.extractExplicitMemories("I am sad today").isEmpty())
        assertTrue(SmartMemoryExtractor.extractExplicitMemories("I feel tired after school").isEmpty())
        assertTrue(SmartMemoryExtractor.extractExplicitMemories("Today I drank green tea").isEmpty())

        val nameMemories = SmartMemoryExtractor.extractExplicitMemories("From now on, call me Jani")
        assertEquals(1, nameMemories.size)
        assertTrue(nameMemories[0].isPreferredName)
        assertEquals("Jani", nameMemories[0].content)

        val projectMemories = SmartMemoryExtractor.extractExplicitMemories("Remember my ongoing project is Alpha AI assistant")
        assertEquals(1, projectMemories.size)
        assertEquals("project", projectMemories[0].category)
        assertTrue(projectMemories[0].content.contains("Alpha AI assistant"))

        val prefMemories = SmartMemoryExtractor.extractExplicitMemories("Always reply in Roman Urdu")
        assertEquals(1, prefMemories.size)
        assertEquals("preference", prefMemories[0].category)
    }

    @Test
    fun memoryRepositorySupportsViewEditDeleteAndStrictUserIsolation() = runBlocking {
        memoryRepo.saveMemory("proj_1", "project", "Building Weather App", userId = "user_a")
        memoryRepo.saveMemory("proj_2", "project", "Learning Python", userId = "user_b")

        val userAMemories = memoryRepo.getAllMemories("user_a").first()
        val userBMemories = memoryRepo.getAllMemories("user_b").first()
        assertEquals(1, userAMemories.size)
        assertEquals("Building Weather App", userAMemories[0].content)
        assertEquals(1, userBMemories.size)
        assertEquals("Learning Python", userBMemories[0].content)

        // Edit User A's memory
        memoryRepo.updateMemory(userAMemories[0].id, "project", "Building Alpha AI in Kotlin")
        val updatedUserAMemories = memoryRepo.getAllMemories("user_a").first()
        assertEquals("Building Alpha AI in Kotlin", updatedUserAMemories[0].content)

        // Delete User A's memory without affecting User B
        memoryRepo.softDeleteMemory(updatedUserAMemories[0].id)
        assertTrue(memoryRepo.getAllMemories("user_a").first().isEmpty())
        assertEquals(1, memoryRepo.getAllMemories("user_b").first().size)
    }
}
