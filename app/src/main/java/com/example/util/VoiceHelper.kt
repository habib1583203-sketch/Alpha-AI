package com.example.util

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.model.AppSettings
import com.example.model.SupportedLanguages

class VoiceHelper(private val context: Context) {
    private var speechRecognizer: SpeechRecognizer? = null

    data class VoiceCapabilities(
        val speechRecognizerAvailable: Boolean,
        val isTurnBasedOnly: Boolean = true,
        val architectureNote: String,
        val multilingualCaveat: String
    )

    data class VoiceConversationIntent(
        val wantsVoiceConversation: Boolean,
        val targetLanguageDisplayName: String?,
        val speechTag: String?
    )

    companion object {
        fun getVoiceCapabilities(context: Context): VoiceCapabilities {
            val sttReady = try {
                SpeechRecognizer.isRecognitionAvailable(context)
            } catch (_: Exception) {
                false
            }
            return VoiceCapabilities(
                speechRecognizerAvailable = sttReady,
                isTurnBasedOnly = true,
                architectureNote = "Turn-based two-way voice (Speech-to-Text -> AI -> Text-to-Speech), not raw full-duplex streaming.",
                multilingualCaveat = "English works natively on most devices. Urdu, Roman Urdu, Pashto & Roman Pashto accuracy depends on installed OS Speech & TTS language packs."
            )
        }

        fun resolveSpeechLocaleTag(
            settings: AppSettings,
            latestDetectedLanguageHint: String? = null
        ): String? {
            if (!latestDetectedLanguageHint.isNullOrBlank() &&
                !latestDetectedLanguageHint.equals("auto", ignoreCase = true)
            ) {
                SupportedLanguages.findByNameOrCode(latestDetectedLanguageHint)?.let {
                    return it.speechTag
                }
            }
            if (settings.autoDetectLanguage &&
                settings.preferredLanguage.equals(SupportedLanguages.AUTO_OPTION, ignoreCase = true)
            ) {
                return null
            }
            if (!settings.speechLanguageCode.isBlank() &&
                !settings.speechLanguageCode.equals("auto", ignoreCase = true)
            ) {
                return settings.speechLanguageCode
            }
            return SupportedLanguages.findByNameOrCode(settings.preferredLanguage)?.speechTag
        }

        fun detectVoiceConversationRequest(prompt: String): VoiceConversationIntent? {
            val lower = prompt.lowercase().trim()
            if (lower.isBlank()) return null
            val mentionsVoiceVerb = lower.contains("speak with me") ||
                lower.contains("talk to me") ||
                lower.contains("talk with me") ||
                lower.contains("start voice") ||
                lower.contains("voice chat") ||
                lower.contains("voice conversation") ||
                lower.contains("live voice") ||
                lower.contains("baat karo") ||
                lower.contains("khabari oka") ||
                lower.contains("خبرې وکړه") ||
                lower.contains("بات کرو")
            if (!mentionsVoiceVerb) return null

            val words = lower.split(Regex("[\\s,.!?؛،:]+")).filter { it.isNotBlank() }
            val matchedLang = words.firstNotNullOfOrNull { SupportedLanguages.findByNameOrCode(it) }
                ?: SupportedLanguages.detectLanguageProfile(prompt).let { profile ->
                    SupportedLanguages.findByNameOrCode(profile.languageId)
                }

            return VoiceConversationIntent(
                wantsVoiceConversation = true,
                targetLanguageDisplayName = matchedLang?.displayName,
                speechTag = matchedLang?.speechTag
            )
        }
    }

    fun startListening(
        languageCode: String = "auto",
        autoDetect: Boolean = true,
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
        onReady: () -> Unit = {},
        onPartialResult: (String) -> Unit = {}
    ) {
        try {
            if (SpeechRecognizer.isRecognitionAvailable(context)) {
                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) { onReady() }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onError(error: Int) {
                            val msg = when (error) {
                                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                                SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer client error"
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
                                SpeechRecognizer.ERROR_NETWORK -> "Network error during speech recognition"
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition network timeout"
                                SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized. Please try again."
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy"
                                SpeechRecognizer.ERROR_SERVER -> "Speech recognition service error"
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech input detected"
                                else -> "Speech recognition error"
                            }
                            onError(msg)
                        }

                        override fun onResults(results: Bundle?) {
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            if (!matches.isNullOrEmpty()) {
                                onResult(matches[0])
                            } else {
                                onError("No speech recognized.")
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                            if (!partial.isNullOrBlank()) {
                                onPartialResult(partial)
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

                    val explicitTag = if (languageCode.isBlank() || languageCode.equals("auto", ignoreCase = true)) {
                        null
                    } else {
                        SupportedLanguages.findByNameOrCode(languageCode)?.speechTag ?: languageCode
                    }

                    if (explicitTag != null) {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, explicitTag)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, explicitTag)
                    } else if (autoDetect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                        putExtra(
                            RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH,
                            RecognizerIntent.LANGUAGE_SWITCH_HIGH_PRECISION
                        )
                    }
                }
                speechRecognizer?.startListening(intent)
            } else {
                onError("Speech recognition service is unavailable on this device.")
            }
        } catch (e: Exception) {
            Log.e("VoiceHelper", "Failed to start listening", e)
            onError(e.localizedMessage ?: "Failed to start listening.")
        }
    }

    fun stopListening() {
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
    }

    fun destroy() {
        try {
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Exception) {
        }
    }
}
