package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.firebase.OperationType
import com.example.data.firebase.handleFirestoreError
import com.example.data.model.AssistantMode
import com.example.data.model.ChatMessage
import com.example.data.model.Conversation
import com.example.data.model.UserProfile
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class FirestoreRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("L'utilisateur doit être connecté avec Google.")
    }

    fun observeUserProfile(userId: String): Flow<UserProfile?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Accès utilisateur invalide." }
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureUserProfile(user: FirebaseUser): Result<Unit> {
        val uid = user.uid
        val docPath = "users/$uid"
        return try {
            val activeUid = requireUserId()
            check(activeUid == uid) { "Session modifiée." }
            val docRef = db.collection("users").document(uid)
            val existing = docRef.get().await()
            if (!existing.exists()) {
                val safeName = user.displayName?.trim().orEmpty()
                    .ifBlank { user.email?.substringBefore("@")?.trim().orEmpty() }
                    .ifBlank { "Utilisateur Radja" }
                    .take(80)
                val payload = mapOf(
                    "userId" to uid,
                    "displayName" to safeName,
                    "email" to user.email?.trim()?.take(120)?.takeIf { it.isNotEmpty() },
                    "photoUrl" to user.photoUrl?.toString()?.take(500)?.takeIf { it.isNotEmpty() },
                    "preferredLanguage" to "fr",
                    "voiceAutoRead" to false,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                docRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateUserProfile(
        displayName: String,
        bio: String?,
        preferredLanguage: String,
        voiceAutoRead: Boolean
    ): Result<Unit> {
        val currentUid = auth.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$currentUid"
        return try {
            val uid = requireUserId()
            val cleanName = displayName.trim().take(80)
            require(cleanName.isNotEmpty()) { "Le nom affiché ne peut pas être vide." }
            val safeLang = if (preferredLanguage == "en") "en" else "fr"
            val cleanBio = bio?.trim()?.take(240).orEmpty()

            val updates = mapOf(
                "displayName" to cleanName,
                "bio" to cleanBio,
                "preferredLanguage" to safeLang,
                "voiceAutoRead" to voiceAutoRead,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("users").document(uid).update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    fun observeConversations(userId: String): Flow<List<Conversation>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Accès utilisateur invalide." }
        val path = "users/$uid/conversations"
        emitAll(
            db.collection("users").document(uid).collection("conversations")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        Conversation::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Accès utilisateur invalide." }
        require(conversationId.isNotBlank()) { "Identifiant de conversation requis." }
        val path = "users/$uid/conversations/$conversationId/messages"
        emitAll(
            db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val toLog = firestoreError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun allocateConversationId(): String {
        val uid = auth.currentUser?.uid
        return if (uid != null) {
            db.collection("users").document(uid).collection("conversations").document().id
        } else {
            java.util.UUID.randomUUID().toString()
        }
    }

    suspend fun createConversationWithFirstMessage(
        title: String,
        mode: AssistantMode,
        content: String,
        imageFileName: String? = null
    ): Result<String> = createConversationWithIdAndFirstMessage(
        conversationId = allocateConversationId(),
        title = title,
        mode = mode,
        content = content,
        imageFileName = imageFileName
    )

    suspend fun createConversationWithIdAndFirstMessage(
        conversationId: String,
        title: String,
        mode: AssistantMode,
        content: String,
        imageFileName: String? = null
    ): Result<String> {
        val currentUid = auth.currentUser?.uid ?: "unauthenticated"
        var docPath = "users/$currentUid/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            require(conversationId.isNotBlank()) { "Identifiant de conversation requis." }
            val convRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
            val msgRef = convRef.collection("messages").document()
            docPath = convRef.path

            val safeTitle = title.trim().ifBlank { "Nouvelle conversation" }.take(120)
            val safeContent = content.take(32000)
            val preview = safeContent.replace("\n", " ").trim().take(200)

            val convPayload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "category" to mode.wireKey,
                "lastMessagePreview" to preview,
                "messageCount" to 1L,
                "pinned" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )

            val msgPayload = mapOf(
                "userId" to uid,
                "conversationId" to convRef.id,
                "role" to "user",
                "content" to safeContent,
                "mode" to mode.wireKey,
                "imageFileName" to imageFileName?.take(120)?.takeIf { it.isNotBlank() },
                "createdAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            val batch = db.batch()
            batch.set(convRef, convPayload)
            batch.set(msgRef, msgPayload)
            batch.commit().await()
            Result.success(convRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun addMessageAndUpdateConversation(
        conversationId: String,
        role: String,
        content: String,
        mode: AssistantMode,
        imageFileName: String? = null
    ): Result<String> {
        val currentUid = auth.currentUser?.uid ?: "unauthenticated"
        var docPath = "users/$currentUid/conversations/$conversationId/messages"
        return try {
            val uid = requireUserId()
            require(conversationId.isNotBlank()) { "Conversation ID requis." }
            val convRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
            val msgRef = convRef.collection("messages").document()
            docPath = msgRef.path

            val safeRole = if (role == "model") "model" else "user"
            val safeContent = content.take(32000)
            val preview = safeContent.replace("\n", " ").trim().take(200)

            val msgPayload = mapOf(
                "userId" to uid,
                "conversationId" to conversationId,
                "role" to safeRole,
                "content" to safeContent,
                "mode" to mode.wireKey,
                "imageFileName" to imageFileName?.take(120)?.takeIf { it.isNotBlank() },
                "createdAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            val convUpdates = mapOf(
                "lastMessagePreview" to preview,
                "messageCount" to FieldValue.increment(1L),
                "updatedAt" to FieldValue.serverTimestamp()
            )

            val batch = db.batch()
            batch.set(msgRef, msgPayload)
            batch.update(convRef, convUpdates)
            batch.commit().await()
            Result.success(msgRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun togglePinConversation(conversationId: String, pinned: Boolean): Result<Unit> {
        val currentUid = auth.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$currentUid/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            require(conversationId.isNotBlank()) { "Conversation ID requis." }
            db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
                .update(
                    mapOf(
                        "pinned" to pinned,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun renameConversation(conversationId: String, newTitle: String): Result<Unit> {
        val currentUid = auth.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$currentUid/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            val cleanTitle = newTitle.trim().take(120)
            require(cleanTitle.isNotEmpty()) { "Le titre ne peut pas être vide." }
            db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
                .update(
                    mapOf(
                        "title" to cleanTitle,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteConversation(conversationId: String): Result<Unit> {
        val currentUid = auth.currentUser?.uid ?: "unauthenticated"
        val docPath = "users/$currentUid/conversations/$conversationId"
        return try {
            val uid = requireUserId()
            require(conversationId.isNotBlank()) { "Conversation ID requis." }
            val convRef = db.collection("users").document(uid)
                .collection("conversations").document(conversationId)
            val messagesSnap = convRef.collection("messages").get().await()

            val chunks = messagesSnap.documents.chunked(400)
            if (chunks.isEmpty()) {
                convRef.delete().await()
            } else {
                chunks.forEachIndexed { index, docs ->
                    val batch = db.batch()
                    docs.forEach { batch.delete(it.reference) }
                    if (index == chunks.lastIndex) {
                        batch.delete(convRef)
                    }
                    batch.commit().await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
