package com.example.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

enum class AutonomousTaskType(val label: String) {
    WEB_SEARCH("Live Web Search"),
    CODE_EXECUTION("Code Sandbox Run"),
    IMAGE_GENERATION("Creative Studio Image"),
    EMAIL_DRAFT("Draft & Send Email"),
    DOCUMENT_AUTOMATION("Document Creation & Edit"),
    FILE_ORGANIZATION("Organize User Files"),
    PROJECT_SCAFFOLD("Multi-File Coding Project"),
    SCHEDULED_REMINDER("Schedule Background Reminder"),
    STUDY_REMINDER("Schedule Study Reminder"),
    CLOUD_MEMORY_SYNC("Cloud Memory Sync"),
    DELETE_USER_DATA("Delete User Data")
}

enum class AutonomousTaskStatus(val label: String) {
    AWAITING_CONFIRMATION("Awaiting Approval"),
    QUEUED("Queued"),
    RUNNING("Running"),
    SUCCEEDED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

data class AutonomousTask(
    val id: String = UUID.randomUUID().toString(),
    val type: AutonomousTaskType,
    val title: String,
    val description: String,
    val targetSummary: String,
    val permissionOrRiskNote: String,
    val status: AutonomousTaskStatus = AutonomousTaskStatus.AWAITING_CONFIRMATION,
    val resultSummary: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

class AutonomousTaskManager(private val scope: CoroutineScope) {
    private val _pendingConfirmation = MutableStateFlow<AutonomousTask?>(null)
    val pendingConfirmation: StateFlow<AutonomousTask?> = _pendingConfirmation.asStateFlow()

    private val _taskQueue = MutableStateFlow<List<AutonomousTask>>(emptyList())
    val taskQueue: StateFlow<List<AutonomousTask>> = _taskQueue.asStateFlow()

    private val _taskHistory = MutableStateFlow<List<AutonomousTask>>(emptyList())
    val taskHistory: StateFlow<List<AutonomousTask>> = _taskHistory.asStateFlow()

    private val confirmationGateMutex = Mutex()
    private val pendingDecisions = mutableMapOf<String, CompletableDeferred<Boolean>>()
    private val activeJobs = mutableMapOf<String, Job>()

    /**
     * Presents a consequential action to the user via Confirmation Sheet before queueing or executing.
     * Suspends until the user explicitly approves or cancels.
     */
    suspend fun requestUserConfirmation(
        type: AutonomousTaskType,
        title: String,
        description: String,
        targetSummary: String,
        permissionOrRiskNote: String
    ): AutonomousTask? {
        val task = AutonomousTask(
            type = type,
            title = title,
            description = description,
            targetSummary = targetSummary,
            permissionOrRiskNote = permissionOrRiskNote,
            status = AutonomousTaskStatus.AWAITING_CONFIRMATION
        )

        val approved = confirmationGateMutex.withLock {
            val deferred = CompletableDeferred<Boolean>()
            pendingDecisions[task.id] = deferred
            _pendingConfirmation.value = task
            try {
                deferred.await()
            } finally {
                pendingDecisions.remove(task.id)
                if (_pendingConfirmation.value?.id == task.id) {
                    _pendingConfirmation.value = null
                }
            }
        }

        return if (approved) {
            val queued = task.copy(
                status = AutonomousTaskStatus.QUEUED,
                updatedAtMs = System.currentTimeMillis()
            )
            _taskQueue.update { it + queued }
            queued
        } else {
            val cancelled = task.copy(
                status = AutonomousTaskStatus.CANCELLED,
                resultSummary = "Cancelled by user before execution.",
                updatedAtMs = System.currentTimeMillis()
            )
            prependHistory(cancelled)
            null
        }
    }

    fun approvePendingTask(taskId: String) {
        pendingDecisions[taskId]?.complete(true)
    }

    fun rejectPendingTask(taskId: String) {
        pendingDecisions[taskId]?.complete(false)
    }

    /**
     * Executes an approved/queued task in a trackable coroutine Job that supports live cancellation.
     */
    fun <T> launchApprovedTask(
        task: AutonomousTask,
        onComplete: suspend (Result<T>) -> String,
        block: suspend () -> T
    ): Job {
        val job = scope.launch {
            updateQueueTask(task.id) {
                it.copy(status = AutonomousTaskStatus.RUNNING, updatedAtMs = System.currentTimeMillis())
            }
            try {
                val value = block()
                val summary = onComplete(Result.success(value))
                finishTask(task.id, AutonomousTaskStatus.SUCCEEDED, summary)
            } catch (e: CancellationException) {
                finishTask(task.id, AutonomousTaskStatus.CANCELLED, "Cancelled while running.")
                throw e
            } catch (e: Exception) {
                val failureMsg = onComplete(Result.failure(e))
                finishTask(
                    task.id,
                    AutonomousTaskStatus.FAILED,
                    failureMsg.ifBlank { e.localizedMessage ?: "Task failed." }
                )
            } finally {
                activeJobs.remove(task.id)
            }
        }
        activeJobs[task.id] = job
        return job
    }

    fun cancelTask(taskId: String) {
        pendingDecisions[taskId]?.let {
            it.complete(false)
            return
        }
        val runningJob = activeJobs.remove(taskId)
        if (runningJob != null) {
            runningJob.cancel()
            finishTask(taskId, AutonomousTaskStatus.CANCELLED, "Task cancelled by user.")
            return
        }
        val queuedTask = _taskQueue.value.find { it.id == taskId }
        if (queuedTask != null) {
            finishTask(taskId, AutonomousTaskStatus.CANCELLED, "Removed from queue before start.")
        }
    }

    fun clearHistory() {
        _taskHistory.value = emptyList()
    }

    private fun updateQueueTask(taskId: String, transform: (AutonomousTask) -> AutonomousTask) {
        _taskQueue.update { list ->
            list.map { if (it.id == taskId) transform(it) else it }
        }
    }

    private fun finishTask(taskId: String, finalStatus: AutonomousTaskStatus, summary: String) {
        val existing = _taskQueue.value.find { it.id == taskId }
        _taskQueue.update { list -> list.filterNot { it.id == taskId } }
        if (existing != null) {
            prependHistory(
                existing.copy(
                    status = finalStatus,
                    resultSummary = summary,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    private fun prependHistory(task: AutonomousTask) {
        _taskHistory.update { current ->
            (listOf(task) + current.filterNot { it.id == task.id }).take(40)
        }
    }
}
