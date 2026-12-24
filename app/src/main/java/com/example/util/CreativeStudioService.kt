package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.data.network.FirebaseWorkerAuthTokenProvider
import com.example.data.network.PollinationsImageConfig
import com.example.data.network.PollinationsImageOutcome
import com.example.data.network.PollinationsImageService
import com.example.data.network.WorkerAuthTokenProvider
import com.example.data.network.WorkerImageGenerationResponse
import com.example.data.network.WorkerProxyConfig
import com.example.data.network.WorkerProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID

enum class CreativeStudioMode(val label: String, val badge: String) {
    IMAGE_GENERATION("AI Image Generation", "AI-Generated Image"),
    PHOTO_EDIT("AI Photo Editing", "AI-Edited Image"),
    BACKGROUND_REPLACEMENT("Background Replacement", "AI Background Edit"),
    PHOTO_RESTORATION("Photo Restoration & Enhancement", "AI Restored Photo"),
    LOGO_POSTER_BANNER("Logo / Poster / Banner Design", "AI-Generated Design"),
    UI_DESIGN_MOCKUP("Website & App UI Mockup", "AI UI Design Preview")
}

sealed interface CreativeStudioOutcome {
    data class Success(
        val localFilePath: String,
        val fileName: String,
        val sizeBytes: Long,
        val mode: CreativeStudioMode,
        val caption: String,
        val refinedPrompt: String,
        val mimeType: String = "image/png"
    ) : CreativeStudioOutcome

    data class Failed(
        val reason: String,
        val mayRequireBlazeBilling: Boolean = false
    ) : CreativeStudioOutcome
}

/**
 * System 4 — Creative Studio Engine.
 * Image generation/editing is currently excluded (`IMAGE_GENERATION_ENABLED = false`).
 * Authentic real-photo search (`/v1/proxy/image-search` & Wikimedia Commons) and
 * multimodal Vision AI analysis remain active.
 */
object CreativeStudioService {
    const val IMAGE_GENERATION_ENABLED = false
    const val DISABLED_MESSAGE =
        "AI image generation and editing are currently disabled by default in this version of Alpha AI. You can enable the optional free Pollinations text-to-image provider in Settings → Image Generation, search authentic real photographs (for example, \"show real photos of K2 mountain\"), or attach an image to analyze it with Vision AI."

    @Volatile
    private var workerTokenProvider: WorkerAuthTokenProvider? = null
    @Volatile
    private var workerConfigOverrideForTesting: WorkerProxyConfig? = null

    fun initWorkerClient(context: Context) {
        workerTokenProvider = FirebaseWorkerAuthTokenProvider(context)
    }

    internal fun setWorkerClientForTesting(
        config: WorkerProxyConfig?,
        tokenProvider: WorkerAuthTokenProvider?
    ) {
        workerConfigOverrideForTesting = config
        workerTokenProvider = tokenProvider
    }

    internal fun resetWorkerClientForTesting() {
        workerConfigOverrideForTesting = null
        workerTokenProvider = null
    }

    fun currentWorkerConfig(): WorkerProxyConfig =
        workerConfigOverrideForTesting ?: WorkerProxyConfig.fromBuildConfig()

    fun isRealPhotoSearchRequest(prompt: String): Boolean {
        val lower = prompt.lowercase()
        if (lower.contains("generate ") || lower.contains("create an image") ||
            lower.contains("draw ") || lower.contains("ai image") || lower.contains("logo") ||
            lower.contains("poster") || lower.contains("banner") || lower.contains("thumbnail")
        ) {
            return false
        }
        return lower.contains("real photo") ||
            lower.contains("real photograph") ||
            lower.contains("authentic photo") ||
            lower.contains("actual photo") ||
            lower.contains("real picture") ||
            lower.contains("image search") ||
            lower.contains("search photo") ||
            lower.contains("find a photo") ||
            lower.contains("find real photos") ||
            lower.contains("show real photos") ||
            lower.contains("wikimedia")
    }

