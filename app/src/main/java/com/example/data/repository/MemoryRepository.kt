package com.example.data.repository

import android.util.Log
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID

data class MemoryItem(
    val id: String = UUID.randomUUID().toString(),
    val category: String = "preferences",
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

class MemoryRepository(
    private val firestore: FirebaseFirestore,
    private val userId: String
) {
    private val memoryCollection = firestore.collection("users").document(userId).collection("memory")

    fun observeMemory(): Flow<List<MemoryItem>> = callbackFlow {
        if (userId.isBlank()) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }

        val listener = memoryCollection.orderBy("createdAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e("MemoryRepo", "Listen failed", error)
                    return@addSnapshotListener
                }
                val items = snapshot?.documents?.mapNotNull { doc ->
                    try {
                        MemoryItem(
                            id = doc.getString("id") ?: doc.id,
                            category = doc.getString("category") ?: "preferences",
                            content = doc.getString("content") ?: "",
                            createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis()
                        )
                    } catch (e: Exception) {
                        null
                    }
                } ?: emptyList()
                trySend(items)
            }

        awaitClose { listener.remove() }
    }

    suspend fun addMemory(category: String, content: String): Result<Unit> = runCatching {
        if (userId.isBlank()) throw IllegalStateException("User not authenticated")
        val id = UUID.randomUUID().toString()
        val data = mapOf(
            "id" to id,
            "category" to category,
            "content" to content,
            "createdAt" to System.currentTimeMillis()
        )
        memoryCollection.document(id).set(data).await()
    }

    suspend fun deleteMemory(memoryId: String): Result<Unit> = runCatching {
        if (userId.isBlank()) throw IllegalStateException("User not authenticated")
        memoryCollection.document(memoryId).delete().await()
    }
}
