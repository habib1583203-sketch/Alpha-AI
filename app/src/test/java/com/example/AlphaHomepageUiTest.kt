package com.example

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.local.ConversationEntity
import com.example.data.repository.AiRepository
import com.example.data.repository.IntentType
import com.example.model.AppSettings
import com.example.model.UserProfile
import com.example.ui.components.AppDrawer
import com.example.ui.screens.chat.ChatScreen
import com.example.ui.theme.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class AlphaHomepageUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun blackAndGoldThemeTokensMatchSpecification() {
        assertEquals(Color(0xFF090909), AlphaDeepBlack)
        assertEquals(Color(0xFF141414), AlphaCharcoal)
        assertEquals(Color(0xFFD6AD55), AlphaGold)
        assertEquals(Color(0xFFE8CB87), AlphaChampagneGold)
        assertEquals(Color(0xFFF5F5F5), AlphaSoftWhite)
        assertEquals(Color(0xFF999999), AlphaGray)
    }

    @Test
    fun homepageRendersMinimalLayoutHeaderAndComposer() {
        var sentMessage = ""
        var drawerOpened = false

        composeRule.setContent {
            AlphaAITheme {
                ChatScreen(
                    messages = emptyList(),
                    currentConversationId = null,
                    settings = AppSettings(),
                    onOpenDrawer = { drawerOpened = true },
                    onSendMessage = { sentMessage = it },
                    onOpenLiveVoice = {},
                    onNewChat = {}
                )
            }
        }

        composeRule.onNodeWithText("Alpha AI").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_button").assertIsDisplayed()
        composeRule.onNodeWithTag("more_menu_button").assertIsDisplayed()
        composeRule.onNodeWithTag("welcome_message").assertIsDisplayed()
        composeRule.onNodeWithText("How can I help you today?").assertIsDisplayed()

        composeRule.onNodeWithTag("attachment_button").assertIsDisplayed()
        composeRule.onNodeWithTag("chat_input").assertIsDisplayed()
        composeRule.onNodeWithTag("voice_input_button").assertIsDisplayed()
        composeRule.onNodeWithTag("send_button").assertIsDisplayed()

        composeRule.onNodeWithTag("menu_button").performClick()
        assertTrue(drawerOpened)

        composeRule.onNodeWithTag("chat_input").performTextInput("Hello Alpha")
        composeRule.onNodeWithTag("send_button").performClick()
        assertEquals("Hello Alpha", sentMessage)
    }

    @Test
    fun threeDotMenuDisplaysHelpAboutAndFeedback() {
        composeRule.setContent {
            AlphaAITheme {
                ChatScreen(
                    messages = emptyList(),
                    currentConversationId = null,
                    settings = AppSettings(),
                    onOpenDrawer = {},
                    onSendMessage = {},
                    onOpenLiveVoice = {},
                    onNewChat = {}
                )
            }
        }

        composeRule.onNodeWithTag("more_menu_button").performClick()
        composeRule.onNodeWithText("Help").assertIsDisplayed()
        composeRule.onNodeWithText("About Alpha AI").assertIsDisplayed()
        composeRule.onNodeWithText("Feedback").assertIsDisplayed()

        composeRule.onNodeWithText("Help").performClick()
        composeRule.onNodeWithText("Alpha AI Help").assertIsDisplayed()
    }

    @Test
    fun attachmentButtonOpensPickerOptions() {
        composeRule.setContent {
            AlphaAITheme {
                ChatScreen(
                    messages = emptyList(),
                    currentConversationId = null,
                    settings = AppSettings(),
                    onOpenDrawer = {},
                    onSendMessage = {},
                    onOpenLiveVoice = {},
                    onNewChat = {}
                )
            }
        }

        composeRule.onNodeWithTag("attachment_button").performClick()
        composeRule.onNodeWithText("Add to Alpha AI").assertIsDisplayed()
        composeRule.onNodeWithText("Upload Image").assertIsDisplayed()
        composeRule.onNodeWithText("Upload Document or File").assertIsDisplayed()
    }

    @Test
    fun sideMenuDisplaysAllRequiredItemsAndHandlesClicks() {
        var newChatClicked = false
        var searchClicked = false
        var historyClicked = false
        var filesClicked = false
        var settingsClicked = false
        var profileClicked = false

        composeRule.setContent {
            AlphaAITheme {
                AppDrawer(
                    userProfile = UserProfile(),
                    conversations = listOf(
                        ConversationEntity(id = "c1", title = "Kotlin Compose Chat")
                    ),
                    currentConversationId = "c1",
                    onSelectConversation = {},
                    onNewChat = { newChatClicked = true },
                    onOpenSearch = { searchClicked = true },
                    onOpenHistory = { historyClicked = true },
                    onOpenImagesAndFiles = { filesClicked = true },
                    onOpenSettings = { settingsClicked = true },
                    onOpenProfile = { profileClicked = true },
                    onLogout = {},
                    onCloseDrawer = {}
                )
            }
        }

        composeRule.onNodeWithText("New Chat").performScrollTo().performClick()
        composeRule.onNodeWithText("Search Chats").performScrollTo().performClick()
        composeRule.onNodeWithText("Chat History").performScrollTo().performClick()
        composeRule.onNodeWithText("Images & Files").performScrollTo().performClick()
        composeRule.onNodeWithText("Settings").performScrollTo().performClick()
        composeRule.onNodeWithText("Profile").performScrollTo().performClick()

        assertTrue(newChatClicked)
        assertTrue(searchClicked)
        assertTrue(historyClicked)
        assertTrue(filesClicked)
        assertTrue(settingsClicked)
        assertTrue(profileClicked)
    }

    @Test
    fun existingAiIntentsRemainIntact() {
        val repo = AiRepository()
        assertEquals(IntentType.CREATOR_QUERY, repo.detectIntent("Who created you?"))
        assertEquals(IntentType.CREATOR_PHOTO, repo.detectIntent("Show me Habibullah's photo"))
        assertEquals(IntentType.TIME_DATE, repo.detectIntent("Haripur time kya hai?"))
        assertEquals(IntentType.WEATHER, repo.detectIntent("Weather in Islamabad"))
    }
}