    fun detectCreativeMode(
        prompt: String,
        hasSourceImageInTurnOrHistory: Boolean
    ): CreativeStudioMode? {
        val lower = prompt.lowercase().trim()
        if (lower.isBlank()) return null
        if (isRealPhotoSearchRequest(lower)) return null

        // Avoid hijacking creator photo lookup
        val mentionsCreator = lower.contains("habibullah") || lower.contains("creator") || lower.contains("banane wala")
        if (mentionsCreator && (lower.contains("photo") || lower.contains("pic") || lower.contains("tasveer"))) {
            return null
        }

        // Edit / restore / background follow-up when a source image exists
        val asksBackground = lower.contains("background") || lower.contains("backdrop") || lower.contains("remove bg") || lower.contains("change the scene")
        val asksRestore = lower.contains("restore") || lower.contains("enhance") || lower.contains("upscale") || lower.contains("fix blurry") || lower.contains("colorize")
        val asksEditVerb = lower.contains("edit this") || lower.contains("edit the") || lower.contains("modify this") ||
            lower.contains("change the ") || lower.contains("make the ") || lower.contains("add a ") || lower.contains("replace ") ||
            lower.contains("turn this into") || lower.contains("restyle")

        if (hasSourceImageInTurnOrHistory) {
            if (asksBackground) return CreativeStudioMode.BACKGROUND_REPLACEMENT
            if (asksRestore) return CreativeStudioMode.PHOTO_RESTORATION
            if (asksEditVerb) return CreativeStudioMode.PHOTO_EDIT
        }

        // Explicit design / image generation requests
        val hasCreateVerb = lower.contains("create ") || lower.contains("generate ") ||
            lower.contains("design ") || lower.contains("draw ") ||
            lower.contains("make ") || lower.contains("render ") ||
            lower.contains("illustrate ") || lower.contains("banao") || lower.contains("bana do")

        if (hasCreateVerb && (lower.contains("logo") || lower.contains("poster") || lower.contains("banner") || lower.contains("thumbnail") || lower.contains("flyer"))) {
            return CreativeStudioMode.LOGO_POSTER_BANNER
        }

        if (hasCreateVerb && (lower.contains("ui design") || lower.contains("ui mockup") || lower.contains("app mockup") || lower.contains("website mockup") || lower.contains("screen mockup"))) {
            return CreativeStudioMode.UI_DESIGN_MOCKUP
        }

        if ((hasCreateVerb && (lower.contains("image") || lower.contains("picture") || lower.contains("artwork") ||
                lower.contains("illustration") || lower.contains("portrait") || lower.contains("wallpaper") ||
                lower.contains("tasveer") || lower.contains("sketch"))) ||
            lower.startsWith("imagine ") ||
            lower.startsWith("generate image") ||
            lower.startsWith("create image")
        ) {
            return CreativeStudioMode.IMAGE_GENERATION
        }

        if (hasSourceImageInTurnOrHistory && (asksBackground || asksRestore)) {
            return if (asksBackground) CreativeStudioMode.BACKGROUND_REPLACEMENT else CreativeStudioMode.PHOTO_RESTORATION
        }

        return null
    }

    fun buildCreativePrompt(prompt: String, mode: CreativeStudioMode): String {
        return when (mode) {
            CreativeStudioMode.IMAGE_GENERATION ->
                "Create a crisp, high-resolution, visually cohesive image matching this request: $prompt"
            CreativeStudioMode.PHOTO_EDIT ->
                "Edit the provided image accurately while keeping subject identity and natural lighting consistent. Edit instruction: $prompt"
            CreativeStudioMode.BACKGROUND_REPLACEMENT ->
                "Preserve the main foreground subject cleanly and replace/restyle the background seamlessly as requested: $prompt"
            CreativeStudioMode.PHOTO_RESTORATION ->
                "Restore, denoise, sharpen details, and enhance lighting/clarity faithfully without distorting the original subject: $prompt"
            CreativeStudioMode.LOGO_POSTER_BANNER ->
                "Create a clean, balanced professional graphic design (logo, poster, banner, or thumbnail) with strong composition and typography cues: $prompt"
            CreativeStudioMode.UI_DESIGN_MOCKUP ->
                "Design a crisp modern mobile or website UI mockup preview showing clear visual hierarchy, readable layout, and cohesive palette: $prompt"
        }
    }

