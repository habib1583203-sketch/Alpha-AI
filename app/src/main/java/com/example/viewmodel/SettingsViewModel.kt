package com.example.viewmodel

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.model.AppSettings
import com.example.model.SmartPersonality
import com.example.model.SupportedLanguages
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val Context.alphaSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "alpha_app_settings"
)

class SettingsViewModel(
    appContext: Context? = null
) : ViewModel() {

    private val dataStore: DataStore<Preferences>? =
        appContext?.applicationContext?.alphaSettingsDataStore

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    @Volatile
    private var mutatedBeforeInitialLoad = false
    private var initialLoadJob: Job? = null
    private var lastPersistJob: Job? = null

    init {
        dataStore?.let { store ->
            initialLoadJob = viewModelScope.launch {
                val prefs = runCatching { store.data.first() }.getOrNull() ?: return@launch
                if (!mutatedBeforeInitialLoad) {
                    _settings.value = readSettingsFromPreferences(prefs)
                }
            }
        }
    }

    private fun readSettingsFromPreferences(prefs: Preferences): AppSettings {
        val defaults = AppSettings()
        val preferredLanguage = prefs[KEY_PREFERRED_LANGUAGE] ?: defaults.preferredLanguage
        val personalityId = SmartPersonality.fromId(
            prefs[KEY_PREFERRED_PERSONALITY_ID] ?: defaults.preferredPersonalityId
        ).id
        return defaults.copy(
            language = prefs[KEY_LANGUAGE] ?: preferredLanguage,
            speechLanguageCode = prefs[KEY_SPEECH_LANGUAGE_CODE] ?: defaults.speechLanguageCode,
            autoDetectLanguage = prefs[KEY_AUTO_DETECT_LANGUAGE] ?: defaults.autoDetectLanguage,
            preferredLanguage = preferredLanguage,
            secondaryTranslationLanguage = prefs[KEY_SECONDARY_TRANSLATION_LANGUAGE]
                ?: defaults.secondaryTranslationLanguage,
            alwaysShowTranslation = prefs[KEY_ALWAYS_SHOW_TRANSLATION] ?: defaults.alwaysShowTranslation,
            dataSaving = prefs[KEY_DATA_SAVING] ?: defaults.dataSaving,
            notificationsEnabled = prefs[KEY_NOTIFICATIONS_ENABLED] ?: defaults.notificationsEnabled,
            memoryEnabled = prefs[KEY_MEMORY_ENABLED] ?: defaults.memoryEnabled,
            preferredPersonalityId = personalityId,
            pollinationsImageGenerationEnabled = prefs[KEY_POLLINATIONS_IMAGE_ENABLED]
                ?: defaults.pollinationsImageGenerationEnabled
        )
    }

    private fun updateAndPersist(transform: (AppSettings) -> AppSettings) {
        mutatedBeforeInitialLoad = true
        var updatedSnapshot = _settings.value
        _settings.update { current ->
            transform(current).also { updatedSnapshot = it }
        }
        val store = dataStore ?: return
        lastPersistJob = viewModelScope.launch {
            runCatching {
                store.edit { prefs ->
                    prefs[KEY_LANGUAGE] = updatedSnapshot.language
                    prefs[KEY_SPEECH_LANGUAGE_CODE] = updatedSnapshot.speechLanguageCode
                    prefs[KEY_AUTO_DETECT_LANGUAGE] = updatedSnapshot.autoDetectLanguage
                    prefs[KEY_PREFERRED_LANGUAGE] = updatedSnapshot.preferredLanguage
                    prefs[KEY_SECONDARY_TRANSLATION_LANGUAGE] = updatedSnapshot.secondaryTranslationLanguage
                    prefs[KEY_ALWAYS_SHOW_TRANSLATION] = updatedSnapshot.alwaysShowTranslation
                    prefs[KEY_DATA_SAVING] = updatedSnapshot.dataSaving
                    prefs[KEY_NOTIFICATIONS_ENABLED] = updatedSnapshot.notificationsEnabled
                    prefs[KEY_MEMORY_ENABLED] = updatedSnapshot.memoryEnabled
                    prefs[KEY_PREFERRED_PERSONALITY_ID] = updatedSnapshot.preferredPersonalityId
                    prefs[KEY_POLLINATIONS_IMAGE_ENABLED] = updatedSnapshot.pollinationsImageGenerationEnabled
                }
            }
        }
    }

    fun updateLanguage(lang: String, code: String = "auto") {
        updatePreferredLanguage(lang, code)
    }

    fun toggleAutoDetectLanguage(enabled: Boolean) {
        updateAndPersist { current ->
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
        updateAndPersist {
            it.copy(
                preferredLanguage = lang,
                language = lang,
                speechLanguageCode = code
            )
        }
    }

    fun updateSecondaryTranslationLanguage(lang: String) {
        updateAndPersist {
            it.copy(secondaryTranslationLanguage = lang)
        }
    }

    fun toggleAlwaysShowTranslation(enabled: Boolean) {
        updateAndPersist { it.copy(alwaysShowTranslation = enabled) }
    }

    fun toggleDataSaving(enabled: Boolean) {
        updateAndPersist { it.copy(dataSaving = enabled) }
    }

    fun toggleNotifications(enabled: Boolean) {
        updateAndPersist { it.copy(notificationsEnabled = enabled) }
    }

    fun toggleMemoryEnabled(enabled: Boolean) {
        updateAndPersist { it.copy(memoryEnabled = enabled) }
    }

    fun updatePreferredPersonality(personalityId: String) {
        val resolved = SmartPersonality.fromId(personalityId)
        updateAndPersist { it.copy(preferredPersonalityId = resolved.id) }
    }

    fun togglePollinationsImageGeneration(enabled: Boolean) {
        updateAndPersist { it.copy(pollinationsImageGenerationEnabled = enabled) }
    }

    internal fun isInitialLoadPendingForTesting(): Boolean =
        initialLoadJob?.isActive == true

    internal fun isPersistPendingForTesting(): Boolean =
        lastPersistJob?.isActive == true

    companion object {
        private val KEY_LANGUAGE = stringPreferencesKey("language")
        private val KEY_SPEECH_LANGUAGE_CODE = stringPreferencesKey("speech_language_code")
        private val KEY_AUTO_DETECT_LANGUAGE = booleanPreferencesKey("auto_detect_language")
        private val KEY_PREFERRED_LANGUAGE = stringPreferencesKey("preferred_language")
        private val KEY_SECONDARY_TRANSLATION_LANGUAGE = stringPreferencesKey("secondary_translation_language")
        private val KEY_ALWAYS_SHOW_TRANSLATION = booleanPreferencesKey("always_show_translation")
        private val KEY_DATA_SAVING = booleanPreferencesKey("data_saving")
        private val KEY_NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        private val KEY_MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
        private val KEY_PREFERRED_PERSONALITY_ID = stringPreferencesKey("preferred_personality_id")
        private val KEY_POLLINATIONS_IMAGE_ENABLED = booleanPreferencesKey("pollinations_image_generation_enabled")

        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
                    return SettingsViewModel(context.applicationContext) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
