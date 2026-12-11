package com.example.data.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.data.*
import org.json.JSONObject
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.util.concurrent.ConcurrentHashMap

sealed class E2EESendResult {
    data class DeliveredImmediately(
        val messageId: String,
        val localChatMessage: ChatMessage,
        val envelope: EncryptedMessageEnvelope
    ) : E2EESendResult()

    data class QueuedOnServerForOfflineRecipient(
        val messageId: String,
        val localChatMessage: ChatMessage,
        val envelope: EncryptedMessageEnvelope,
        val expiresAt: Long
    ) : E2EESendResult()

    data class Error(val reason: String) : E2EESendResult()
}

object E2EEMessagingManager {

    private const val TAG = "E2EEMessaging"
    private const val PREFS_NAME = "nillbook_e2ee_keystore"
    private const val KEY_PREFIX_PRIV = "priv_key_"
    private const val KEY_PREFIX_PUB = "pub_key_"

    private var sharedPreferences: SharedPreferences? = null

    // Cache of public keys fetched from Firestore /directory_entries keyed by phone or UID
    private val directoryPublicKeys = ConcurrentHashMap<String, String>()
    private val localPrivateKeys = ConcurrentHashMap<String, PrivateKey>()

    fun initialize(context: Context) {
        sharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun registerDirectoryPublicKey(identifier: String, publicKeyBase64: String) {
        if (identifier.isNotBlank() && publicKeyBase64.isNotBlank()) {
            directoryPublicKeys[identifier] = publicKeyBase64
        }
    }

    fun getOrCreatePublicKeyBase64(identifier: String): String {
        val kp = getOrCreateKeyPairForUser(identifier)
        return CryptoUtils.encodePublicKey(kp.public)
    }

    fun getOrCreateKeyPairForUser(identifier: String): KeyPair {
        val safeKey = identifier.ifBlank { "default_user" }
        val prefs = sharedPreferences
        val storedPriv = prefs?.getString(KEY_PREFIX_PRIV + safeKey, null)
        val storedPub = prefs?.getString(KEY_PREFIX_PUB + safeKey, null)

        if (storedPriv != null && storedPub != null) {
            try {
                val priv = CryptoUtils.decodePrivateKey(storedPriv)
                val pub = CryptoUtils.decodePublicKey(storedPub)
                directoryPublicKeys[safeKey] = storedPub
                localPrivateKeys[safeKey] = priv
                return KeyPair(pub, priv)
            } catch (e: Exception) {
                Log.w(TAG, "Regenerating corrupted keypair for $safeKey: ${e.message}")
            }
        }

        val keyPair = CryptoUtils.generateECKeyPair()
        val pubBase64 = CryptoUtils.encodePublicKey(keyPair.public)
        val privBase64 = CryptoUtils.encodePrivateKey(keyPair.private)

        prefs?.edit()
            ?.putString(KEY_PREFIX_PRIV + safeKey, privBase64)
            ?.putString(KEY_PREFIX_PUB + safeKey, pubBase64)
            ?.apply()

        directoryPublicKeys[safeKey] = pubBase64
        localPrivateKeys[safeKey] = keyPair.private
        return keyPair
    }

    fun getRecipientPublicKey(recipientPhone: String, recipientUid: String? = null): PublicKey? {
        val pubBase64 = directoryPublicKeys[recipientPhone]
            ?: recipientUid?.let { directoryPublicKeys[it] }
            ?: run {
                // Local fallback keypair for peer/group encryption if directory key isn't synced yet
                CryptoUtils.encodePublicKey(getOrCreateKeyPairForUser(recipientPhone).public)
            }
        return try {
            CryptoUtils.decodePublicKey(pubBase64)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode recipient public key: ${e.message}")
            null
        }
    }

    fun sendE2EEMessage(
        sender: User,
        recipientPhone: String,
        recipientName: String,
        plaintext: String,
        attachmentUrl: String? = null,
        attachmentType: String? = null,
        audioDuration: Int? = null,
        replyToText: String? = null,
        isRecipientOnline: Boolean = true,
        recipientUid: String? = null
    ): E2EESendResult {
        try {
            val keyOwner = sender.id.ifBlank { sender.phone }
            val senderKeyPair = getOrCreateKeyPairForUser(keyOwner)
            val senderPriv = senderKeyPair.private

            val recipientPub = getRecipientPublicKey(recipientPhone, recipientUid)
                ?: return E2EESendResult.Error("Recipient public key not found")

            val sharedSecret = CryptoUtils.computeSharedSecret(senderPriv, recipientPub)
            val aesKey = CryptoUtils.deriveAesKey(sharedSecret)

            val payloadObj = JSONObject().apply {
                put("text", plaintext)
                put("timestamp", System.currentTimeMillis())
                put("senderName", sender.name)
                put("senderPhone", sender.phone)
                put("attachmentUrl", attachmentUrl ?: "")
                put("attachmentType", attachmentType ?: "")
                put("audioDuration", audioDuration ?: 0)
                put("replyToText", replyToText ?: "")
            }

            val (ivBase64, ciphertextBase64) = CryptoUtils.encryptString(payloadObj.toString(), aesKey)
            val senderPubBase64 = CryptoUtils.encodePublicKey(senderKeyPair.public)

            val envelope = EncryptedMessageEnvelope(
                senderId = sender.id,
                senderPhone = sender.phone,
                recipientId = recipientUid ?: recipientPhone,
                recipientPhone = recipientPhone,
                senderPublicKeyBase64 = senderPubBase64,
                ivBase64 = ivBase64,
                ciphertextBase64 = ciphertextBase64,
                timestamp = System.currentTimeMillis(),
                expiresAt = System.currentTimeMillis() + ServerMessageRelayQueue.MAX_RETENTION_TTL_MS
            )

            val localMessage = ChatMessage(
                id = envelope.messageId,
                text = plaintext,
                timestamp = "Just now",
                isFromMe = true,
                channel = MessageChannel.INTERNET,
                status = if (isRecipientOnline) MessageDeliveryStatus.SENT else MessageDeliveryStatus.SENDING,
                attachmentUrl = attachmentUrl,
                attachmentType = attachmentType,
                audioDurationSeconds = audioDuration,
                replyToText = replyToText,
                isEncrypted = true,
                encryptionAlgorithm = "AES-256-GCM / ECDH-P256"
            )

            return if (recipientUid != null) {
                ServerMessageRelayQueue.enqueueEnvelope(envelope)
                E2EESendResult.QueuedOnServerForOfflineRecipient(
                    envelope.messageId,
                    localMessage,
                    envelope,
                    envelope.expiresAt
                )
            } else {
                ServerMessageRelayQueue.enqueueEnvelope(envelope)
                E2EESendResult.QueuedOnServerForOfflineRecipient(
                    envelope.messageId,
                    localMessage,
                    envelope,
                    envelope.expiresAt
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "E2EE Encryption error: ${e.message}", e)
            return E2EESendResult.Error("Encryption failed: ${e.localizedMessage}")
        }
    }

    fun decryptEnvelopeOnDevice(
        envelope: EncryptedMessageEnvelope,
        recipientIdentifier: String
    ): ChatMessage? {
        try {
            val recipientKeyPair = getOrCreateKeyPairForUser(recipientIdentifier)
            val recipientPriv = recipientKeyPair.private
            val senderPub = CryptoUtils.decodePublicKey(envelope.senderPublicKeyBase64)
            val sharedSecret = CryptoUtils.computeSharedSecret(recipientPriv, senderPub)
            val aesKey = CryptoUtils.deriveAesKey(sharedSecret)

            val decryptedJson = CryptoUtils.decryptString(envelope.ciphertextBase64, envelope.ivBase64, aesKey)
            val payload = JSONObject(decryptedJson)

            val text = payload.optString("text", "")
            val senderPhone = payload.optString("senderPhone").takeIf { it.isNotBlank() } ?: envelope.senderPhone
            val attachmentUrl = payload.optString("attachmentUrl").takeIf { it.isNotEmpty() }
            val attachmentType = payload.optString("attachmentType").takeIf { it.isNotEmpty() }
            val audioDuration = payload.optInt("audioDuration", 0).takeIf { it > 0 }
            val replyToText = payload.optString("replyToText").takeIf { it.isNotEmpty() }

            return ChatMessage(
                id = envelope.messageId,
                text = text,
                timestamp = "Just now",
                isFromMe = false,
                channel = MessageChannel.INTERNET,
                status = MessageDeliveryStatus.DELIVERED,
                attachmentUrl = attachmentUrl,
                attachmentType = attachmentType,
                audioDurationSeconds = audioDuration,
                replyToText = replyToText,
                replyToSender = senderPhone,
                isEncrypted = true,
                encryptionAlgorithm = "AES-256-GCM / ECDH-P256"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Decryption failure (invalid key/tag): ${e.message}")
            return null
        }
    }

    fun syncPendingOfflineMessages(recipientIdentifier: String): List<ChatMessage> {
        val pending = ServerMessageRelayQueue.getPendingEnvelopesForRecipient(recipientIdentifier)
        val decryptedList = mutableListOf<ChatMessage>()
        for (envelope in pending) {
            val decrypted = decryptEnvelopeOnDevice(envelope, recipientIdentifier)
            if (decrypted != null) {
                decryptedList.add(decrypted)
                ServerMessageRelayQueue.acknowledgeDelivery(envelope.messageId)
            }
        }
        return decryptedList
    }
}