    fun decodeBitmapFromPath(path: String?, maxDimension: Int = 1024): Bitmap? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDimension || bounds.outHeight / sampleSize > maxDimension) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: Exception) {
            null
        }
    }

    private fun detectDecodedImageFormat(bytes: ByteArray): Pair<String, String>? {
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) {
            return "image/jpeg" to "jpg"
        }
        if (bytes.size >= 8 &&
            (bytes[0].toInt() and 0xFF) == 0x89 &&
            (bytes[1].toInt() and 0xFF) == 0x50 &&
            (bytes[2].toInt() and 0xFF) == 0x4E &&
            (bytes[3].toInt() and 0xFF) == 0x47
        ) {
            return "image/png" to "png"
        }
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp" to "webp"
        }
        return null
    }

    suspend fun generateOrEditImage(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode,
        sourceBitmap: Bitmap? = null
    ): CreativeStudioOutcome = withContext(Dispatchers.IO) {
        if (!IMAGE_GENERATION_ENABLED) {
            return@withContext CreativeStudioOutcome.Failed(
                reason = DISABLED_MESSAGE,
                mayRequireBlazeBilling = false
            )
        }
        return@withContext CreativeStudioOutcome.Failed(
            reason = DISABLED_MESSAGE,
            mayRequireBlazeBilling = false
        )
    }

    /**
     * Authenticated client adapter for `POST /v1/proxy/image` on the Cloudflare Worker.
     * Validates image magic bytes, keeps credentials strictly server-side, and returns honest failures.
     */
    suspend fun requestWorkerImageGeneration(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode = CreativeStudioMode.IMAGE_GENERATION,
        aspectRatio: String = "1:1",
        config: WorkerProxyConfig = currentWorkerConfig(),
        tokenProvider: WorkerAuthTokenProvider
    ): CreativeStudioOutcome = withContext(Dispatchers.IO) {
        val refinedPrompt = buildCreativePrompt(userPrompt, mode)
        when (
            val response = WorkerProxyService.requestImageGeneration(
                prompt = refinedPrompt,
                aspectRatio = aspectRatio,
                config = config,
                tokenProvider = tokenProvider
            )
        ) {
            is WorkerImageGenerationResponse.Success -> {
                val decodedBytes = response.imageBase64?.let { rawB64 ->
                    runCatching { Base64.decode(rawB64, Base64.DEFAULT) }.getOrNull()
                }
                val detectedFormat = decodedBytes?.let { detectDecodedImageFormat(it) }
                if (decodedBytes != null && decodedBytes.isNotEmpty() && detectedFormat != null) {
                    val (mimeType, ext) = detectedFormat
                    val safeUserDir = userId.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
                    val outDir = File(context.filesDir, "creative_studio/$safeUserDir").apply { mkdirs() }
                    val fileName = "alpha_worker_${mode.name.lowercase()}_${UUID.randomUUID().toString().take(8)}.$ext"
                    val outFile = File(outDir, fileName)
                    outFile.writeBytes(decodedBytes)
                    CreativeStudioOutcome.Success(
                        localFilePath = outFile.absolutePath,
                        fileName = fileName,
                        sizeBytes = outFile.length(),
                        mode = mode,
                        caption = "Generated via Cloudflare Worker (${response.model}).",
                        refinedPrompt = refinedPrompt,
                        mimeType = mimeType
                    )
                } else {
                    CreativeStudioOutcome.Failed(
                        reason = "Cloudflare Worker returned an invalid or unsupported image payload.",
                        mayRequireBlazeBilling = false
                    )
                }
            }
            is WorkerImageGenerationResponse.Disabled -> CreativeStudioOutcome.Failed(
                reason = response.reason,
                mayRequireBlazeBilling = false
            )
            is WorkerImageGenerationResponse.Unconfigured -> CreativeStudioOutcome.Failed(
                reason = response.reason,
                mayRequireBlazeBilling = false
            )
            is WorkerImageGenerationResponse.AuthRequired -> CreativeStudioOutcome.Failed(
                reason = response.reason,
                mayRequireBlazeBilling = false
            )
            is WorkerImageGenerationResponse.AppCheckFailed -> CreativeStudioOutcome.Failed(
                reason = response.reason,
                mayRequireBlazeBilling = false
            )
            is WorkerImageGenerationResponse.QuotaExceeded -> CreativeStudioOutcome.Failed(
                reason = response.reason,
                mayRequireBlazeBilling = false
            )
            is WorkerImageGenerationResponse.Failed -> CreativeStudioOutcome.Failed(
                reason = response.reason,
                mayRequireBlazeBilling = false
            )
        }
    }

    /**
     * Optional keyless text-to-image adapter backed by Pollinations (`https://image.pollinations.ai/prompt/`).
     * Strictly independent from Gemini, Llama, and the Cloudflare Worker proxy.
     * Rejects photo-editing modes honestly and saves files only when valid image bytes are verified.
     */
    suspend fun requestPollinationsImageGeneration(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode = CreativeStudioMode.IMAGE_GENERATION,
        dataSaving: Boolean = false,
        config: PollinationsImageConfig = PollinationsImageConfig(),
        httpClient: OkHttpClient? = null
    ): CreativeStudioOutcome = withContext(Dispatchers.IO) {
        if (mode in setOf(
                CreativeStudioMode.PHOTO_EDIT,
                CreativeStudioMode.BACKGROUND_REPLACEMENT,
                CreativeStudioMode.PHOTO_RESTORATION
            )
        ) {
            return@withContext CreativeStudioOutcome.Failed(
                reason = "Pollinations supports text-to-image generation only and cannot edit, restore, or replace backgrounds in existing photos. You can still attach a photo to analyze it with Vision AI.",
                mayRequireBlazeBilling = false
            )
        }

        val cleanedPrompt = userPrompt.trim()
        when (
            val outcome = PollinationsImageService.generateImage(
                prompt = cleanedPrompt,
                dataSaving = dataSaving,
                config = config,
                httpClient = httpClient
            )
        ) {
            is PollinationsImageOutcome.Success -> {
                val image = outcome.image
                val verifiedFormat = detectDecodedImageFormat(image.bytes)
                if (image.bytes.size < PollinationsImageService.MIN_VALID_IMAGE_BYTES || verifiedFormat == null) {
                    return@withContext CreativeStudioOutcome.Failed(
                        reason = "Pollinations returned invalid or corrupted image data (${image.bytes.size} bytes). No image was saved.",
                        mayRequireBlazeBilling = false
                    )
                }
                val (mimeType, ext) = verifiedFormat
                val safeUserDir = userId.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
                val outDir = File(context.filesDir, "creative_studio/$safeUserDir").apply { mkdirs() }
                val fileName = "alpha_pollinations_${mode.name.lowercase()}_${UUID.randomUUID().toString().take(8)}.$ext"
                val outFile = File(outDir, fileName)
                outFile.writeBytes(image.bytes)
                val modelNote = image.modelUsed?.let { " (model: $it)" } ?: ""
                CreativeStudioOutcome.Success(
                    localFilePath = outFile.absolutePath,
                    fileName = fileName,
                    sizeBytes = outFile.length(),
                    mode = mode,
                    caption = "Generated with Pollinations$modelNote — optional free public text-to-image endpoint (separate from Gemini text AI).",
                    refinedPrompt = cleanedPrompt,
                    mimeType = mimeType
                )
            }
            is PollinationsImageOutcome.RateLimited -> CreativeStudioOutcome.Failed(
                reason = outcome.reason,
                mayRequireBlazeBilling = false
            )
            is PollinationsImageOutcome.PaymentOrCooldownRequired -> CreativeStudioOutcome.Failed(
                reason = outcome.reason,
                mayRequireBlazeBilling = false
            )
            is PollinationsImageOutcome.Failed -> CreativeStudioOutcome.Failed(
                reason = outcome.reason,
                mayRequireBlazeBilling = false
            )
        }
    }
}
