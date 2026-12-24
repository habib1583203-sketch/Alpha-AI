package com.example.viewmodel

import android.content.Context
import android.graphics.Bitmap
import com.example.data.network.BrowseSearchBundle
import com.example.data.network.CurrencyAndUnitConverterService
import com.example.data.network.CurrencyConversionOutcome
import com.example.data.network.DictionaryOutcome
import com.example.data.network.DictionaryService
import com.example.data.network.FunContentItem
import com.example.data.network.FunContentKind
import com.example.data.network.FunContentLanguage
import com.example.data.network.OnlineTranslationOutcome
import com.example.data.network.OnlineTranslatorService
import com.example.data.network.PrayerTimesOutcome
import com.example.data.network.PrayerTimesService
import com.example.data.network.QuotesJokesFactsService
import com.example.data.network.QuranOutcome
import com.example.data.network.QuranService
import com.example.data.network.RealPhotoSearchOutcome
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SearchResult
import com.example.data.network.UnitConversionResult
import com.example.data.network.WebPageContent
import com.example.data.network.WebSearchOutcome
import com.example.data.network.WeatherService
import com.example.data.repository.AiRepository
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.SmartPersonality
import com.example.model.WeatherInfo
import com.example.util.CreativeStudioMode
import com.example.util.CreativeStudioOutcome
import com.example.util.CreativeStudioService
import com.example.util.NetworkMonitor

/**
 * Abstraction over concrete external services and Gemini repositories used by [ChatViewModel].
 * Production uses [LiveCapabilityServiceGateway]; unit/Robolectric tests can substitute a fake
 * gateway to assert exact routing, duplicate-call prevention, offline fallback, and regeneration.
 */
