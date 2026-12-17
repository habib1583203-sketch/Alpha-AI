package com.example.viewmodel

import androidx.lifecycle.ViewModel
import com.example.model.AppSettings
import com.example.model.SupportedLanguages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class SettingsViewModel : ViewModel() {
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun updateLanguage(lang: String, code: String = "auto") {
        updatePreferredLanguage(lang, code)
    }

    fun toggleAutoDetectLanguage(enabled: Boolean) {
        _settings.update { current ->
            val updatedSpeechCode = if (enabled && current.preferredLanguage == SupportedLanguages.AUTO_OPTION) {
                "auto"
            } else {
                current.speechLanguageCode
            }
            current.copy(
                autoDetectLanguage = enabled,
                speechLanguageCode = updatedSpeechCode
            )
        }
    }

    fun updatePreferredLanguage(lang: String, code: String = "auto") {
        _settings.update {
            it.copy(
                preferredLanguage = lang,
                language = lang,
                speechLanguageCode = code
            )
        }
    }

    fun updateSecondaryTranslationLanguage(lang: String) {
        _settings.update {
            it.copy(secondaryTranslationLanguage = lang)
        }
    }

    fun toggleAlwaysShowTranslation(enabled: Boolean) {
        _settings.update { it.copy(alwaysShowTranslation = enabled) }
    }

    fun toggleDataSaving(enabled: Boolean) {
        _settings.update { it.copy(dataSaving = enabled) }
    }

    fun toggleNotifications(enabled: Boolean) {
        _settings.update { it.copy(notificationsEnabled = enabled) }
    }

    fun toggleMemoryEnabled(enabled: Boolean) {
        _settings.update { it.copy(memoryEnabled = enabled) }
    }

    fun updatePreferredPersonality(personalityId: String) {
        val resolved = com.example.model.SmartPersonality.fromId(personalityId)
        _settings.update { it.copy(preferredPersonalityId = resolved.id) }
    }
}
