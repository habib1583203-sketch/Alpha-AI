package com.example.util

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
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

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isInitialized = true
                // Prefer Urdu or default locale
                val urduLocale = Locale("ur", "PK")
                val result = tts?.setLanguage(urduLocale)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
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
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                _isSpeaking.value = false
                _currentSpeakingId.value = null
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                _isSpeaking.value = false
                _currentSpeakingId.value = null
            }
        })
    }

    fun speak(text: String, id: String = UUID.randomUUID().toString(), languageCode: String? = null) {
        if (!isInitialized) return
        stop()

        val cleanText = cleanTextForSpeech(text)
        if (cleanText.isBlank()) return

        // Set language based on code or detected script
        if (languageCode != null && languageCode.startsWith("ur")) {
            tts?.language = Locale("ur", "PK")
        } else if (containsUrduScript(cleanText)) {
            val urResult = tts?.setLanguage(Locale("ur", "PK"))
            if (urResult == TextToSpeech.LANG_MISSING_DATA || urResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.US
            }
        } else {
            tts?.language = Locale.US
        }

        val params = Bundle()
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id)
        _isSpeaking.value = true
        _currentSpeakingId.value = id
        tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, params, id)
    }

    fun stop() {
        tts?.stop()
        _isSpeaking.value = false
        _currentSpeakingId.value = null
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

    private fun containsUrduScript(text: String): Boolean {
        // Arabic/Urdu Unicode block: 0600-06FF
        return text.any { it.code in 0x0600..0x06FF }
    }
}