interface CapabilityServiceGateway {
    fun isNetworkOnline(): Boolean
    fun getCachedWeather(city: String): WeatherInfo?
    suspend fun fetchWeather(city: String): Result<WeatherInfo>
    fun getCachedCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome?
    suspend fun convertCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome
    fun convertUnit(amount: Double, from: String, to: String): Result<UnitConversionResult>
    fun getCachedPrayerTimes(city: String, country: String?): PrayerTimesOutcome.Cached?
    suspend fun fetchPrayerTimes(city: String, country: String?): PrayerTimesOutcome
    fun getCachedQuran(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome.Cached?
    suspend fun fetchQuranPassage(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome
    fun getCachedDictionary(word: String): DictionaryOutcome.Cached?
    suspend fun lookupDictionary(word: String): DictionaryOutcome
    suspend fun translateOnline(
        text: String,
        sourceLanguage: String?,
        targetLanguage: String
    ): OnlineTranslationOutcome
    suspend fun fetchFunContent(
        kind: FunContentKind,
        preferUrdu: Boolean,
        language: FunContentLanguage,
        allowNetwork: Boolean
    ): FunContentItem
    fun getCachedWebSearch(query: String, count: Int): WebSearchOutcome.Success?
    suspend fun searchAndBrowseWeb(query: String, count: Int, fetchTopPages: Int): BrowseSearchBundle
    suspend fun searchRealPhotographs(query: String, limit: Int): RealPhotoSearchOutcome
    suspend fun generateOrEditImage(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode,
        sourceBitmap: Bitmap?
    ): CreativeStudioOutcome
    suspend fun generateImageWithPollinations(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode,
        dataSaving: Boolean = false
    ): CreativeStudioOutcome = CreativeStudioOutcome.Failed(
        reason = "Pollinations image generation provider is not configured in this gateway.",
        mayRequireBlazeBilling = false
    )
    suspend fun generateGeminiStream(
        prompt: String,
        recentHistory: List<Pair<String, String>>,
        preferredName: String?,
        activeMemories: List<String>,
        weatherContext: WeatherInfo?,
        searchResults: List<SearchResult>,
        fetchedWebPages: List<WebPageContent>,
        searchStatusNote: String?,
        attachmentBitmap: Bitmap?,
        attachmentBytes: ByteArray?,
        attachmentMimeType: String?,
        attachmentTextContent: String?,
        attachmentName: String?,
        autoDetectLanguage: Boolean,
        preferredLanguage: String,
        publicCreatorRecords: List<AdminKnowledgeRecord>,
        publicCreatorMedia: List<AdminMediaRecord>,
        preferredPersonality: SmartPersonality,
        automationContextNote: String?,
        dataSaving: Boolean = false,
        onChunk: (String) -> Unit
    ): String
    suspend fun translateWithGemini(
        text: String,
        sourceLanguageName: String?,
        targetLanguageName: String,
        dataSaving: Boolean
    ): Result<String>
}

class LiveCapabilityServiceGateway(
    private val aiRepository: AiRepository,
    private val networkMonitor: NetworkMonitor?
) : CapabilityServiceGateway {
    override fun isNetworkOnline(): Boolean = networkMonitor?.isCurrentlyConnected() ?: true

    override fun getCachedWeather(city: String): WeatherInfo? = WeatherService.getCachedWeather(city)

    override suspend fun fetchWeather(city: String): Result<WeatherInfo> = WeatherService.fetchWeather(city)

    override fun getCachedCurrency(
        amount: Double,
        from: String,
        to: String
    ): CurrencyConversionOutcome? = CurrencyAndUnitConverterService.getCachedCurrency(amount, from, to)

    override suspend fun convertCurrency(
        amount: Double,
        from: String,
        to: String
    ): CurrencyConversionOutcome = CurrencyAndUnitConverterService.convertCurrency(amount, from, to)

    override fun convertUnit(
        amount: Double,
        from: String,
        to: String
    ): Result<UnitConversionResult> = CurrencyAndUnitConverterService.convertUnit(amount, from, to)

    override fun getCachedPrayerTimes(city: String, country: String?): PrayerTimesOutcome.Cached? =
        PrayerTimesService.getCachedPrayerTimes(city, country)

    override suspend fun fetchPrayerTimes(city: String, country: String?): PrayerTimesOutcome =
        PrayerTimesService.fetchPrayerTimes(city = city, country = country)

    override fun getCachedQuran(
        surahNumber: Int,
        ayahNumber: Int?,
        limitAyahs: Int
    ): QuranOutcome.Cached? = QuranService.getCachedQuran(surahNumber, ayahNumber, limitAyahs)

    override suspend fun fetchQuranPassage(
        surahNumber: Int,
        ayahNumber: Int?,
        limitAyahs: Int
    ): QuranOutcome = QuranService.fetchPassage(surahNumber, ayahNumber, limitAyahs)

    override fun getCachedDictionary(word: String): DictionaryOutcome.Cached? =
        DictionaryService.getCachedEntry(word)

    override suspend fun lookupDictionary(word: String): DictionaryOutcome =
        DictionaryService.lookup(word)

    override suspend fun translateOnline(
        text: String,
        sourceLanguage: String?,
        targetLanguage: String
    ): OnlineTranslationOutcome = OnlineTranslatorService.translate(
        text = text,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage
    )

    override suspend fun fetchFunContent(
        kind: FunContentKind,
        preferUrdu: Boolean,
        language: FunContentLanguage,
        allowNetwork: Boolean
    ): FunContentItem = QuotesJokesFactsService.fetch(
        kind = kind,
        preferUrdu = preferUrdu,
        language = language,
        allowNetwork = allowNetwork
    )

    override fun getCachedWebSearch(query: String, count: Int): WebSearchOutcome.Success? =
        RealTimeSearchService.getCachedSearch(query, count = count)

    override suspend fun searchAndBrowseWeb(
        query: String,
        count: Int,
        fetchTopPages: Int
    ): BrowseSearchBundle = RealTimeSearchService.searchAndBrowse(
        query = query,
        count = count,
        fetchTopPages = fetchTopPages
    )

    override suspend fun searchRealPhotographs(query: String, limit: Int): RealPhotoSearchOutcome =
        RealTimeSearchService.searchRealPhotographs(query, limit = limit)

    override suspend fun generateOrEditImage(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode,
        sourceBitmap: Bitmap?
    ): CreativeStudioOutcome = CreativeStudioService.generateOrEditImage(
        context = context,
        userId = userId,
        userPrompt = userPrompt,
        mode = mode,
        sourceBitmap = sourceBitmap
    )

    override suspend fun generateImageWithPollinations(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode,
        dataSaving: Boolean
    ): CreativeStudioOutcome = CreativeStudioService.requestPollinationsImageGeneration(
        context = context,
        userId = userId,
        userPrompt = userPrompt,
        mode = mode,
        dataSaving = dataSaving
    )

    override suspend fun generateGeminiStream(
        prompt: String,
        recentHistory: List<Pair<String, String>>,
        preferredName: String?,
        activeMemories: List<String>,
        weatherContext: WeatherInfo?,
        searchResults: List<SearchResult>,
        fetchedWebPages: List<WebPageContent>,
        searchStatusNote: String?,
        attachmentBitmap: Bitmap?,
        attachmentBytes: ByteArray?,
        attachmentMimeType: String?,
        attachmentTextContent: String?,
        attachmentName: String?,
        autoDetectLanguage: Boolean,
        preferredLanguage: String,
        publicCreatorRecords: List<AdminKnowledgeRecord>,
        publicCreatorMedia: List<AdminMediaRecord>,
        preferredPersonality: SmartPersonality,
        automationContextNote: String?,
        dataSaving: Boolean,
        onChunk: (String) -> Unit
    ): String = aiRepository.generateStream(
        prompt = prompt,
        recentHistory = recentHistory,
        preferredName = preferredName,
        activeMemories = activeMemories,
        weatherContext = weatherContext,
        searchResults = searchResults,
        fetchedWebPages = fetchedWebPages,
        searchStatusNote = searchStatusNote,
        attachmentBitmap = attachmentBitmap,
        attachmentBytes = attachmentBytes,
        attachmentMimeType = attachmentMimeType,
        attachmentTextContent = attachmentTextContent,
        attachmentName = attachmentName,
        autoDetectLanguage = autoDetectLanguage,
        preferredLanguage = preferredLanguage,
        publicCreatorRecords = publicCreatorRecords,
        publicCreatorMedia = publicCreatorMedia,
        preferredPersonality = preferredPersonality,
        automationContextNote = automationContextNote,
        dataSaving = dataSaving,
        onChunk = onChunk
    )

    override suspend fun translateWithGemini(
        text: String,
        sourceLanguageName: String?,
        targetLanguageName: String,
        dataSaving: Boolean
    ): Result<String> = aiRepository.translateText(
        text = text,
        sourceLanguageName = sourceLanguageName,
        targetLanguageName = targetLanguageName,
        dataSaving = dataSaving
    )
}
