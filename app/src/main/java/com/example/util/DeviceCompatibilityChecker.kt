package com.example.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs

data class DeviceHardwareReport(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val freeStorageMb: Long,
    val cpuCores: Int,
    val supportedAbis: List<String>,
    val sdkInt: Int,
    val supports64Bit: Boolean,
    val lightweightLocalLlmEligible: Boolean,
    val localModelBundled: Boolean = false,
    val readinessLabel: String,
    val explanation: String
)

object DeviceCompatibilityChecker {
    private const val MIN_RAM_MB_FOR_LIGHTWEIGHT_LLM = 4096L
    private const val MIN_FREE_STORAGE_MB = 2048L

    fun evaluateReadiness(
        totalRamMb: Long,
        freeStorageMb: Long,
        supports64Bit: Boolean,
        sdkInt: Int
    ): Pair<Boolean, String> {
        val eligible = totalRamMb >= MIN_RAM_MB_FOR_LIGHTWEIGHT_LLM &&
            freeStorageMb >= MIN_FREE_STORAGE_MB &&
            supports64Bit &&
            sdkInt >= Build.VERSION_CODES.Q

        val reasons = mutableListOf<String>()
        if (totalRamMb < MIN_RAM_MB_FOR_LIGHTWEIGHT_LLM) {
            reasons.add("needs >= 4 GB RAM (detected ${totalRamMb} MB)")
        }
        if (freeStorageMb < MIN_FREE_STORAGE_MB) {
            reasons.add("needs >= 2 GB free storage (detected ${freeStorageMb} MB)")
        }
        if (!supports64Bit) {
            reasons.add("64-bit ABI (arm64-v8a) required")
        }
        if (sdkInt < Build.VERSION_CODES.Q) {
            reasons.add("Android 10+ required")
        }

        val summary = if (eligible) {
            "Hardware meets lightweight on-device model requirements (${totalRamMb} MB RAM, ${freeStorageMb} MB free, 64-bit). No offline LLM weights are bundled in this APK; Offline Mode uses local Room memories, chats, notes, flashcards, and clock."
        } else {
            "Hardware is limited for on-device LLM inference (${reasons.joinToString("; ")}). Offline Mode uses local Room memories, past chats, study notes, flashcards, and clock reliably without heavy weights."
        }
        return eligible to summary
    }

    fun inspect(context: Context): DeviceHardwareReport {
        val memInfo = ActivityManager.MemoryInfo()
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        try {
            activityManager?.getMemoryInfo(memInfo)
        } catch (_: Exception) {
        }

        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(0L)
        val availRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)

        val freeStorageMb = try {
            val stat = StatFs(context.filesDir.absolutePath)
            (stat.availableBytes / (1024L * 1024L)).coerceAtLeast(0L)
        } catch (_: Exception) {
            0L
        }

        val abis = try {
            Build.SUPPORTED_ABIS?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        val supports64Bit = abis.any { it.contains("64") }
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val sdkInt = Build.VERSION.SDK_INT

        val (eligible, explanation) = evaluateReadiness(
            totalRamMb = totalRamMb,
            freeStorageMb = freeStorageMb,
            supports64Bit = supports64Bit,
            sdkInt = sdkInt
        )

        val label = if (eligible) {
            "Hardware Eligible (Offline Engine Active • No LLM Bundled)"
        } else {
            "Room Offline Engine Active (Hardware Limited for Local LLM)"
        }

        return DeviceHardwareReport(
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            freeStorageMb = freeStorageMb,
            cpuCores = cpuCores,
            supportedAbis = abis,
            sdkInt = sdkInt,
            supports64Bit = supports64Bit,
            lightweightLocalLlmEligible = eligible,
            localModelBundled = false,
            readinessLabel = label,
            explanation = explanation
        )
    }
}
