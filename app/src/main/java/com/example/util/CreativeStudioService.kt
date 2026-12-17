package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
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
        val refinedPrompt: String
    ) : CreativeStudioOutcome

    data class Failed(
        val reason: String,
        val mayRequireBlazeBilling: Boolean = false
    ) : CreativeStudioOutcome
}

/**
 * System 4 — Creative Studio Engine powered by Firebase AI Logic (`gemini-nano-banana-2.1`).
 * Never generates fake/placeholder canvas images if the cloud image model is unavailable.
 */
object CreativeStudioService {
    private const val TAG = "CreativeStudioService"
    private const val IMAGE_MODEL_NAME = "gemini-nano-banana-2.1"
    private const val IMAGE_TIMEOUT_MS = 60_000L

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

    suspend fun generateOrEditImage(
        context: Context,
        userId: String,
        userPrompt: String,
        mode: CreativeStudioMode,
        sourceBitmap: Bitmap? = null
    ): CreativeStudioOutcome = withContext(Dispatchers.IO) {
        if (!ensureFirebaseInitialized(context)) {
            return@withContext CreativeStudioOutcome.Failed(
                reason = "Firebase is not initialized in this build, so Creative Studio cannot call the Gemini image model.",
                mayRequireBlazeBilling = false
            )
        }

        val refinedPrompt = buildCreativePrompt(userPrompt, mode)
        try {
            val model = Firebase.ai.generativeModel(
                modelName = IMAGE_MODEL_NAME,
                generationConfig = generationConfig {
                    responseModalities = listOf(ResponseModality.TEXT, ResponseModality.IMAGE)
                }
            )

            val response = withTimeout(IMAGE_TIMEOUT_MS) {
                model.generateContent(
                    content {
                        if (sourceBitmap != null) {
                            image(sourceBitmap)
                        }
                        text(refinedPrompt)
                    }
                )
            }

            val parts = response.candidates.firstOrNull()?.content?.parts.orEmpty()
            val generatedBitmap = parts.filterIsInstance<ImagePart>().firstOrNull()?.image
            val textCaption = response.text?.trim().orEmpty()

            if (generatedBitmap == null) {
                val hint = textCaption.ifBlank {
                    "The model completed without returning an image binary."
                }
                return@withContext CreativeStudioOutcome.Failed(
                    reason = "Creative Studio did not receive an image from $IMAGE_MODEL_NAME. $hint",
                    mayRequireBlazeBilling = false
                )
            }

            val safeUserDir = userId.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
            val outDir = File(context.filesDir, "creative_studio/$safeUserDir").apply { mkdirs() }
            val fileName = "alpha_${mode.name.lowercase()}_${UUID.randomUUID().toString().take(8)}.png"
            val outFile = File(outDir, fileName)
            FileOutputStream(outFile).use { stream ->
                generatedBitmap.compress(Bitmap.CompressFormat.PNG, 95, stream)
            }

            CreativeStudioOutcome.Success(
                localFilePath = outFile.absolutePath,
                fileName = fileName,
                sizeBytes = outFile.length(),
                mode = mode,
                caption = textCaption.ifBlank { "${mode.label} completed cleanly." },
                refinedPrompt = refinedPrompt
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Creative Studio generation failed", e)
            val msg = e.localizedMessage ?: "Image generation request failed."
            val lower = msg.lowercase()
            val billingLikely = lower.contains("billing") ||
                lower.contains("blaze") ||
                lower.contains("403") ||
                lower.contains("402") ||
                lower.contains("quota") ||
                lower.contains("permission")
            val clearReason = if (billingLikely) {
                "Creative Studio could not generate the image via Firebase AI Logic ($IMAGE_MODEL_NAME): $msg. Note: Firebase image generation models require the Firebase Blaze plan and valid App Check / API access."
            } else {
                "Creative Studio could not generate the image right now: $msg"
            }
            CreativeStudioOutcome.Failed(
                reason = clearReason,
                mayRequireBlazeBilling = billingLikely
            )
        }
    }
}
