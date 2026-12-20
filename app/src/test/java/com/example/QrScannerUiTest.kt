package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.ui.screens.camera.QrScannerContent
import com.example.ui.theme.AlphaAITheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class QrScannerUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun temporaryPermissionDenial_showsGrantButtonAndInvokesCallback() {
        var requested = false
        composeRule.setContent {
            AlphaAITheme {
                QrScannerContent(
                    hasCameraPermission = false,
                    isPermanentlyDenied = false,
                    permissionError = "Camera permission was denied.",
                    scannerError = null,
                    scannedValue = null,
                    scannedFormat = "QR Code",
                    onBack = {},
                    onRequestPermission = { requested = true },
                    onOpenAppSettings = {},
                    onScanAgain = {},
                    onCopyText = {},
                    onUseScannedInChat = {},
                    onOpenExternalUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag("qr_permission_denied_state").assertIsDisplayed()
        composeRule.onNodeWithTag("qr_grant_camera_button").assertIsDisplayed().performClick()
        assertTrue(requested)
    }

    @Test
    fun permanentPermissionDenial_showsOpenAppSettingsButton() {
        var openedSettings = false
        composeRule.setContent {
            AlphaAITheme {
                QrScannerContent(
                    hasCameraPermission = false,
                    isPermanentlyDenied = true,
                    permissionError = "Camera permission is permanently denied.",
                    scannerError = null,
                    scannedValue = null,
                    scannedFormat = "QR Code",
                    onBack = {},
                    onRequestPermission = {},
                    onOpenAppSettings = { openedSettings = true },
                    onScanAgain = {},
                    onCopyText = {},
                    onUseScannedInChat = {},
                    onOpenExternalUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag("qr_open_settings_button").assertIsDisplayed().performClick()
        assertTrue(openedSettings)
    }

    @Test
    fun safeHttpsScan_highlightsHost_andConfirmsInDialogBeforeOpening() {
        var openedUrl: String? = null
        val targetUrl = "https://kotlinlang.org/docs/home.html"
        composeRule.setContent {
            AlphaAITheme {
                QrScannerContent(
                    hasCameraPermission = true,
                    isPermanentlyDenied = false,
                    permissionError = null,
                    scannerError = null,
                    scannedValue = targetUrl,
                    scannedFormat = "QR Code",
                    onBack = {},
                    onRequestPermission = {},
                    onOpenAppSettings = {},
                    onScanAgain = {},
                    onCopyText = {},
                    onUseScannedInChat = {},
                    onOpenExternalUrl = { openedUrl = it }
                )
            }
        }

        composeRule.onNodeWithTag("qr_result_card").assertIsDisplayed()
        composeRule.onNodeWithTag("qr_result_host_badge").assertIsDisplayed()
        composeRule.onNodeWithText("kotlinlang.org").assertIsDisplayed()
        composeRule.onNodeWithTag("qr_open_link_button").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag("qr_dialog_host_text").assertIsDisplayed()
        composeRule.onNodeWithText("Open Link").performClick()
        assertEquals(targetUrl, openedUrl)
    }

    @Test
    fun userInfoPhishingAndHttpLinks_showWarningsAndHighlightRealHost() {
        val phishingUrl = "http://google.com@evil.example/login"
        composeRule.setContent {
            AlphaAITheme {
                QrScannerContent(
                    hasCameraPermission = true,
                    isPermanentlyDenied = false,
                    permissionError = null,
                    scannerError = null,
                    scannedValue = phishingUrl,
                    scannedFormat = "QR Code",
                    onBack = {},
                    onRequestPermission = {},
                    onOpenAppSettings = {},
                    onScanAgain = {},
                    onCopyText = {},
                    onUseScannedInChat = {},
                    onOpenExternalUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag("qr_result_host_badge").assertIsDisplayed()
        composeRule.onNodeWithText("evil.example").assertIsDisplayed()
        composeRule.onNodeWithTag("qr_warning_banner").assertIsDisplayed()
    }

    @Test
    fun dangerousJavascriptScheme_showsWarningAndHidesOpenLinkButton() {
        composeRule.setContent {
            AlphaAITheme {
                QrScannerContent(
                    hasCameraPermission = true,
                    isPermanentlyDenied = false,
                    permissionError = null,
                    scannerError = null,
                    scannedValue = "javascript:alert(1)",
                    scannedFormat = "QR Code",
                    onBack = {},
                    onRequestPermission = {},
                    onOpenAppSettings = {},
                    onScanAgain = {},
                    onCopyText = {},
                    onUseScannedInChat = {},
                    onOpenExternalUrl = {}
                )
            }
        }

        composeRule.onNodeWithTag("qr_warning_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("qr_open_link_button").assertDoesNotExist()
    }
}
