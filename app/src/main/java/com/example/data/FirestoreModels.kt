package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName

@Keep
@IgnoreExtraProperties
data class FsUserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val email: String? = null,
    val phone: String = "",
    val username: String? = null,
    val gender: String? = null,
    val birthday: String? = null,
    val bio: String? = null,
    val about: String? = null,
    val location: String? = null,
    val photo: String? = null,
    val coverPhoto: String? = null,
    val showNumberPublic: Boolean = false,
    val presence: String? = "ONLINE",
    val simNumbers: List<String> = emptyList(),
    val publicKeyBase64: String? = null,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun toUser(): User = User(
        id = userId.ifBlank { id },
        name = name.ifBlank { "NillBook User" },
        email = email.orEmpty(),
        phone = phone,
        username = username?.ifBlank { null } ?: "caller_${(userId.ifBlank { id }).takeLast(4)}",
        gender = gender?.ifBlank { null } ?: "Prefer not to say",
        birthday = birthday?.ifBlank { null } ?: "1996-01-01",
        bio = bio?.ifBlank { null } ?: "Connecting on NILLBOOK caller directory.",
        about = about?.ifBlank { null } ?: "Verified Nill Book member. Using dual online & offline smart communication.",
        location = location?.ifBlank { null } ?: "",
        photo = photo?.takeIf { it.isNotBlank() },
        coverPhoto = coverPhoto?.takeIf { it.isNotBlank() },
        showNumberPublic = showNumberPublic,
        presence = try {
            UserPresence.valueOf(presence ?: "ONLINE")
        } catch (_: Exception) {
            UserPresence.ONLINE
        },
        lastSeen = "Just now",
        createdAt = createdAt?.toDate()?.toString()?.take(10) ?: "2025-01-01",
        simNumbers = simNumbers.filter { it.isNotBlank() }.take(4)
    )

    companion object {
        fun createMap(user: User, publicKeyBase64: String?): Map<String, Any> {
            val map = mutableMapOf<String, Any>(
                "userId" to user.id,
                "name" to user.name.ifBlank { "NillBook User" }.take(120),
                "phone" to user.phone.take(40),
                "showNumberPublic" to user.showNumberPublic,
                "presence" to user.presence.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (user.email.isNotBlank()) map["email"] = user.email.take(160)
            if (user.username.isNotBlank()) map["username"] = user.username.take(64)
            if (user.gender.isNotBlank()) map["gender"] = user.gender.take(40)
            if (user.birthday.isNotBlank()) map["birthday"] = user.birthday.take(32)
            if (user.bio.isNotBlank()) map["bio"] = user.bio.take(400)
            if (user.about.isNotBlank()) map["about"] = user.about.take(500)
            if (user.location.isNotBlank()) map["location"] = user.location.take(160)
            val cleanSims = user.simNumbers.map { it.trim().take(40) }.filter { it.isNotBlank() }.distinct().take(4)
            if (cleanSims.isNotEmpty()) map["simNumbers"] = cleanSims
            user.photo?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { map["photo"] = it.take(512) }
            user.coverPhoto?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { map["coverPhoto"] = it.take(512) }
            publicKeyBase64?.takeIf { it.isNotBlank() }?.let { map["publicKeyBase64"] = it.take(512) }
            return map
        }

        fun updateMap(user: User, publicKeyBase64: String?): Map<String, Any> {
            val map = mutableMapOf<String, Any>(
                "name" to user.name.ifBlank { "NillBook User" }.take(120),
                "phone" to user.phone.take(40),
                "showNumberPublic" to user.showNumberPublic,
                "presence" to user.presence.name,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (user.email.isNotBlank()) map["email"] = user.email.take(160)
            if (user.username.isNotBlank()) map["username"] = user.username.take(64)
            if (user.gender.isNotBlank()) map["gender"] = user.gender.take(40)
            if (user.birthday.isNotBlank()) map["birthday"] = user.birthday.take(32)
            if (user.bio.isNotBlank()) map["bio"] = user.bio.take(400)
            if (user.about.isNotBlank()) map["about"] = user.about.take(500)
            if (user.location.isNotBlank()) map["location"] = user.location.take(160)
            val cleanSims = user.simNumbers.map { it.trim().take(40) }.filter { it.isNotBlank() }.distinct().take(4)
            if (cleanSims.isNotEmpty()) map["simNumbers"] = cleanSims
            user.photo?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { map["photo"] = it.take(512) }
            user.coverPhoto?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { map["coverPhoto"] = it.take(512) }
            publicKeyBase64?.takeIf { it.isNotBlank() }?.let { map["publicKeyBase64"] = it.take(512) }
            return map
        }
    }
}

@Keep
@IgnoreExtraProperties
data class FsDirectoryEntry(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val phone: String = "",
    val publicKeyBase64: String? = null,
    val showNumberPublic: Boolean = false,
    val presence: String = "ONLINE",
    val photo: String? = null,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun toPublicUser(): User = User(
        id = userId.ifBlank { id },
        name = name.ifBlank { "NillBook Member" },
        email = "",
        phone = phone,
        photo = photo?.takeIf { it.isNotBlank() },
        showNumberPublic = showNumberPublic,
        presence = try {
            UserPresence.valueOf(presence)
        } catch (_: Exception) {
            UserPresence.ONLINE
        },
        lastSeen = if (presence == "ONLINE") "Online" else "Recently"
    )

    companion object {
        fun createMap(user: User, publicKeyBase64: String?): Map<String, Any> {
            val map = mutableMapOf<String, Any>(
                "userId" to user.id,
                "name" to user.name.ifBlank { "NillBook User" }.take(120),
                "phone" to user.phone.take(40),
                "showNumberPublic" to user.showNumberPublic,
                "presence" to user.presence.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            publicKeyBase64?.takeIf { it.isNotBlank() }?.let { map["publicKeyBase64"] = it.take(512) }
            user.photo?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { map["photo"] = it.take(512) }
            return map
        }

        fun updateMap(user: User, publicKeyBase64: String?): Map<String, Any> {
            val map = mutableMapOf<String, Any>(
                "name" to user.name.ifBlank { "NillBook User" }.take(120),
                "phone" to user.phone.take(40),
                "showNumberPublic" to user.showNumberPublic,
                "presence" to user.presence.name,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            publicKeyBase64?.takeIf { it.isNotBlank() }?.let { map["publicKeyBase64"] = it.take(512) }
            user.photo?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { map["photo"] = it.take(512) }
            return map
        }
    }
}

@Keep
@IgnoreExtraProperties
data class FsContact(
    @DocumentId val id: String = "",
    val ownerId: String = "",
    val name: String = "",
    val phone: String = "",
    val phoneType: String = "MOBILE",
    val secondaryPhone: String? = null,
    val secondaryPhoneType: String? = null,
    val email: String? = null,
    val address: String? = null,
    val birthday: String? = null,
    val photo: String? = null,
    @get:PropertyName("isFavorite") @set:PropertyName("isFavorite")
    var isFavorite: Boolean = false,
    val group: String = "ALL",
    @get:PropertyName("isRegisteredOnNillBook") @set:PropertyName("isRegisteredOnNillBook")
    var isRegisteredOnNillBook: Boolean = false,
    @get:PropertyName("isOnline") @set:PropertyName("isOnline")
    var isOnline: Boolean = false,
    val syncStatus: String = "SYNCED",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun toContact(): Contact = Contact(
        id = id,
        name = name,
        phone = phone,
        phoneType = try { PhoneNumberType.valueOf(phoneType) } catch (_: Exception) { PhoneNumberType.MOBILE },
        secondaryPhone = secondaryPhone?.takeIf { it.isNotBlank() },
        secondaryPhoneType = try { PhoneNumberType.valueOf(secondaryPhoneType ?: "WORK") } catch (_: Exception) { PhoneNumberType.WORK },
        email = email?.takeIf { it.isNotBlank() },
        address = address?.takeIf { it.isNotBlank() },
        birthday = birthday?.takeIf { it.isNotBlank() },
        photo = photo?.takeIf { it.isNotBlank() },
        isFavorite = isFavorite,
        group = try { ContactGroup.valueOf(group) } catch (_: Exception) { ContactGroup.ALL },
        isRegisteredOnNillBook = isRegisteredOnNillBook,
        isOnline = isOnline,
        syncStatus = SyncStatus.SYNCED
    )

    companion object {
        fun createMap(ownerId: String, contact: Contact): Map<String, Any> {
            val safePhone = contact.phone.ifBlank { "Unknown" }.take(40)
            val safeName = contact.name.ifBlank { safePhone }.take(120)
            val map = mutableMapOf<String, Any>(
                "ownerId" to ownerId,
                "name" to safeName,
                "phone" to safePhone,
                "phoneType" to contact.phoneType.name,
                "group" to contact.group.name,
                "isFavorite" to contact.isFavorite,
                "isRegisteredOnNillBook" to contact.isRegisteredOnNillBook,
                "isOnline" to contact.isOnline,
                "syncStatus" to SyncStatus.SYNCED.name,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            contact.secondaryPhone?.takeIf { it.isNotBlank() }?.let {
                map["secondaryPhone"] = it.take(40)
                map["secondaryPhoneType"] = contact.secondaryPhoneType.name
            }
            contact.email?.takeIf { it.isNotBlank() }?.let { map["email"] = it.take(160) }
            contact.address?.takeIf { it.isNotBlank() }?.let { map["address"] = it.take(240) }
            contact.birthday?.takeIf { it.isNotBlank() }?.let { map["birthday"] = it.take(32) }
            contact.photo?.takeIf { it.isNotBlank() && !it.startsWith("content://") }?.let { map["photo"] = it.take(512) }
            return map
        }

        fun updateMap(contact: Contact): Map<String, Any> {
            val safePhone = contact.phone.ifBlank { "Unknown" }.take(40)
            val safeName = contact.name.ifBlank { safePhone }.take(120)
            val map = mutableMapOf<String, Any>(
                "name" to safeName,
                "phone" to safePhone,
                "phoneType" to contact.phoneType.name,
                "group" to contact.group.name,
                "isFavorite" to contact.isFavorite,
                "isRegisteredOnNillBook" to contact.isRegisteredOnNillBook,
                "isOnline" to contact.isOnline,
                "syncStatus" to SyncStatus.SYNCED.name,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            contact.secondaryPhone?.takeIf { it.isNotBlank() }?.let {
                map["secondaryPhone"] = it.take(40)
                map["secondaryPhoneType"] = contact.secondaryPhoneType.name
            }
            contact.email?.takeIf { it.isNotBlank() }?.let { map["email"] = it.take(160) }
            contact.address?.takeIf { it.isNotBlank() }?.let { map["address"] = it.take(240) }
            contact.birthday?.takeIf { it.isNotBlank() }?.let { map["birthday"] = it.take(32) }
            return map
        }
    }
}

@Keep
@IgnoreExtraProperties
data class FsCallLog(
    @DocumentId val id: String = "",
    val ownerId: String = "",
    val name: String = "",
    val phone: String = "",
    val type: String = "OUTGOING",
    val timestampText: String = "",
    val duration: String = "",
    val mode: String = "SIM_CARRIER",
    val simSlot: String = "SIM 1",
    val createdAt: Timestamp? = null
) {
    fun toCallLogEntry(): CallLogEntry = CallLogEntry(
        id = id,
        name = name.ifBlank { phone },
        phone = phone,
        type = try { CallType.valueOf(type) } catch (_: Exception) { CallType.OUTGOING },
        timestamp = timestampText.ifBlank { "Just now" },
        duration = duration,
        mode = try { CallMode.valueOf(mode) } catch (_: Exception) { CallMode.SIM_CARRIER },
        simSlot = simSlot
    )

    companion object {
        fun createMap(ownerId: String, log: CallLogEntry): Map<String, Any> = mapOf(
            "ownerId" to ownerId,
            "name" to log.name.take(120),
            "phone" to log.phone.ifBlank { "Unknown" }.take(40),
            "type" to log.type.name,
            "timestampText" to log.timestamp.take(64),
            "duration" to log.duration.take(32),
            "mode" to log.mode.name,
            "simSlot" to log.simSlot.take(32),
            "createdAt" to FieldValue.serverTimestamp()
        )
    }
}

@Keep
@IgnoreExtraProperties
data class FsMessage(
    @DocumentId val id: String = "",
    val ownerId: String = "",
    val conversationPhone: String = "",
    val contactName: String = "",
    val text: String = "",
    val timestampText: String = "",
    @get:PropertyName("isFromMe") @set:PropertyName("isFromMe")
    var isFromMe: Boolean = true,
    val channel: String = "INTERNET",
    val status: String = "SENT",
    val attachmentUrl: String? = null,
    val attachmentType: String? = null,
    val audioDurationSeconds: Int? = null,
    val replyToText: String? = null,
    @get:PropertyName("isEdited") @set:PropertyName("isEdited")
    var isEdited: Boolean = false,
    @get:PropertyName("isEncrypted") @set:PropertyName("isEncrypted")
    var isEncrypted: Boolean = true,
    val encryptionAlgorithm: String = "AES-256-GCM / ECDH-P256",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun toChatMessage(): ChatMessage = ChatMessage(
        id = id,
        text = text,
        timestamp = timestampText.ifBlank { "Just now" },
        isFromMe = isFromMe,
        channel = try { MessageChannel.valueOf(channel) } catch (_: Exception) { MessageChannel.INTERNET },
        status = try { MessageDeliveryStatus.valueOf(status) } catch (_: Exception) { MessageDeliveryStatus.SENT },
        attachmentUrl = attachmentUrl?.takeIf { it.isNotBlank() },
        attachmentType = attachmentType?.takeIf { it.isNotBlank() },
        audioDurationSeconds = audioDurationSeconds?.takeIf { it > 0 },
        replyToText = replyToText?.takeIf { it.isNotBlank() },
        isEdited = isEdited,
        isEncrypted = isEncrypted,
        encryptionAlgorithm = encryptionAlgorithm
    )

    companion object {
        fun createMap(ownerId: String, convPhone: String, contactName: String, msg: ChatMessage): Map<String, Any> {
            val map = mutableMapOf<String, Any>(
                "ownerId" to ownerId,
                "conversationPhone" to convPhone.ifBlank { "unknown" }.take(80),
                "contactName" to contactName.take(120),
                "text" to msg.text.take(4096),
                "timestampText" to msg.timestamp.take(64),
                "isFromMe" to msg.isFromMe,
                "channel" to msg.channel.name,
                "status" to msg.status.name,
                "isEdited" to msg.isEdited,
                "isEncrypted" to msg.isEncrypted,
                "encryptionAlgorithm" to msg.encryptionAlgorithm.take(64),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            msg.attachmentType?.takeIf { it.isNotBlank() }?.let { map["attachmentType"] = it.take(32) }
            msg.audioDurationSeconds?.takeIf { it > 0 }?.let { map["audioDurationSeconds"] = it }
            msg.replyToText?.takeIf { it.isNotBlank() }?.let { map["replyToText"] = it.take(512) }
            return map
        }
    }
}

@Keep
@IgnoreExtraProperties
data class FsFriendship(
    @DocumentId val id: String = "",
    val requesterId: String = "",
    val addresseeId: String = "",
    val status: String = "PENDING",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FsEncryptedRelay(
    @DocumentId val id: String = "",
    val senderId: String = "",
    val senderPhone: String = "",
    val recipientUid: String = "",
    val recipientPhone: String = "",
    val senderPublicKeyBase64: String = "",
    val ivBase64: String = "",
    val ciphertextBase64: String = "",
    val expiresAtEpochMs: Long = 0L,
    val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FsOnlineCall(
    @DocumentId val id: String = "",
    val callerId: String = "",
    val callerName: String = "",
    val callerPhone: String = "",
    val calleeId: String = "",
    val calleeName: String = "",
    val calleePhone: String = "",
    val mode: String = "INTERNET_AUDIO",
    val status: String = "RINGING",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class FsOnlineAudioChunk(
    @DocumentId val id: String = "",
    val senderId: String = "",
    val recipientUid: String = "",
    val seq: Long = 0L,
    val audioBase64: String = "",
    val createdAt: Timestamp? = null
)

