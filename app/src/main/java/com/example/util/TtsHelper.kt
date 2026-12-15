package com.example.util

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.model.SupportedLanguages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.*

class TtsHelper(context: Context) {
    private var tts: TextToSpeech? = null
    private var isInitialized = false

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _currentSpeakingId = MutableStateFlow<String?>(null)
    val currentSpeakingId: StateFlow<String?> = _currentSpeakingId.asStateFlow()

    private val _speakingLanguageLabel = MutableStateFlow<String?>(null)
    val speakingLanguageLabel: StateFlow<String?> = _speakingLanguageLabel.asStateFlow()

    private val _ttsStatusMessage = MutableStateFlow<String?>(null)
    val ttsStatusMessage: StateFlow<String?> = _ttsStatusMessage.asStateFlow()

    companion object {
        fun resolveLocaleAndLabel(text: String, languageHint: String? = null): Pair<Locale, String> {
            val cleanHint = languageHint?.trim().orEmpty()
            if (cleanHint.isNotBlank() &&
                !cleanHint.equals("auto", ignoreCase = true) &&
                !cleanHint.equals("Roman Urdu", ignoreCase = true) &&
                !cleanHint.equals("Roman Pashto", ignoreCase = true) &&
                !cleanHint.equals("Mixed Urdu & English", ignoreCase = true)
            ) {
                val matched = SupportedLanguages.findByNameOrCode(cleanHint)
                if (matched != null) {
                    return Locale.forLanguageTag(matched.ttsTag) to matched.displayName
                }
            }

            val detected = SupportedLanguages.detectLanguageProfile(text)
            val tag = when (detected.languageId) {
                "ur-roman", "ur-en" -> "ur-PK"
                else -> detected.bcp47Tag
            }
            return Locale.forLanguageTag(tag) to detected.displayName
        }
    }

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isInitialized = true
                val defaultResult = tts?.setLanguage(Locale.getDefault())
                if (defaultResult == TextToSpeech.LANG_MISSING_DATA || defaultResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.US
                }
                tts?.setSpeechRate(0.95f)
                tts?.setPitch(1.0f)
            } else {
                Log.e("TtsHelper", "TextToSpeech initialization failed with status $status")
            }
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                _isSpeaking.value = true
                _currentSpeakingId.value = utteranceId
            }

            override fun onDone(utteranceId: String?) {
                _isSpeaking.value = false
                _currentSpeakingId.value = null
                _speakingLanguageLabel.value = null
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                _isSpeaking.value = false
                _currentSpeakingId.value = null
                _speakingLanguageLabel.value = null
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                _isSpeaking.value = false
                _currentSpeakingId.value = null
                _speakingLanguageLabel.value = null
            }
        })
    }

    fun clearStatusMessage() {
        _ttsStatusMessage.value = null
    }

    fun speak(text: String, id: String = UUID.randomUUID().toString(), languageCode: String? = null): Boolean {
        if (!isInitialized || tts == null) {
            _ttsStatusMessage.value = "Text-to-speech engine is not ready on this device."
            return false
        }
        stop()

        val cleanText = cleanTextForSpeech(text)
        if (cleanText.isBlank()) return false

        val (targetLocale, languageLabel) = resolveLocaleAndLabel(cleanText, languageCode)
        var availability = tts?.setLanguage(targetLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED

        if (availability == TextToSpeech.LANG_MISSING_DATA || availability == TextToSpeech.LANG_NOT_SUPPORTED) {
            val baseLocale = Locale.forLanguageTag(targetLocale.language)
            availability = tts?.setLanguage(baseLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
        }

        if (availability == TextToSpeech.LANG_MISSING_DATA || availability == TextToSpeech.LANG_NOT_SUPPORTED) {
            _isSpeaking.value = false
            _currentSpeakingId.value = null
            _speakingLanguageLabel.value = null
            _ttsStatusMessage.value = "Voice playback for $languageLabel (${targetLocale.toLanguageTag()}) is not installed on this device."
            return false
        }

        _ttsStatusMessage.value = null
        val params = Bundle()
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id)
        _isSpeaking.value = true
        _currentSpeakingId.value = id
        _speakingLanguageLabel.value = languageLabel
        tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, params, id)
        return true
    }

    fun stop() {
        tts?.stop()
        _isSpeaking.value = false
        _currentSpeakingId.value = null
        _speakingLanguageLabel.value = null
    }

    fun destroy() {
        try {
            tts?.stop()
            tts?.shutdown()
            tts = null
            isInitialized = false
        } catch (e: Exception) {
            Log.e("TtsHelper", "Error destroying TTS", e)
        }
    }

    private fun cleanTextForSpeech(raw: String): String {
        return raw
            .replace("[CREATOR_PHOTO]", "")
            .replace(Regex("```[\\s\\S]*?```"), "Code block omitted from speech.")
            .replace(Regex("`[^`]*`"), "")
            .replace(Regex("[#*_~>\\[\\]]"), "")
            .replace(Regex("\\bhttps?://\\S+"), "link")
            .trim()
    }
}
