package com.example.viewmodel

import androidx.lifecycle.ViewModel
import com.example.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class SettingsViewModel : ViewModel() {
    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun updateLanguage(lang: String, code: String = "en-US") {
        _settings.update { it.copy(language = lang, speechLanguageCode = code) }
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
}
