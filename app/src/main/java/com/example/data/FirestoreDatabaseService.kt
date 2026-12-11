package com.example.data

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.security.EncryptedMessageEnvelope
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.tasks.await
import java.util.UUID

class FirestoreDatabaseService(context: Context) {

    private val appContext = context.applicationContext
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(
        appContext.getString(R.string.firestore_database_id)
    )

    companion object {
        private const val TAG = "FirestoreDbService"
        private const val COL_USERS = "users"
        private const val COL_DIRECTORY = "directory_entries"
        private const val COL_CONTACTS = "contacts"
        private const val COL_CALL_LOGS = "call_logs"
        private const val COL_MESSAGES = "messages"
        private const val COL_FRIENDSHIPS = "friendships"
        private const val COL_ENCRYPTED_RELAY = "encrypted_relay"
        private const val COL_ONLINE_CALLS = "online_calls"
        private const val COL_AUDIO_CHUNKS = "audio_chunks"
    }

    fun observeUserProfile(uid: String): Flow<FsUserProfile?> = callbackFlow {
        val reg = db.collection(COL_USERS).document(uid)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.GET, "$COL_USERS/$uid")
                    trySend(null)
                    return@addSnapshotListener
                }
                val profile = snap?.takeIf { it.exists() }?.toObject(FsUserProfile::class.java)
                trySend(profile)
            }
        awaitClose { reg.remove() }
    }

    suspend fun getUserProfileOnce(uid: String): FsUserProfile? {
        return try {
            val snap = db.collection(COL_USERS).document(uid).get().await()
            if (snap.exists()) snap.toObject(FsUserProfile::class.java) else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.GET, "$COL_USERS/$uid")
            null
        }
    }

    suspend fun saveUserProfileAndDirectory(
        uid: String,
        user: User,
        publicKeyBase64: String?
    ): Result<Unit> {
        return try {
            val userDocRef = db.collection(COL_USERS).document(uid)
            val existingUser = userDocRef.get().await()
            val fixedUser = user.copy(id = uid)
            if (existingUser.exists()) {
                userDocRef.update(FsUserProfile.updateMap(fixedUser, publicKeyBase64)).await()
            } else {
                userDocRef.set(FsUserProfile.createMap(fixedUser, publicKeyBase64)).await()
            }

            val dirRef = db.collection(COL_DIRECTORY).document(uid)
            val existingDir = dirRef.get().await()
            if (existingDir.exists()) {
                dirRef.update(FsDirectoryEntry.updateMap(fixedUser, publicKeyBase64)).await()
            } else {
                dirRef.set(FsDirectoryEntry.createMap(fixedUser, publicKeyBase64)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.WRITE, "$COL_USERS/$uid")
            Result.failure(e)
        }
    }

    fun observeDirectoryEntries(): Flow<List<FsDirectoryEntry>> = callbackFlow {
        val reg = db.collection(COL_DIRECTORY)
            .limit(200)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, COL_DIRECTORY)
                    return@addSnapshotListener
                }
                val list = snap?.documents?.mapNotNull { it.toObject(FsDirectoryEntry::class.java) }.orEmpty()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    suspend fun lookupDirectoryByPhone(e164: String): FsDirectoryEntry? {
        return try {
            val snap = db.collection(COL_DIRECTORY)
                .whereEqualTo("phone", e164)
                .limit(1)
                .get()
                .await()
            val direct = snap.documents.firstOrNull()?.toObject(FsDirectoryEntry::class.java)
            if (direct != null) return direct

            val digits = e164.filter { it.isDigit() }
            if (digits.length < 7) return null
            val tail = digits.takeLast(10)
            val allSnap = db.collection(COL_DIRECTORY).limit(200).get().await()
            allSnap.documents
                .mapNotNull { it.toObject(FsDirectoryEntry::class.java) }
                .firstOrNull { entry ->
                    val entryDigits = entry.phone.filter { it.isDigit() }
                    entryDigits == digits || (entryDigits.length >= 7 && entryDigits.takeLast(10) == tail)
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.LIST, COL_DIRECTORY)
            null
        }
    }

    fun observeContacts(uid: String): Flow<List<Contact>> = callbackFlow {
        val path = "$COL_USERS/$uid/$COL_CONTACTS"
        val reg = db.collection(COL_USERS).document(uid).collection(COL_CONTACTS)
            .orderBy("name")
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, path)
                    return@addSnapshotListener
                }
                val items = snap?.documents?.mapNotNull { it.toObject(FsContact::class.java)?.toContact() }.orEmpty()
                trySend(items)
            }
        awaitClose { reg.remove() }
    }

    suspend fun upsertContact(uid: String, contact: Contact) {
        val safeId = sanitizeDocId(contact.id.ifBlank { UUID.randomUUID().toString() })
        val path = "$COL_USERS/$uid/$COL_CONTACTS/$safeId"
        try {
            val ref = db.collection(COL_USERS).document(uid).collection(COL_CONTACTS).document(safeId)
            val snap = ref.get().await()
            if (snap.exists()) {
                ref.update(FsContact.updateMap(contact)).await()
            } else {
                ref.set(FsContact.createMap(uid, contact)).await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.WRITE, path)
        }
    }

    suspend fun batchUpsertContacts(uid: String, contacts: List<Contact>) {
        if (contacts.isEmpty()) return
        val path = "$COL_USERS/$uid/$COL_CONTACTS"
        try {
            val colRef = db.collection(COL_USERS).document(uid).collection(COL_CONTACTS)
            val existingSnap = colRef.get().await()
            val existingById = existingSnap.documents.associateBy { it.id }

            val chunks = contacts.filter { it.phone.isNotBlank() }.chunked(400)
            for (chunk in chunks) {
                val batch = db.batch()
                var writes = 0
                for (contact in chunk) {
                    val safeId = sanitizeDocId(contact.id.ifBlank { UUID.randomUUID().toString() })
                    val ref = colRef.document(safeId)
                    val existingDoc = existingById[safeId]
                    if (existingDoc == null) {
                        batch.set(ref, FsContact.createMap(uid, contact))
                        writes++
                    } else {
                        val wasReg = existingDoc.getBoolean("isRegisteredOnNillBook") ?: false
                        val wasOnline = existingDoc.getBoolean("isOnline") ?: false
                        if (wasReg != contact.isRegisteredOnNillBook || wasOnline != contact.isOnline) {
                            batch.update(ref, FsContact.updateMap(contact))
                            writes++
                        }
                    }
                }
                if (writes > 0) {
                    batch.commit().await()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.WRITE, path)
        }
    }

    suspend fun deleteContact(uid: String, contactId: String) {
        val safeId = sanitizeDocId(contactId)
        val path = "$COL_USERS/$uid/$COL_CONTACTS/$safeId"
        try {
            db.collection(COL_USERS).document(uid).collection(COL_CONTACTS).document(safeId).delete().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    fun observeCallLogs(uid: String): Flow<List<CallLogEntry>> = callbackFlow {
        val path = "$COL_USERS/$uid/$COL_CALL_LOGS"
        val reg = db.collection(COL_USERS).document(uid).collection(COL_CALL_LOGS)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(100)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, path)
                    return@addSnapshotListener
                }
                val items = snap?.documents?.mapNotNull { it.toObject(FsCallLog::class.java)?.toCallLogEntry() }.orEmpty()
                trySend(items)
            }
        awaitClose { reg.remove() }
    }

    suspend fun addCallLog(uid: String, log: CallLogEntry) {
        val safeId = sanitizeDocId(log.id.ifBlank { "log_${UUID.randomUUID().toString().take(8)}" })
        val path = "$COL_USERS/$uid/$COL_CALL_LOGS/$safeId"
        try {
            db.collection(COL_USERS).document(uid).collection(COL_CALL_LOGS)
                .document(safeId)
                .set(FsCallLog.createMap(uid, log))
                .await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.CREATE, path)
        }
    }

    suspend fun clearCallLogs(uid: String) {
        val path = "$COL_USERS/$uid/$COL_CALL_LOGS"
        try {
            val snap = db.collection(COL_USERS).document(uid).collection(COL_CALL_LOGS).get().await()
            val batch = db.batch()
            snap.documents.forEach { batch.delete(it.reference) }
            if (!snap.isEmpty) batch.commit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    fun observeMessages(uid: String): Flow<List<FsMessage>> = callbackFlow {
        val path = "$COL_USERS/$uid/$COL_MESSAGES"
        val reg = db.collection(COL_USERS).document(uid).collection(COL_MESSAGES)
            .orderBy("createdAt", Query.Direction.ASCENDING)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, path)
                    return@addSnapshotListener
                }
                val list = snap?.documents?.mapNotNull { it.toObject(FsMessage::class.java) }.orEmpty()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    suspend fun saveMessage(uid: String, convPhone: String, contactName: String, msg: ChatMessage) {
        val safeId = sanitizeDocId(msg.id.ifBlank { "msg_${UUID.randomUUID().toString().take(8)}" })
        val path = "$COL_USERS/$uid/$COL_MESSAGES/$safeId"
        try {
            db.collection(COL_USERS).document(uid).collection(COL_MESSAGES)
                .document(safeId)
                .set(FsMessage.createMap(uid, convPhone, contactName, msg))
                .await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.CREATE, path)
        }
    }

    suspend fun updateMessage(
        uid: String,
        messageId: String,
        newText: String? = null,
        newStatus: MessageDeliveryStatus? = null,
        isEdited: Boolean? = null
    ) {
        val safeId = sanitizeDocId(messageId)
        val path = "$COL_USERS/$uid/$COL_MESSAGES/$safeId"
        val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
        if (newText != null) updates["text"] = newText.take(4096)
        if (newStatus != null) updates["status"] = newStatus.name
        if (isEdited != null) updates["isEdited"] = isEdited
        try {
            val ref = db.collection(COL_USERS).document(uid).collection(COL_MESSAGES).document(safeId)
            val snap = ref.get().await()
            if (snap.exists()) {
                ref.update(updates).await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    suspend fun deleteMessage(uid: String, messageId: String) {
        val safeId = sanitizeDocId(messageId)
        val path = "$COL_USERS/$uid/$COL_MESSAGES/$safeId"
        try {
            db.collection(COL_USERS).document(uid).collection(COL_MESSAGES).document(safeId).delete().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    suspend fun deleteMessagesForConversation(uid: String, convPhone: String) {
        val path = "$COL_USERS/$uid/$COL_MESSAGES"
        try {
            val snap = db.collection(COL_USERS).document(uid).collection(COL_MESSAGES)
                .whereEqualTo("conversationPhone", convPhone)
                .get()
                .await()
            val batch = db.batch()
            snap.documents.forEach { batch.delete(it.reference) }
            if (!snap.isEmpty) batch.commit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    fun observeFriendships(uid: String): Flow<List<FsFriendship>> {
        val sentFlow = callbackFlow {
            val reg = db.collection(COL_FRIENDSHIPS)
                .whereEqualTo("requesterId", uid)
                .addSnapshotListener { snap, error ->
                    if (error != null) {
                        FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, COL_FRIENDSHIPS)
                        return@addSnapshotListener
                    }
                    val list = snap?.documents?.mapNotNull { it.toObject(FsFriendship::class.java) }.orEmpty()
                    trySend(list)
                }
            awaitClose { reg.remove() }
        }
        val receivedFlow = callbackFlow {
            val reg = db.collection(COL_FRIENDSHIPS)
                .whereEqualTo("addresseeId", uid)
                .addSnapshotListener { snap, error ->
                    if (error != null) {
                        FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, COL_FRIENDSHIPS)
                        return@addSnapshotListener
                    }
                    val list = snap?.documents?.mapNotNull { it.toObject(FsFriendship::class.java) }.orEmpty()
                    trySend(list)
                }
            awaitClose { reg.remove() }
        }
        return combine(sentFlow, receivedFlow) { sent, received ->
            (sent + received).distinctBy { it.id }
        }
    }

    suspend fun sendFriendRequest(requesterUid: String, addresseeUid: String) {
        val pair = listOf(requesterUid, addresseeUid).sorted()
        val docId = sanitizeDocId("f_${pair[0]}_${pair[1]}")
        val path = "$COL_FRIENDSHIPS/$docId"
        try {
            val data = mapOf(
                "requesterId" to requesterUid,
                "addresseeId" to addresseeUid,
                "status" to "PENDING",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection(COL_FRIENDSHIPS).document(docId).set(data).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.CREATE, path)
        }
    }

    suspend fun acceptFriendRequest(friendshipId: String) {
        val safeId = sanitizeDocId(friendshipId)
        val path = "$COL_FRIENDSHIPS/$safeId"
        try {
            db.collection(COL_FRIENDSHIPS).document(safeId).update(
                mapOf(
                    "status" to "ACCEPTED",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    suspend fun deleteFriendship(friendshipId: String) {
        val safeId = sanitizeDocId(friendshipId)
        val path = "$COL_FRIENDSHIPS/$safeId"
        try {
            db.collection(COL_FRIENDSHIPS).document(safeId).delete().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    suspend fun enqueueEncryptedRelay(
        envelope: EncryptedMessageEnvelope,
        recipientUid: String
    ): Boolean {
        val safeId = sanitizeDocId(envelope.messageId)
        val path = "$COL_ENCRYPTED_RELAY/$safeId"
        return try {
            val payload = mapOf(
                "senderId" to envelope.senderId,
                "senderPhone" to envelope.senderPhone.take(40),
                "recipientUid" to recipientUid,
                "recipientPhone" to envelope.recipientPhone.take(40),
                "senderPublicKeyBase64" to envelope.senderPublicKeyBase64,
                "ivBase64" to envelope.ivBase64,
                "ciphertextBase64" to envelope.ciphertextBase64,
                "expiresAtEpochMs" to envelope.expiresAt,
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection(COL_ENCRYPTED_RELAY).document(safeId).set(payload).await()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.CREATE, path)
            false
        }
    }

    fun observeIncomingEncryptedRelay(uid: String): Flow<List<FsEncryptedRelay>> = callbackFlow {
        val reg = db.collection(COL_ENCRYPTED_RELAY)
            .whereEqualTo("recipientUid", uid)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, COL_ENCRYPTED_RELAY)
                    return@addSnapshotListener
                }
                val list = snap?.documents?.mapNotNull { it.toObject(FsEncryptedRelay::class.java) }.orEmpty()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    suspend fun deleteRelayMessage(messageId: String) {
        val safeId = sanitizeDocId(messageId)
        val path = "$COL_ENCRYPTED_RELAY/$safeId"
        try {
            db.collection(COL_ENCRYPTED_RELAY).document(safeId).delete().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    suspend fun createOnlineCallSession(
        callId: String,
        callerId: String,
        callerName: String,
        callerPhone: String,
        calleeId: String,
        calleeName: String,
        calleePhone: String,
        mode: CallMode
    ): Result<Unit> {
        val safeId = sanitizeDocId(callId)
        val path = "$COL_ONLINE_CALLS/$safeId"
        return try {
            val payload = mapOf(
                "callerId" to callerId,
                "callerName" to callerName.ifBlank { "NillBook Caller" }.take(120),
                "callerPhone" to callerPhone.take(40),
                "calleeId" to calleeId,
                "calleeName" to calleeName.ifBlank { "NillBook User" }.take(120),
                "calleePhone" to calleePhone.take(40),
                "mode" to mode.name,
                "status" to "CALLING",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection(COL_ONLINE_CALLS).document(safeId).set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateOnlineCallStatus(callId: String, status: String): Result<Unit> {
        val safeId = sanitizeDocId(callId)
        val path = "$COL_ONLINE_CALLS/$safeId"
        return try {
            db.collection(COL_ONLINE_CALLS).document(safeId).update(
                mapOf(
                    "status" to status,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    fun observeIncomingOnlineCalls(uid: String): Flow<List<FsOnlineCall>> = callbackFlow {
        val reg = db.collection(COL_ONLINE_CALLS)
            .whereEqualTo("calleeId", uid)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, COL_ONLINE_CALLS)
                    return@addSnapshotListener
                }
                val ringing = snap?.documents
                    ?.mapNotNull { it.toObject(FsOnlineCall::class.java) }
                    ?.filter { it.status == "CALLING" || it.status == "RINGING" }
                    .orEmpty()
                trySend(ringing)
            }
        awaitClose { reg.remove() }
    }

    fun observeOnlineCall(callId: String): Flow<FsOnlineCall?> = callbackFlow {
        val safeId = sanitizeDocId(callId)
        val path = "$COL_ONLINE_CALLS/$safeId"
        val reg = db.collection(COL_ONLINE_CALLS).document(safeId)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.GET, path)
                    return@addSnapshotListener
                }
                trySend(snap?.takeIf { it.exists() }?.toObject(FsOnlineCall::class.java))
            }
        awaitClose { reg.remove() }
    }

    suspend fun sendOnlineAudioChunk(
        callId: String,
        senderId: String,
        recipientUid: String,
        seq: Int,
        audioBase64: String
    ) {
        val safeCallId = sanitizeDocId(callId)
        val chunkId = sanitizeDocId("${senderId.take(16)}_$seq")
        val path = "$COL_ONLINE_CALLS/$safeCallId/$COL_AUDIO_CHUNKS/$chunkId"
        try {
            val payload = mapOf(
                "senderId" to senderId,
                "recipientUid" to recipientUid,
                "seq" to seq,
                "audioBase64" to audioBase64.take(32768),
                "createdAt" to FieldValue.serverTimestamp()
            )
            db.collection(COL_ONLINE_CALLS).document(safeCallId)
                .collection(COL_AUDIO_CHUNKS).document(chunkId)
                .set(payload)
                .await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.CREATE, path)
        }
    }

    fun observeOnlineAudioChunks(callId: String, myUid: String): Flow<List<FsOnlineAudioChunk>> = callbackFlow {
        val safeCallId = sanitizeDocId(callId)
        val path = "$COL_ONLINE_CALLS/$safeCallId/$COL_AUDIO_CHUNKS"
        val reg = db.collection(COL_ONLINE_CALLS).document(safeCallId)
            .collection(COL_AUDIO_CHUNKS)
            .whereEqualTo("recipientUid", myUid)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    FirestoreErrorHandler.handleFirestoreError(error, OperationType.LIST, path)
                    return@addSnapshotListener
                }
                val chunks = snap?.documents
                    ?.mapNotNull { it.toObject(FsOnlineAudioChunk::class.java) }
                    ?.sortedBy { it.seq }
                    .orEmpty()
                trySend(chunks)
            }
        awaitClose { reg.remove() }
    }

    suspend fun deleteOnlineAudioChunk(callId: String, chunkId: String) {
        val safeCallId = sanitizeDocId(callId)
        val safeChunkId = sanitizeDocId(chunkId)
        val path = "$COL_ONLINE_CALLS/$safeCallId/$COL_AUDIO_CHUNKS/$safeChunkId"
        try {
            db.collection(COL_ONLINE_CALLS).document(safeCallId)
                .collection(COL_AUDIO_CHUNKS).document(safeChunkId)
                .delete()
                .await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, path)
        }
    }

    suspend fun deleteUserAccountData(uid: String) {
        try {
            clearCallLogs(uid)
            val contactsSnap = db.collection(COL_USERS).document(uid).collection(COL_CONTACTS).get().await()
            val msgSnap = db.collection(COL_USERS).document(uid).collection(COL_MESSAGES).get().await()
            val batch = db.batch()
            contactsSnap.documents.forEach { batch.delete(it.reference) }
            msgSnap.documents.forEach { batch.delete(it.reference) }
            batch.delete(db.collection(COL_DIRECTORY).document(uid))
            batch.delete(db.collection(COL_USERS).document(uid))
            batch.commit().await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirestoreErrorHandler.handleFirestoreError(e, OperationType.DELETE, "$COL_USERS/$uid")
            Log.e(TAG, "Failed full user delete: ${e.message}", e)
        }
    }

    private fun sanitizeDocId(raw: String): String {
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9_.-]"), "_").take(120)
        return cleaned.ifBlank { UUID.randomUUID().toString() }
    }
}
