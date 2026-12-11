package com.example.data

import android.content.Context
import android.content.SharedPreferences
import com.example.data.security.E2EEMessagingManager
import com.example.data.security.E2EESendResult
import com.example.data.security.EncryptedMessageEnvelope
import com.example.data.security.ServerMessageRelayQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object NillBookRepository {

    private var appContext: Context? = null
    private var prefs: SharedPreferences? = null
    private var firestoreService: FirestoreDatabaseService? = null

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cloudSyncJob: Job? = null
    private var attachedUid: String? = null

    private const val PREFS_NAME = "nillbook_app_data"
    private const val KEY_CLEAN_V3 = "clean_data_v3_applied"
    private const val KEY_CURRENT_USER = "key_current_user_json"
    private const val KEY_USER_CONTACTS = "key_user_contacts_json"
    private const val KEY_CONVERSATIONS = "key_conversations_json"
    private const val KEY_CALL_LOGS = "key_call_logs_json"

    // Online / Offline Dual Mode State
    private val _isOnline = MutableStateFlow(true)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    // Shared message draft preserved across Online <-> Offline mode switching
    private val _activeDraftText = MutableStateFlow("")
    val activeDraftText: StateFlow<String> = _activeDraftText.asStateFlow()

    fun setActiveDraft(draft: String) {
        _activeDraftText.value = draft
    }

    // Pending Sync Queue for items created offline
    private val _pendingSyncItems = MutableStateFlow<List<PendingSyncItem>>(emptyList())
    val pendingSyncItems: StateFlow<List<PendingSyncItem>> = _pendingSyncItems.asStateFlow()

    fun addPendingSyncItem(item: PendingSyncItem) {
        _pendingSyncItems.value = listOf(item) + _pendingSyncItems.value
    }

    fun removePendingSyncItem(id: String) {
        _pendingSyncItems.value = _pendingSyncItems.value.filter { it.id != id }
    }

    fun setOnlineMode(online: Boolean) {
        _isOnline.value = online
        if (online) {
            syncOfflineData()
        }
    }

    fun toggleOnlineMode() {
        setOnlineMode(!_isOnline.value)
    }

    private val _activeCallState = MutableStateFlow<ActiveCallState?>(null)
    val activeCallState: StateFlow<ActiveCallState?> = _activeCallState.asStateFlow()

    private var onlineCallJob: Job? = null
    private var onlineCallObserverJob: Job? = null
    private var onlineCallTimeoutJob: Job? = null
    private var onlineCallTimerJob: Job? = null
    private var onlineCallAudioJob: Job? = null
    private val handledIncomingCallIds = mutableSetOf<String>()

    private val _blockedUsers = MutableStateFlow<Set<String>>(setOf())
    val blockedUsers: StateFlow<Set<String>> = _blockedUsers.asStateFlow()

    private val _currentUser = MutableStateFlow<User?>(null)
    val currentUser: StateFlow<User?> = _currentUser.asStateFlow()

    private val _profileLoadedFromCloud = MutableStateFlow(false)
    val profileLoadedFromCloud: StateFlow<Boolean> = _profileLoadedFromCloud.asStateFlow()

    private val _detectedSimNumbers = MutableStateFlow<List<SimCardInfo>>(emptyList())
    val detectedSimNumbers: StateFlow<List<SimCardInfo>> = _detectedSimNumbers.asStateFlow()

    // Directory users synced from Firestore /directory_entries
    private val registeredUsers = mutableListOf<User>()

    data class CrowdsourcedEntry(val phone: String, val name: String, var count: Int)
    data class FriendshipEntry(val id: String, val requesterId: String, val addresseeId: String, var status: String)

    private val crowdsourcedNames = mutableListOf<CrowdsourcedEntry>()

    private val _userContacts = MutableStateFlow<List<Contact>>(emptyList())
    val userContacts: StateFlow<List<Contact>> = _userContacts.asStateFlow()

    private val _friendships = MutableStateFlow<List<FriendshipEntry>>(emptyList())
    val friendships: StateFlow<List<FriendshipEntry>> = _friendships.asStateFlow()

    private val _conversations = MutableStateFlow<List<ChatConversation>>(emptyList())
    val conversations: StateFlow<List<ChatConversation>> = _conversations.asStateFlow()

    private val _callLogs = MutableStateFlow<List<CallLogEntry>>(emptyList())
    val callLogs: StateFlow<List<CallLogEntry>> = _callLogs.asStateFlow()

    fun initialize(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (firestoreService == null) {
            firestoreService = FirestoreDatabaseService(app)
        }
        val sp = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp

        if (!sp.getBoolean(KEY_CLEAN_V3, false)) {
            sp.edit()
                .remove("nillbook_contacts_cache")
                .remove("nillbook_chat_cache")
                .remove("nillbook_demo_seeded")
                .remove(KEY_USER_CONTACTS)
                .remove(KEY_CONVERSATIONS)
                .remove(KEY_CALL_LOGS)
                .putBoolean(KEY_CLEAN_V3, true)
                .apply()
        }

        val userJson = sp.getString(KEY_CURRENT_USER, null)
        if (!userJson.isNullOrBlank()) {
            try {
                val user = parseUserFromJson(userJson)
                if (user != null) {
                    _currentUser.value = user
                    upsertDirectoryMemory(user)
                }
            } catch (_: Exception) {}
        }

        val contactsJson = sp.getString(KEY_USER_CONTACTS, null)
        if (!contactsJson.isNullOrBlank()) {
            try {
                _userContacts.value = parseContactsFromJson(contactsJson)
            } catch (_: Exception) {}
        }

        val convsJson = sp.getString(KEY_CONVERSATIONS, null)
        if (!convsJson.isNullOrBlank()) {
            try {
                _conversations.value = parseConversationsFromJson(convsJson)
            } catch (_: Exception) {}
        }

        val callsJson = sp.getString(KEY_CALL_LOGS, null)
        if (!callsJson.isNullOrBlank()) {
            try {
                _callLogs.value = parseCallLogsFromJson(callsJson)
            } catch (_: Exception) {}
        }

        DirectCommunicationHelper.registerSmsDeliveryReceiver(app)
        syncFriendsToContacts()
    }

    fun attachCloudSync(context: Context, uid: String) {
        val app = context.applicationContext
        initialize(app)
        if (attachedUid == uid && cloudSyncJob?.isActive == true) return
        attachedUid = uid
        cloudSyncJob?.cancel()

        val db = firestoreService ?: FirestoreDatabaseService(app).also { firestoreService = it }

        cloudSyncJob = repoScope.launch {
            launch {
                val initialProfile = db.getUserProfileOnce(uid)
                if (initialProfile != null) {
                    val domainUser = initialProfile.toUser()
                    saveUserSession(domainUser)
                    val pubKey = E2EEMessagingManager.getOrCreatePublicKeyBase64(uid)
                    if (initialProfile.publicKeyBase64.isNullOrBlank()) {
                        db.saveUserProfileAndDirectory(uid, domainUser, pubKey)
                    }
                    syncDetectedSimNumbersToUser(app, uid, db, domainUser)
                } else {
                    // Check if authenticated user needs profile completion
                    _currentUser.value = null
                }
                _profileLoadedFromCloud.value = true

                // Auto-sync device contacts to database for cloud backup & verification
                syncDeviceRecords(app)

                db.observeUserProfile(uid).collect { fsProfile ->
                    if (fsProfile != null) {
                        saveUserSession(fsProfile.toUser())
                    }
                }
            }

            launch {
                db.observeDirectoryEntries().collect { entries ->
                    synchronized(registeredUsers) {
                        entries.forEach { entry ->
                            val u = entry.toPublicUser()
                            val idx = registeredUsers.indexOfFirst { it.id == u.id }
                            if (idx >= 0) registeredUsers[idx] = u else registeredUsers.add(u)
                            entry.publicKeyBase64?.let { pk ->
                                if (u.phone.isNotBlank()) E2EEMessagingManager.registerDirectoryPublicKey(u.phone, pk)
                                E2EEMessagingManager.registerDirectoryPublicKey(u.id, pk)
                            }
                        }
                    }
                    verifyAndSyncContactsWithDirectory(uid, db)
                }
            }

            launch {
                db.observeContacts(uid).collect { cloudContacts ->
                    if (cloudContacts.isNotEmpty()) {
                        val merged = (_userContacts.value + cloudContacts)
                            .distinctBy { c ->
                                val d = c.phone.filter { ch -> ch.isDigit() }
                                if (d.length >= 7) d.takeLast(10) else c.phone.trim()
                            }
                            .map { c ->
                                val reg = findRegisteredUserForPhone(c.phone)
                                if (reg != null) {
                                    c.copy(
                                        isRegisteredOnNillBook = true,
                                        isOnline = reg.presence == UserPresence.ONLINE,
                                        syncStatus = SyncStatus.SYNCED
                                    )
                                } else {
                                    c.copy(syncStatus = SyncStatus.SYNCED)
                                }
                            }
                            .sortedBy { it.name.lowercase() }
                        _userContacts.value = merged
                        persistContacts()
                    }
                }
            }

            launch {
                db.observeCallLogs(uid).collect { cloudLogs ->
                    if (cloudLogs.isNotEmpty()) {
                        val merged = (cloudLogs + _callLogs.value)
                            .distinctBy { "${it.phone}|${it.timestamp}|${it.id}" }
                            .take(120)
                        _callLogs.value = merged
                        persistCallLogs()
                    }
                }
            }

            var friendshipsInitialized = false
            val knownIncomingRequestIds = mutableSetOf<String>()

            launch {
                db.observeFriendships(uid).collect { fsList ->
                    val mapped = fsList.map {
                        FriendshipEntry(it.id, it.requesterId, it.addresseeId, it.status)
                    }
                    _friendships.value = mapped
                    syncFriendsToContacts()

                    val incomingPending = mapped.filter { it.addresseeId == uid && it.status == "PENDING" }
                    if (!friendshipsInitialized) {
                        knownIncomingRequestIds.addAll(incomingPending.map { it.id })
                        friendshipsInitialized = true
                    } else {
                        for (req in incomingPending) {
                            if (knownIncomingRequestIds.add(req.id)) {
                                val senderName = getUserById(req.requesterId)?.name ?: "Someone"
                                NotificationHelper.showNotification(
                                    context = app,
                                    title = "New Friend Request",
                                    message = "$senderName sent you a friend invitation on NillBook",
                                    channelId = NotificationHelper.CHANNEL_FRIENDS,
                                    navTarget = "FRIENDS"
                                )
                            }
                        }
                    }
                }
            }

            launch {
                db.observeMessages(uid).collect { fsMsgs ->
                    if (fsMsgs.isNotEmpty()) {
                        mergeCloudMessages(fsMsgs)
                    }
                }
            }

            launch {
                db.observeIncomingEncryptedRelay(uid).collect { relayList ->
                    val now = System.currentTimeMillis()
                    for (relay in relayList) {
                        if (relay.expiresAtEpochMs in 1..now) {
                            // 7-day TTL reached — delete immediately without decrypting
                            db.deleteRelayMessage(relay.id)
                            continue
                        }
                        val env = EncryptedMessageEnvelope(
                            messageId = relay.id,
                            senderId = relay.senderId,
                            senderPhone = relay.senderPhone,
                            recipientId = relay.recipientUid,
                            recipientPhone = relay.recipientPhone,
                            senderPublicKeyBase64 = relay.senderPublicKeyBase64,
                            ivBase64 = relay.ivBase64,
                            ciphertextBase64 = relay.ciphertextBase64,
                            expiresAt = relay.expiresAtEpochMs
                        )
                        val decrypted = E2EEMessagingManager.decryptEnvelopeOnDevice(env, uid)
                            ?: _currentUser.value?.phone?.takeIf { it.isNotBlank() }?.let { phoneKey ->
                                E2EEMessagingManager.decryptEnvelopeOnDevice(env, phoneKey)
                            }
                        if (decrypted != null) {
                            val senderPhone = decrypted.replyToSender ?: relay.senderPhone
                            val senderName = getContactByPhone(senderPhone)?.name
                                ?: getUserById(relay.senderId)?.name
                                ?: senderPhone
                            appendIncomingChatMessage(senderPhone, senderName, decrypted)
                            db.saveMessage(uid, senderPhone, senderName, decrypted)
                            db.deleteRelayMessage(relay.id)
                            NotificationHelper.showNotification(
                                context = app,
                                title = senderName,
                                message = decrypted.text,
                                channelId = NotificationHelper.CHANNEL_MESSAGES,
                                navTarget = "CHAT",
                                chatPhone = senderPhone,
                                chatName = senderName
                            )
                        }
                    }
                }
            }

            launch {
                db.observeIncomingOnlineCalls(uid).collect { ringingCalls ->
                    val now = System.currentTimeMillis()
                    for (call in ringingCalls) {
                        val ageMs = call.createdAt?.toDate()?.time?.let { now - it } ?: 0L
                        if (ageMs > 90_000L) continue
                        if (!handledIncomingCallIds.add(call.id)) continue
                        if (_activeCallState.value != null) {
                            db.updateOnlineCallStatus(call.id, "DECLINED")
                            continue
                        }
                        if (call.callerId == uid) continue

                        if (call.status == "CALLING") {
                            launch { db.updateOnlineCallStatus(call.id, "RINGING") }
                        }

                        val mode = if (call.mode == CallMode.INTERNET_VIDEO.name) {
                            CallMode.INTERNET_VIDEO
                        } else {
                            CallMode.INTERNET_AUDIO
                        }
                        val displayName = getContactByPhone(call.callerPhone)?.name
                            ?: call.callerName.ifBlank { call.callerPhone }
                        _activeCallState.value = ActiveCallState(
                            callId = call.id,
                            contactName = displayName,
                            phone = call.callerPhone,
                            mode = mode,
                            isIncoming = true,
                            isConnected = false,
                            peerUid = call.callerId,
                            statusLabel = if (mode == CallMode.INTERNET_VIDEO) "Incoming NillBook Video Call" else "Incoming NillBook Audio Call"
                        )
                        OnlineVoiceCallEngine.startIncomingRingtone(app)
                        NotificationHelper.showNotification(
                            context = app,
                            title = displayName,
                            message = if (mode == CallMode.INTERNET_VIDEO) "Incoming NillBook Video Call..." else "Incoming NillBook Voice Call...",
                            channelId = NotificationHelper.CHANNEL_CALLS,
                            navTarget = "CALLS"
                        )
                        attachActiveCallObservers(db, call.id, uid, call.callerId, isOutgoing = false)
                    }
                }
            }
        }
    }

    fun detachCloudSync() {
        cloudSyncJob?.cancel()
        cloudSyncJob = null
        attachedUid = null
        _profileLoadedFromCloud.value = false
    }

    fun clearLocalSessionOnSignOut() {
        _currentUser.value = null
        _friendships.value = emptyList()
        prefs?.edit()?.remove(KEY_CURRENT_USER)?.apply()
    }

    suspend fun saveAuthenticatedUserProfile(
        uid: String,
        name: String,
        email: String,
        phone: String,
        gender: String,
        birthday: String,
        showPublic: Boolean = true
    ): Result<Unit> {
        val db = firestoreService ?: return Result.failure(IllegalStateException("Database unavailable"))
        val pubKey = E2EEMessagingManager.getOrCreatePublicKeyBase64(uid)
        val detectedSims = appContext?.let { DirectCommunicationHelper.readDeviceSimNumbers(it) }.orEmpty()
        val simNumberList = detectedSims.map { it.number }.distinct().take(4)
        val currentUserSnapshot = _currentUser.value
        val newUser = User(
            id = uid,
            name = name.trim(),
            email = email.trim(),
            phone = phone.trim(),
            username = "caller_${uid.takeLast(4)}",
            gender = gender,
            birthday = birthday,
            showNumberPublic = showPublic,
            presence = UserPresence.ONLINE,
            simNumbers = simNumberList.ifEmpty { currentUserSnapshot?.simNumbers.orEmpty() }
        )
        val result = db.saveUserProfileAndDirectory(uid, newUser, pubKey)
        if (result.isSuccess) {
            saveUserSession(newUser)
            _profileLoadedFromCloud.value = true
            appContext?.let { syncDeviceRecords(it) }
        }
        return result
    }

    private suspend fun syncDetectedSimNumbersToUser(
        context: Context,
        uid: String,
        db: FirestoreDatabaseService,
        user: User
    ) {
        val sims = DirectCommunicationHelper.readDeviceSimNumbers(context)
        _detectedSimNumbers.value = sims
        if (sims.isEmpty()) return
        val simNumList = sims.map { it.number }.distinct().take(4)
        val primaryPhone = if (user.phone.isBlank()) simNumList.first() else user.phone
        if (user.simNumbers != simNumList || (user.phone.isBlank() && primaryPhone.isNotBlank())) {
            val updated = user.copy(phone = primaryPhone, simNumbers = simNumList)
            saveUserSession(updated)
            val pubKey = E2EEMessagingManager.getOrCreatePublicKeyBase64(uid)
            db.saveUserProfileAndDirectory(uid, updated, pubKey)
        }
    }

    private suspend fun verifyAndSyncContactsWithDirectory(uid: String, db: FirestoreDatabaseService) {
        val current = _userContacts.value
        if (current.isEmpty()) return
        var anyChanged = false
        val verified = current.map { c ->
            val reg = findRegisteredUserForPhone(c.phone)
            val newReg = reg != null
            val newOnline = reg?.presence == UserPresence.ONLINE
            if (c.isRegisteredOnNillBook != newReg || c.isOnline != newOnline || c.syncStatus != SyncStatus.SYNCED) {
                anyChanged = true
                c.copy(
                    isRegisteredOnNillBook = newReg,
                    isOnline = newOnline,
                    syncStatus = SyncStatus.SYNCED
                )
            } else c
        }
        if (anyChanged) {
            _userContacts.value = verified
            persistContacts()
        }
        if (_isOnline.value) {
            db.batchUpsertContacts(uid, verified)
        }
    }

    fun syncDeviceRecords(context: Context) {
        val app = context.applicationContext
        val sims = DirectCommunicationHelper.readDeviceSimNumbers(app)
        if (sims.isNotEmpty()) {
            _detectedSimNumbers.value = sims
            val uid = attachedUid ?: _currentUser.value?.id
            val curUser = _currentUser.value
            val db = firestoreService
            if (uid != null && curUser != null && db != null && _isOnline.value) {
                repoScope.launch {
                    syncDetectedSimNumbersToUser(app, uid, db, curUser)
                }
            }
        }

        val deviceContacts = DeviceContactsHelper.readDeviceContacts(app)
        if (deviceContacts.isNotEmpty()) {
            val currentList = _userContacts.value.toMutableList()
            var addedOrUpdated = false
            for (c in deviceContacts) {
                val exists = currentList.any { phonesMatchNormalized(it.phone, c.phone) }
                if (!exists && c.phone.isNotBlank()) {
                    val reg = findRegisteredUserForPhone(c.phone)
                    currentList.add(
                        c.copy(
                            isRegisteredOnNillBook = reg != null,
                            isOnline = reg?.presence == UserPresence.ONLINE,
                            syncStatus = if (_isOnline.value && attachedUid != null) SyncStatus.SYNCED else SyncStatus.PENDING_SYNC
                        )
                    )
                    addedOrUpdated = true
                }
            }
            if (addedOrUpdated) {
                _userContacts.value = currentList.sortedBy { it.name.lowercase() }
                persistContacts()
            }
            val uid = attachedUid ?: _currentUser.value?.id
            val db = firestoreService
            if (uid != null && db != null && _isOnline.value) {
                repoScope.launch {
                    verifyAndSyncContactsWithDirectory(uid, db)
                }
            }
        }

        val deviceCalls = DirectCommunicationHelper.readDeviceCallLogs(app, 40)
        if (deviceCalls.isNotEmpty()) {
            val current = _callLogs.value.toMutableList()
            var changed = false
            for (c in deviceCalls) {
                if (current.none { it.id == c.id }) {
                    current.add(c)
                    changed = true
                }
            }
            if (changed) {
                _callLogs.value = current.take(120)
                persistCallLogs()
            }
        }

        val deviceSms = DirectCommunicationHelper.readDeviceSmsMessages(app, 60)
        if (deviceSms.isNotEmpty()) {
            val currentConvs = _conversations.value.toMutableList()
            var changed = false
            for ((senderPhone, msg) in deviceSms) {
                val cName = getContactByPhone(senderPhone)?.name ?: senderPhone
                val idx = currentConvs.indexOfFirst { it.phone == senderPhone }
                if (idx >= 0) {
                    val conv = currentConvs[idx]
                    if (conv.messages.none { it.id == msg.id }) {
                        currentConvs[idx] = conv.copy(
                            lastMessage = msg.text,
                            lastTimestamp = msg.timestamp,
                            messages = conv.messages + msg
                        )
                        changed = true
                    }
                } else {
                    currentConvs.add(
                        ChatConversation(
                            id = "sms_${senderPhone.hashCode()}",
                            contactName = cName,
                            phone = senderPhone,
                            lastMessage = msg.text,
                            lastTimestamp = msg.timestamp,
                            unreadCount = 0,
                            isOnline = false,
                            messages = listOf(msg)
                        )
                    )
                    changed = true
                }
            }
            if (changed) {
                _conversations.value = currentConvs
                persistConversations()
            }
        }
    }

    private fun upsertDirectoryMemory(user: User) {
        synchronized(registeredUsers) {
            val idx = registeredUsers.indexOfFirst { it.id == user.id }
            if (idx >= 0) registeredUsers[idx] = user else registeredUsers.add(user)
        }
    }

    private fun mergeCloudMessages(fsMsgs: List<FsMessage>) {
        val current = _conversations.value.toMutableList()
        var changed = false
        for (fsMsg in fsMsgs) {
            val chatMsg = fsMsg.toChatMessage()
            val phone = fsMsg.conversationPhone
            val cName = fsMsg.contactName.ifBlank { getContactByPhone(phone)?.name ?: phone }
            val idx = current.indexOfFirst { it.phone == phone }
            if (idx >= 0) {
                val conv = current[idx]
                if (conv.messages.none { it.id == chatMsg.id }) {
                    current[idx] = conv.copy(
                        lastMessage = chatMsg.text,
                        lastTimestamp = chatMsg.timestamp,
                        messages = conv.messages + chatMsg
                    )
                    changed = true
                }
            } else {
                current.add(
                    ChatConversation(
                        id = "conv_${phone.hashCode()}",
                        contactName = cName,
                        phone = phone,
                        lastMessage = chatMsg.text,
                        lastTimestamp = chatMsg.timestamp,
                        messages = listOf(chatMsg)
                    )
                )
                changed = true
            }
        }
        if (changed) {
            _conversations.value = current
            persistConversations()
        }
    }

    private fun appendIncomingChatMessage(senderPhone: String, senderName: String, msg: ChatMessage) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == senderPhone }
        if (idx >= 0) {
            val conv = current[idx]
            if (conv.messages.any { it.id == msg.id }) return
            current[idx] = conv.copy(
                lastMessage = msg.text,
                lastTimestamp = "Just now",
                unreadCount = conv.unreadCount + 1,
                messages = conv.messages + msg
            )
        } else {
            current.add(
                0,
                ChatConversation(
                    id = "conv_${UUID.randomUUID().toString().take(8)}",
                    contactName = senderName,
                    phone = senderPhone,
                    lastMessage = msg.text,
                    lastTimestamp = "Just now",
                    unreadCount = 1,
                    messages = listOf(msg)
                )
            )
        }
        _conversations.value = current
        persistConversations()
    }

    private fun phonesMatchNormalized(a: String, b: String): Boolean {
        val da = a.filter { it.isDigit() }
        val db = b.filter { it.isDigit() }
        if (da.isBlank() || db.isBlank()) return a.trim() == b.trim()
        if (da == db) return true
        if (da.length >= 7 && db.length >= 7) {
            return da.takeLast(10) == db.takeLast(10)
        }
        return false
    }

    private fun findRegisteredUserForPhone(phone: String): User? {
        val e164 = PhoneUtils.toE164(phone) ?: phone.trim()
        return synchronized(registeredUsers) {
            registeredUsers.firstOrNull { u ->
                u.phone == e164 || phonesMatchNormalized(u.phone, phone)
            }
        }
    }

    fun isUserRegistered(phone: String): Boolean {
        val inDir = findRegisteredUserForPhone(phone) != null
        return inDir || _userContacts.value.any {
            phonesMatchNormalized(it.phone, phone) && it.isRegisteredOnNillBook
        }
    }

    fun syncFriendsToContacts() {
        val current = _userContacts.value.toMutableList()
        val friendList = getFriendsList().filter { it.status == "friends" }
        var changed = false
        for (friend in friendList) {
            val phone = friend.phone ?: continue
            val cleanPhone = phone.replace(" ", "").replace("-", "")
            val existingIndex = current.indexOfFirst {
                val c = it.phone.replace(" ", "").replace("-", "")
                c == cleanPhone || it.name.equals(friend.name, ignoreCase = true)
            }
            if (existingIndex == -1) {
                current.add(
                    Contact(
                        id = "friend_${friend.userId}",
                        name = friend.name,
                        phone = phone,
                        isFavorite = true,
                        group = ContactGroup.FRIENDS,
                        isRegisteredOnNillBook = true,
                        isOnline = friend.isOnline,
                        syncStatus = SyncStatus.SYNCED
                    )
                )
                changed = true
            } else {
                val ex = current[existingIndex]
                if (!ex.isRegisteredOnNillBook) {
                    current[existingIndex] = ex.copy(isRegisteredOnNillBook = true, isOnline = friend.isOnline)
                    changed = true
                }
            }
        }
        if (changed) {
            _userContacts.value = current
            persistContacts()
        }
    }

    private fun saveUserSession(user: User) {
        upsertDirectoryMemory(user)
        _currentUser.value = user
        prefs?.edit()?.putString(KEY_CURRENT_USER, serializeUser(user))?.apply()
    }

    fun logout(context: Context? = appContext) {
        val ctx = context ?: appContext
        if (ctx != null) {
            repoScope.launch {
                FirebaseAuthManager.signOut(ctx)
            }
        } else {
            detachCloudSync()
            clearLocalSessionOnSignOut()
        }
    }

    fun deleteAccount() {
        val currentId = _currentUser.value?.id ?: return
        val db = firestoreService
        val ctx = appContext
        synchronized(registeredUsers) {
            registeredUsers.removeAll { it.id == currentId }
        }
        _friendships.value = _friendships.value.filterNot { it.requesterId == currentId || it.addresseeId == currentId }
        repoScope.launch {
            db?.deleteUserAccountData(currentId)
            if (ctx != null) {
                FirebaseAuthManager.signOut(ctx)
            } else {
                clearLocalSessionOnSignOut()
            }
        }
    }

    fun updateProfile(
        name: String,
        phone: String,
        gender: String,
        birthday: String,
        bio: String,
        location: String,
        showPublic: Boolean,
        about: String = "",
        username: String = ""
    ) {
        val current = _currentUser.value ?: return
        val updated = current.copy(
            name = name.trim(),
            phone = phone.trim(),
            gender = gender,
            birthday = birthday,
            bio = bio.trim(),
            about = if (about.isNotBlank()) about.trim() else current.about,
            username = if (username.isNotBlank()) username.trim() else current.username,
            location = location.trim(),
            showNumberPublic = showPublic
        )
        saveUserSession(updated)
        firestoreService?.let { db ->
            val pubKey = E2EEMessagingManager.getOrCreatePublicKeyBase64(updated.id)
            repoScope.launch {
                db.saveUserProfileAndDirectory(updated.id, updated, pubKey)
            }
        }
    }

    fun updateProfilePhoto(photoUri: String) {
        val current = _currentUser.value ?: return
        val updated = current.copy(photo = photoUri)
        saveUserSession(updated)
        firestoreService?.let { db ->
            val pubKey = E2EEMessagingManager.getOrCreatePublicKeyBase64(updated.id)
            repoScope.launch {
                db.saveUserProfileAndDirectory(updated.id, updated, pubKey)
            }
        }
    }

    fun updateCoverPhoto(coverUri: String) {
        val current = _currentUser.value ?: return
        val updated = current.copy(coverPhoto = coverUri)
        saveUserSession(updated)
        firestoreService?.let { db ->
            val pubKey = E2EEMessagingManager.getOrCreatePublicKeyBase64(updated.id)
            repoScope.launch {
                db.saveUserProfileAndDirectory(updated.id, updated, pubKey)
            }
        }
    }

    fun getUserById(userId: String): User? {
        if (_currentUser.value?.id == userId) return _currentUser.value
        return synchronized(registeredUsers) { registeredUsers.find { it.id == userId } }
    }

    fun getUserByPhone(phone: String): User? {
        if (_currentUser.value?.phone == phone) return _currentUser.value
        val e164 = PhoneUtils.toE164(phone) ?: phone
        return synchronized(registeredUsers) { registeredUsers.find { it.phone == phone || it.phone == e164 } }
    }

    fun getContactByPhone(phone: String): Contact? {
        val clean = phone.replace(" ", "").replace("-", "")
        return _userContacts.value.firstOrNull {
            it.phone.replace(" ", "").replace("-", "") == clean
        }
    }

    fun getPhotoForPhone(phone: String): String? {
        if (_currentUser.value?.phone == phone) return _currentUser.value?.photo
        val clean = phone.replace(" ", "").replace("-", "")
        val contactPhoto = _userContacts.value.firstOrNull {
            it.phone.replace(" ", "").replace("-", "") == clean
        }?.photo
        if (!contactPhoto.isNullOrBlank()) return contactPhoto
        val userPhoto = synchronized(registeredUsers) {
            registeredUsers.firstOrNull { it.phone.replace(" ", "").replace("-", "") == clean }?.photo
        }
        if (!userPhoto.isNullOrBlank()) return userPhoto
        return null
    }

    // Contact Operations
    fun addContact(
        name: String,
        phone: String,
        email: String? = null,
        address: String? = null,
        birthday: String? = null,
        secondaryPhone: String? = null,
        group: ContactGroup = ContactGroup.ALL,
        isFavorite: Boolean = false,
        phoneType: PhoneNumberType = PhoneNumberType.MOBILE,
        secondaryPhoneType: PhoneNumberType = PhoneNumberType.WORK
    ): Boolean {
        val current = _userContacts.value
        if (current.any { it.phone == phone }) return false

        val isRegistered = isUserRegistered(phone)
        val newContact = Contact(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            phone = phone.trim(),
            phoneType = phoneType,
            secondaryPhone = secondaryPhone?.trim()?.ifEmpty { null },
            secondaryPhoneType = secondaryPhoneType,
            email = email?.trim()?.ifEmpty { null },
            address = address?.trim()?.ifEmpty { null },
            birthday = birthday?.trim()?.ifEmpty { null },
            isFavorite = isFavorite,
            group = group,
            isRegisteredOnNillBook = isRegistered,
            isOnline = isRegistered,
            syncStatus = if (_isOnline.value) SyncStatus.SYNCED else SyncStatus.PENDING_SYNC
        )
        _userContacts.value = (current + newContact).sortedBy { it.name.lowercase() }
        persistContacts()

        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null && _isOnline.value) {
            firestoreService?.let { db ->
                repoScope.launch { db.upsertContact(uid, newContact) }
            }
        } else {
            addPendingSyncItem(PendingSyncItem(newContact.id, SyncItemType.CONTACT, newContact.name, newContact.phone, "Pending sync"))
        }

        val existingCrowd = crowdsourcedNames.find { it.phone == phone && it.name.equals(name, ignoreCase = true) }
        if (existingCrowd != null) {
            existingCrowd.count++
        } else {
            crowdsourcedNames.add(CrowdsourcedEntry(phone, name, 1))
        }
        return true
    }

    fun updateContact(
        id: String,
        name: String,
        phone: String,
        email: String?,
        address: String?,
        birthday: String?,
        secondaryPhone: String? = null,
        group: ContactGroup = ContactGroup.ALL,
        isFavorite: Boolean = false,
        phoneType: PhoneNumberType = PhoneNumberType.MOBILE,
        secondaryPhoneType: PhoneNumberType = PhoneNumberType.WORK
    ): Boolean {
        val current = _userContacts.value
        val existing = current.find { it.id == id } ?: return false
        if (phone != existing.phone && current.any { it.phone == phone && it.id != id }) {
            return false
        }
        val isRegistered = isUserRegistered(phone)
        val updated = existing.copy(
            name = name.trim(),
            phone = phone.trim(),
            phoneType = phoneType,
            secondaryPhone = secondaryPhone?.trim()?.ifEmpty { null },
            secondaryPhoneType = secondaryPhoneType,
            email = email?.trim()?.ifEmpty { null },
            address = address?.trim()?.ifEmpty { null },
            birthday = birthday?.trim()?.ifEmpty { null },
            group = group,
            isFavorite = isFavorite,
            isRegisteredOnNillBook = isRegistered,
            isOnline = isRegistered,
            syncStatus = if (_isOnline.value) SyncStatus.SYNCED else SyncStatus.PENDING_SYNC
        )
        _userContacts.value = current.map { if (it.id == id) updated else it }.sortedBy { it.name.lowercase() }
        persistContacts()

        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null && _isOnline.value) {
            firestoreService?.let { db ->
                repoScope.launch { db.upsertContact(uid, updated) }
            }
        }
        return true
    }

    fun toggleFavorite(id: String) {
        val current = _userContacts.value
        var target: Contact? = null
        _userContacts.value = current.map {
            if (it.id == id) {
                val u = it.copy(isFavorite = !it.isFavorite)
                target = u
                u
            } else it
        }
        persistContacts()
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null && target != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.upsertContact(uid, target!!) }
            }
        }
    }

    fun setContactGroup(id: String, group: ContactGroup) {
        val current = _userContacts.value
        var target: Contact? = null
        _userContacts.value = current.map {
            if (it.id == id) {
                val u = it.copy(group = group)
                target = u
                u
            } else it
        }
        persistContacts()
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null && target != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.upsertContact(uid, target!!) }
            }
        }
    }

    fun deleteContact(id: String) {
        _userContacts.value = _userContacts.value.filter { it.id != id }
        persistContacts()
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.deleteContact(uid, id) }
            }
        }
    }

    fun importDeviceContacts(deviceContacts: List<Contact>): Int {
        var added = 0
        for (c in deviceContacts) {
            if (addContact(c.name, c.phone, c.email, c.address, c.birthday, c.secondaryPhone, c.group, c.isFavorite, c.phoneType, c.secondaryPhoneType)) {
                added++
            }
        }
        return added
    }

    fun importVcf(vcfText: String, country: String): Int {
        val parsedList = PhoneUtils.parseVcf(vcfText, country)
        var added = 0
        for (item in parsedList) {
            if (addContact(item.name, item.phone, item.email, item.address, item.birthday, phoneType = item.phoneType)) {
                added++
            }
        }
        return added
    }

    fun findDuplicateContacts(): List<Pair<Contact, Contact>> {
        val list = _userContacts.value
        val duplicates = mutableListOf<Pair<Contact, Contact>>()
        for (i in 0 until list.size) {
            for (j in i + 1 until list.size) {
                val c1 = list[i]
                val c2 = list[j]
                val sameName = c1.name.equals(c2.name, ignoreCase = true)
                val samePhone = c1.phone == c2.phone || (c1.phone.endsWith(c2.phone.takeLast(8)) && c2.phone.length >= 8)
                if (sameName || samePhone) {
                    duplicates.add(Pair(c1, c2))
                }
            }
        }
        return duplicates
    }

    fun mergeContacts(primaryId: String, duplicateId: String): Boolean {
        val current = _userContacts.value
        val primary = current.find { it.id == primaryId } ?: return false
        val duplicate = current.find { it.id == duplicateId } ?: return false

        val merged = primary.copy(
            secondaryPhone = primary.secondaryPhone ?: duplicate.phone.takeIf { it != primary.phone },
            email = primary.email ?: duplicate.email,
            address = primary.address ?: duplicate.address,
            birthday = primary.birthday ?: duplicate.birthday,
            isFavorite = primary.isFavorite || duplicate.isFavorite
        )

        _userContacts.value = current.filterNot { it.id == duplicateId }.map {
            if (it.id == primaryId) merged else it
        }
        persistContacts()
        deleteContact(duplicateId)
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.upsertContact(uid, merged) }
            }
        }
        return true
    }

    suspend fun searchByNumberCloud(query: String, country: String): SearchResult? {
        val e164 = PhoneUtils.toE164(query, country) ?: query.trim()
        val dirEntry = firestoreService?.lookupDirectoryByPhone(e164)
        if (dirEntry != null) {
            val u = dirEntry.toPublicUser()
            upsertDirectoryMemory(u)
            dirEntry.publicKeyBase64?.let { E2EEMessagingManager.registerDirectoryPublicKey(e164, it) }
        }
        return searchByNumber(query, country)
    }

    fun searchByNumber(query: String, country: String): SearchResult? {
        val me = _currentUser.value
        val meId = me?.id
        val e164 = PhoneUtils.toE164(query, country) ?: query.trim()

        val owner = synchronized(registeredUsers) {
            registeredUsers.find { phonesMatchNormalized(it.phone, e164) || phonesMatchNormalized(it.phone, query.trim()) }
        }
        val friendStatus = getFriendStatus(meId, owner?.id)

        if (owner != null) {
            val visible = friendStatus == "self" || friendStatus == "friends"
            val rawDial = owner.phone.ifBlank { e164 }
            val displayNumber = if (visible) rawDial else "Hidden (Add Friend to View)"
            return SearchResult(
                number = displayNumber,
                name = owner.name,
                count = 0,
                registered = true,
                userId = owner.id,
                friendStatus = friendStatus,
                numberVisible = visible,
                photo = owner.photo,
                dialPhone = rawDial
            )
        }

        val savedContact = getContactByPhone(e164)
        if (savedContact != null) {
            return SearchResult(
                number = savedContact.phone,
                name = savedContact.name,
                count = 1,
                registered = false,
                friendStatus = "none",
                numberVisible = true,
                photo = savedContact.photo,
                dialPhone = savedContact.phone
            )
        }

        val matchingCrowd = crowdsourcedNames.filter { it.phone == e164 }.maxByOrNull { it.count }
        if (matchingCrowd != null) {
            return SearchResult(
                number = e164,
                name = matchingCrowd.name,
                count = matchingCrowd.count,
                registered = false,
                friendStatus = "none",
                numberVisible = true,
                dialPhone = e164
            )
        }

        return null
    }

    fun searchByName(query: String): List<SearchResult> {
        val me = _currentUser.value
        val meId = me?.id
        val q = query.trim()
        if (q.length < 3) return emptyList()

        val results = mutableListOf<SearchResult>()
        val seenKeys = mutableSetOf<String>()

        val snapshot = synchronized(registeredUsers) { registeredUsers.toList() }
        for (u in snapshot) {
            val score = FuzzyMatcher.matchScore(q, u.name)
            if (score > 0) {
                val friendStatus = getFriendStatus(meId, u.id)
                val visible = friendStatus == "self" || friendStatus == "friends"
                val displayNum = if (visible) u.phone else "Hidden (Add Friend to View)"
                results.add(
                    SearchResult(
                        number = displayNum,
                        name = u.name,
                        count = 0,
                        registered = true,
                        userId = u.id,
                        friendStatus = friendStatus,
                        numberVisible = visible,
                        photo = u.photo,
                        dialPhone = u.phone
                    )
                )
                seenKeys.add("${u.phone}|${u.name}")
            }
        }

        for (c in _userContacts.value) {
            val key = "${c.phone}|${c.name}"
            if (seenKeys.contains(key)) continue
            if (FuzzyMatcher.matchScore(q, c.name) > 0) {
                results.add(
                    SearchResult(
                        number = c.phone,
                        name = c.name,
                        count = 1,
                        registered = c.isRegisteredOnNillBook,
                        userId = null,
                        friendStatus = "none",
                        numberVisible = true,
                        photo = c.photo,
                        dialPhone = c.phone
                    )
                )
                seenKeys.add(key)
            }
        }

        return results.sortedWith(
            compareByDescending<SearchResult> { it.registered }.thenByDescending { it.count }
        ).take(15)
    }

    // Friend Management
    fun getFriendStatus(meId: String?, otherId: String?): String {
        if (meId == null || otherId == null) return "none"
        if (meId == otherId) return "self"
        val relation = _friendships.value.find {
            (it.requesterId == meId && it.addresseeId == otherId) ||
                (it.requesterId == otherId && it.addresseeId == meId)
        } ?: return "none"

        return if (relation.status == "ACCEPTED") "friends"
        else if (relation.requesterId == meId) "pending_out"
        else "pending_in"
    }

    fun sendFriendRequest(targetUserId: String) {
        val me = _currentUser.value ?: return
        if (me.id == targetUserId) return
        val list = _friendships.value.toMutableList()
        val existing = list.find {
            (it.requesterId == me.id && it.addresseeId == targetUserId) ||
                (it.requesterId == targetUserId && it.addresseeId == me.id)
        }
        if (existing != null) {
            if (existing.requesterId == targetUserId) {
                acceptFriendRequest(existing.id)
            }
            return
        }
        val pair = listOf(me.id, targetUserId).sorted()
        val reqId = "f_${pair[0]}_${pair[1]}"
        list.add(FriendshipEntry(reqId, me.id, targetUserId, "PENDING"))
        _friendships.value = list

        firestoreService?.let { db ->
            repoScope.launch { db.sendFriendRequest(me.id, targetUserId) }
        }
    }

    fun acceptFriendRequest(requestId: String) {
        val list = _friendships.value.toMutableList()
        list.find { it.id == requestId }?.status = "ACCEPTED"
        _friendships.value = list
        syncFriendsToContacts()
        firestoreService?.let { db ->
            repoScope.launch { db.acceptFriendRequest(requestId) }
        }
    }

    fun declineFriendRequest(requestId: String) {
        _friendships.value = _friendships.value.filter { it.id != requestId }
        firestoreService?.let { db ->
            repoScope.launch { db.deleteFriendship(requestId) }
        }
    }

    fun removeFriend(userId: String) {
        val me = _currentUser.value ?: return
        val match = _friendships.value.find {
            (it.requesterId == me.id && it.addresseeId == userId) ||
                (it.requesterId == userId && it.addresseeId == me.id)
        }
        _friendships.value = _friendships.value.filterNot {
            (it.requesterId == me.id && it.addresseeId == userId) ||
                (it.requesterId == userId && it.addresseeId == me.id)
        }
        if (match != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.deleteFriendship(match.id) }
            }
        }
    }

    fun blockUser(phoneOrId: String) {
        _blockedUsers.value = _blockedUsers.value + phoneOrId
    }

    fun unblockUser(phoneOrId: String) {
        _blockedUsers.value = _blockedUsers.value - phoneOrId
    }

    fun getFriendsList(): List<FriendItem> {
        val me = _currentUser.value ?: return emptyList()
        val list = mutableListOf<FriendItem>()
        for (f in _friendships.value) {
            if (f.requesterId == me.id) {
                val targetUser = getUserById(f.addresseeId) ?: continue
                val status = if (f.status == "ACCEPTED") "friends" else "pending_out"
                val phoneToShow = if (status == "friends" || targetUser.showNumberPublic) targetUser.phone else PhoneUtils.maskNumber(targetUser.phone)
                list.add(
                    FriendItem(
                        userId = targetUser.id,
                        name = targetUser.name,
                        phone = phoneToShow,
                        photo = targetUser.photo,
                        requestId = f.id,
                        status = status,
                        isOnline = targetUser.presence == UserPresence.ONLINE,
                        lastSeen = targetUser.lastSeen
                    )
                )
            } else if (f.addresseeId == me.id) {
                val targetUser = getUserById(f.requesterId) ?: continue
                val status = if (f.status == "ACCEPTED") "friends" else "pending_in"
                val phoneToShow = if (status == "friends" || targetUser.showNumberPublic) targetUser.phone else PhoneUtils.maskNumber(targetUser.phone)
                list.add(
                    FriendItem(
                        userId = targetUser.id,
                        name = targetUser.name,
                        phone = phoneToShow,
                        photo = targetUser.photo,
                        requestId = f.id,
                        status = status,
                        isOnline = targetUser.presence == UserPresence.ONLINE,
                        lastSeen = targetUser.lastSeen
                    )
                )
            }
        }
        return list
    }

    fun getFriendSuggestions(): List<FriendSuggestion> {
        val me = _currentUser.value ?: return emptyList()
        val activeIds = _friendships.value.flatMap { listOf(it.requesterId, it.addresseeId) }.toSet()

        return synchronized(registeredUsers) {
            registeredUsers
                .filter { it.id != me.id && !activeIds.contains(it.id) }
                .map { u ->
                    FriendSuggestion(
                        userId = u.id,
                        name = u.name,
                        subtitle = "Verified NILLBOOK Profile",
                        mutualFriendsCount = 0,
                        phone = if (u.showNumberPublic) u.phone else PhoneUtils.maskNumber(u.phone),
                        isOnline = u.presence == UserPresence.ONLINE
                    )
                }
        }
    }

    fun createGroupConversation(name: String, memberPhones: List<String>): ChatConversation {
        val groupId = "group_${UUID.randomUUID().toString().take(8)}"
        val initialMsg = ChatMessage(
            id = "msg_grp_${UUID.randomUUID().toString().take(6)}",
            text = "Welcome to $name group! Created with ${memberPhones.size} members.",
            timestamp = "Just now",
            isFromMe = true,
            channel = MessageChannel.INTERNET,
            status = MessageDeliveryStatus.SENT
        )
        val newGroup = ChatConversation(
            id = groupId,
            contactName = name,
            phone = groupId,
            lastMessage = "Group created",
            lastTimestamp = "Just now",
            unreadCount = 0,
            isPinned = false,
            isOnline = true,
            isGroup = true,
            groupMembers = memberPhones,
            messages = listOf(initialMsg)
        )
        _conversations.value = listOf(newGroup) + _conversations.value
        persistConversations()
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.saveMessage(uid, groupId, name, initialMsg) }
            }
        }
        return newGroup
    }

    fun sendMessage(
        phone: String,
        contactName: String,
        text: String,
        channel: MessageChannel = if (_isOnline.value) MessageChannel.INTERNET else MessageChannel.SMS,
        attachmentUrl: String? = null,
        attachmentType: String? = null,
        audioDuration: Int? = null,
        replyToText: String? = null
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachmentUrl == null && attachmentType == null) return

        val me = _currentUser.value ?: User(
            id = "user_me",
            name = "Me",
            email = "",
            phone = phone
        )
        val recipientUser = getUserByPhone(phone)
        val isRecipientOnline = recipientUser?.presence == UserPresence.ONLINE && _isOnline.value

        val msgBodyText = when {
            trimmed.isEmpty() && attachmentType == "image" -> "📷 Photo attachment"
            trimmed.isEmpty() && attachmentType == "audio" -> "🎤 Voice message (${audioDuration ?: 1}s)"
            else -> trimmed
        }

        val newMsg: ChatMessage
        var outboundEnvelope: EncryptedMessageEnvelope? = null

        if (channel == MessageChannel.INTERNET) {
            val result = E2EEMessagingManager.sendE2EEMessage(
                sender = me,
                recipientPhone = phone,
                recipientName = contactName,
                plaintext = msgBodyText,
                attachmentUrl = attachmentUrl,
                attachmentType = attachmentType,
                audioDuration = audioDuration,
                replyToText = replyToText,
                isRecipientOnline = isRecipientOnline,
                recipientUid = recipientUser?.id
            )

            newMsg = when (result) {
                is E2EESendResult.DeliveredImmediately -> {
                    outboundEnvelope = result.envelope
                    result.localChatMessage
                }
                is E2EESendResult.QueuedOnServerForOfflineRecipient -> {
                    outboundEnvelope = result.envelope
                    result.localChatMessage
                }
                is E2EESendResult.Error -> {
                    ChatMessage(
                        id = "msg_${UUID.randomUUID().toString().take(8)}",
                        text = msgBodyText,
                        timestamp = "Just now",
                        isFromMe = true,
                        channel = channel,
                        status = MessageDeliveryStatus.FAILED,
                        attachmentUrl = attachmentUrl,
                        attachmentType = attachmentType,
                        audioDurationSeconds = audioDuration,
                        isEncrypted = true,
                        encryptionAlgorithm = "AES-256-GCM / ECDH-P256"
                    )
                }
            }
        } else {
            val smsId = "sms_${UUID.randomUUID().toString().take(8)}"
            val dispatched = appContext?.let { ctx ->
                DirectCommunicationHelper.sendCarrierSms(ctx, phone, smsId, msgBodyText)
            } ?: false

            newMsg = ChatMessage(
                id = smsId,
                text = msgBodyText,
                timestamp = "Just now",
                isFromMe = true,
                channel = channel,
                status = if (dispatched) MessageDeliveryStatus.SENDING else MessageDeliveryStatus.FAILED,
                attachmentUrl = attachmentUrl,
                attachmentType = attachmentType,
                audioDurationSeconds = audioDuration,
                replyToText = replyToText,
                isEncrypted = false,
                encryptionAlgorithm = "None (Carrier SIM)"
            )
        }

        val current = _conversations.value.toMutableList()
        val existingIndex = current.indexOfFirst { it.phone == phone }

        if (existingIndex != -1) {
            val conv = current[existingIndex]
            current[existingIndex] = conv.copy(
                lastMessage = newMsg.text,
                lastTimestamp = "Just now",
                messages = conv.messages + newMsg
            )
        } else {
            current.add(
                0,
                ChatConversation(
                    id = "conv_${UUID.randomUUID().toString().take(8)}",
                    contactName = contactName,
                    phone = phone,
                    lastMessage = newMsg.text,
                    lastTimestamp = "Just now",
                    unreadCount = 0,
                    messages = listOf(newMsg)
                )
            )
        }
        _conversations.value = current
        persistConversations()

        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null && _isOnline.value) {
            firestoreService?.let { db ->
                repoScope.launch {
                    db.saveMessage(uid, phone, contactName, newMsg)
                    if (outboundEnvelope != null && recipientUser?.id != null && recipientUser.id != uid) {
                        val queued = db.enqueueEncryptedRelay(outboundEnvelope!!, recipientUser.id)
                        if (queued) {
                            updateMessageStatus(phone, newMsg.id, MessageDeliveryStatus.SENT)
                        }
                    }
                }
            }
        }
    }

    fun updateMessageStatus(phone: String, messageId: String, newStatus: MessageDeliveryStatus) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            val conv = current[idx]
            val updatedMessages = conv.messages.map {
                if (it.id == messageId) it.copy(status = newStatus) else it
            }
            current[idx] = conv.copy(messages = updatedMessages)
            _conversations.value = current
            persistConversations()

            val uid = attachedUid ?: _currentUser.value?.id
            if (uid != null && _isOnline.value) {
                firestoreService?.let { db ->
                    repoScope.launch { db.updateMessage(uid, messageId, newStatus = newStatus) }
                }
            }
        }
    }

    fun receiveIncomingSms(context: Context, senderPhone: String, body: String) {
        initialize(context)
        val senderName = getContactByPhone(senderPhone)?.name ?: senderPhone
        val incomingMsg = ChatMessage(
            id = "sms_in_${UUID.randomUUID().toString().take(8)}",
            text = body,
            timestamp = "Just now",
            isFromMe = false,
            channel = MessageChannel.SMS,
            status = MessageDeliveryStatus.READ,
            isEncrypted = false,
            encryptionAlgorithm = "None (Carrier SIM)"
        )
        appendIncomingChatMessage(senderPhone, senderName, incomingMsg)
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null && _isOnline.value) {
            firestoreService?.let { db ->
                repoScope.launch { db.saveMessage(uid, senderPhone, senderName, incomingMsg) }
            }
        }
    }

    fun syncOfflineMessagesForCurrentUser(): Int {
        val me = _currentUser.value ?: return 0
        val decryptedMessages = E2EEMessagingManager.syncPendingOfflineMessages(me.id.ifBlank { me.phone })
        if (decryptedMessages.isEmpty()) return 0

        val current = _conversations.value.toMutableList()
        for (msg in decryptedMessages) {
            val senderPhone = msg.replyToSender ?: me.phone
            val idx = current.indexOfFirst { it.phone == senderPhone }
            if (idx != -1) {
                val conv = current[idx]
                current[idx] = conv.copy(
                    lastMessage = msg.text,
                    lastTimestamp = "Just now",
                    unreadCount = conv.unreadCount + 1,
                    messages = conv.messages + msg
                )
            }
        }
        _conversations.value = current
        persistConversations()
        return decryptedMessages.size
    }

    fun editMessage(phone: String, messageId: String, newText: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            val conv = current[idx]
            val updatedMessages = conv.messages.map {
                if (it.id == messageId) it.copy(text = newText, isEdited = true) else it
            }
            current[idx] = conv.copy(messages = updatedMessages)
            _conversations.value = current
            persistConversations()
            val uid = attachedUid ?: _currentUser.value?.id
            if (uid != null && _isOnline.value) {
                firestoreService?.let { db ->
                    repoScope.launch { db.updateMessage(uid, messageId, newText = newText, isEdited = true) }
                }
            }
        }
    }

    fun deleteMessage(phone: String, messageId: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            val conv = current[idx]
            val updatedMessages = conv.messages.filterNot { it.id == messageId }
            current[idx] = conv.copy(
                messages = updatedMessages,
                lastMessage = updatedMessages.lastOrNull()?.text ?: "No messages"
            )
            _conversations.value = current
            persistConversations()
            val uid = attachedUid ?: _currentUser.value?.id
            if (uid != null) {
                firestoreService?.let { db ->
                    repoScope.launch { db.deleteMessage(uid, messageId) }
                }
            }
        }
    }

    fun toggleReaction(phone: String, messageId: String, emoji: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            val conv = current[idx]
            val updatedMessages = conv.messages.map { msg ->
                if (msg.id == messageId) {
                    val existingReaction = msg.reactions.find { it.emoji == emoji }
                    val newReactions = if (existingReaction != null) {
                        msg.reactions.filterNot { it.emoji == emoji }
                    } else {
                        msg.reactions + MessageReaction(emoji, 1)
                    }
                    msg.copy(reactions = newReactions)
                } else msg
            }
            current[idx] = conv.copy(messages = updatedMessages)
            _conversations.value = current
            persistConversations()
        }
    }

    fun togglePinConversation(phone: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            current[idx] = current[idx].copy(isPinned = !current[idx].isPinned)
            _conversations.value = current
            persistConversations()
        }
    }

    fun toggleArchiveConversation(phone: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            current[idx] = current[idx].copy(isArchived = !current[idx].isArchived)
            _conversations.value = current
            persistConversations()
        }
    }

    fun toggleMuteConversation(phone: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            current[idx] = current[idx].copy(isMuted = !current[idx].isMuted)
            _conversations.value = current
            persistConversations()
        }
    }

    fun clearConversation(phone: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx != -1) {
            current[idx] = current[idx].copy(messages = emptyList(), lastMessage = "Chat cleared", unreadCount = 0)
            _conversations.value = current
            persistConversations()
            val uid = attachedUid ?: _currentUser.value?.id
            if (uid != null) {
                firestoreService?.let { db ->
                    repoScope.launch { db.deleteMessagesForConversation(uid, phone) }
                }
            }
        }
    }

    fun markConversationAsRead(phone: String) {
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.phone == phone }
        if (idx == -1) return
        val conv = current[idx]
        val hasUnreadStatus = conv.messages.any { !it.isFromMe && it.status != MessageDeliveryStatus.READ }
        if (conv.unreadCount == 0 && !hasUnreadStatus) return

        val updatedMessages = conv.messages.map { msg ->
            if (!msg.isFromMe && msg.status != MessageDeliveryStatus.READ) {
                msg.copy(status = MessageDeliveryStatus.READ)
            } else msg
        }
        current[idx] = conv.copy(unreadCount = 0, messages = updatedMessages)
        _conversations.value = current
        persistConversations()
    }

    fun deleteConversation(phone: String) {
        _conversations.value = _conversations.value.filterNot { it.phone == phone }
        persistConversations()
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.deleteMessagesForConversation(uid, phone) }
            }
        }
    }

    fun recordCall(
        name: String,
        phone: String,
        type: CallType = CallType.OUTGOING,
        mode: CallMode = CallMode.INTERNET_AUDIO,
        simSlot: String = if (mode == CallMode.SIM_CARRIER) "SIM 1" else "Internet",
        duration: String = if (type == CallType.MISSED) "" else "0m 30s"
    ) {
        val newEntry = CallLogEntry(
            id = "log_${UUID.randomUUID().toString().take(8)}",
            name = name,
            phone = phone,
            type = type,
            timestamp = "Just now",
            duration = duration,
            mode = mode,
            simSlot = simSlot
        )
        _callLogs.value = listOf(newEntry) + _callLogs.value
        persistCallLogs()

        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null && _isOnline.value) {
            firestoreService?.let { db ->
                repoScope.launch { db.addCallLog(uid, newEntry) }
            }
        }
    }

    fun clearCallLogs() {
        _callLogs.value = emptyList()
        persistCallLogs()
        val uid = attachedUid ?: _currentUser.value?.id
        if (uid != null) {
            firestoreService?.let { db ->
                repoScope.launch { db.clearCallLogs(uid) }
            }
        }
    }

    fun startInternetCall(name: String, phone: String, mode: CallMode, hidePhone: Boolean = false) {
        onlineCallJob?.cancel()
        onlineCallObserverJob?.cancel()
        onlineCallTimeoutJob?.cancel()
        onlineCallTimerJob?.cancel()
        onlineCallAudioJob?.cancel()
        val app = appContext
        if (app != null) OnlineVoiceCallEngine.stopAll(app)

        val me = _currentUser.value
        val myUid = attachedUid ?: me?.id
        val db = firestoreService
        val callId = "call_${UUID.randomUUID().toString().replace("-", "").take(20)}"

        if (app == null || myUid.isNullOrBlank() || db == null || !_isOnline.value) {
            _activeCallState.value = ActiveCallState(
                callId = callId,
                contactName = name,
                phone = phone,
                mode = mode,
                isIncoming = false,
                isConnected = false,
                statusLabel = "No Internet Connection",
                callError = "Switch to Online Mode or connect to Wi-Fi / Mobile Data to place NillBook internet calls.",
                hidePhone = hidePhone
            )
            return
        }

        _activeCallState.value = ActiveCallState(
            callId = callId,
            contactName = name,
            phone = phone,
            mode = mode,
            isIncoming = false,
            isConnected = false,
            statusLabel = "Calling...",
            hidePhone = hidePhone
        )

        onlineCallJob = repoScope.launch {
            val e164 = PhoneUtils.toE164(phone) ?: phone.trim()
            val peer = findRegisteredUserForPhone(phone)
                ?: db.lookupDirectoryByPhone(e164)?.toPublicUser()?.also { upsertDirectoryMemory(it) }

            if (peer == null) {
                OnlineVoiceCallEngine.playDisconnectTone()
                val displayTarget = if (hidePhone) name else phone
                _activeCallState.value = _activeCallState.value?.copy(
                    statusLabel = "Not Registered on NillBook",
                    callError = "$displayTarget is not registered on NillBook for internet calls yet. Place a SIM Call instead."
                )
                return@launch
            }

            if (peer.id == myUid) {
                OnlineVoiceCallEngine.playDisconnectTone()
                _activeCallState.value = _activeCallState.value?.copy(
                    statusLabel = "Your Own Number",
                    callError = "Cannot place an online call to your own NillBook account."
                )
                return@launch
            }

            val peerName = name.takeIf { it.isNotBlank() && it != phone } ?: peer.name
            val createRes = db.createOnlineCallSession(
                callId = callId,
                callerId = myUid,
                callerName = me?.name?.ifBlank { "NillBook User" } ?: "NillBook User",
                callerPhone = me?.phone.orEmpty(),
                calleeId = peer.id,
                calleeName = peerName,
                calleePhone = peer.phone.ifBlank { e164 },
                mode = mode
            )

            if (createRes.isFailure) {
                OnlineVoiceCallEngine.playDisconnectTone()
                _activeCallState.value = _activeCallState.value?.copy(
                    statusLabel = "Call Failed",
                    callError = "Could not connect to NillBook call signaling. Please try again."
                )
                return@launch
            }

            // WhatsApp-style: Start as "Calling..." until callee's device receives it and marks "RINGING"
            _activeCallState.value = _activeCallState.value?.copy(
                peerUid = peer.id,
                contactName = peerName,
                statusLabel = "Calling..."
            )

            attachActiveCallObservers(db, callId, myUid, peer.id, isOutgoing = true)

            onlineCallTimeoutJob = repoScope.launch {
                delay(45_000L)
                val current = _activeCallState.value
                if (current != null && current.callId == callId && !current.isConnected) {
                    OnlineVoiceCallEngine.playDisconnectTone()
                    db.updateOnlineCallStatus(callId, "MISSED")
                    recordCall(
                        name = current.contactName,
                        phone = if (current.hidePhone) "Hidden Number" else current.phone,
                        type = CallType.OUTGOING,
                        mode = current.mode,
                        simSlot = "Internet",
                        duration = "No Answer"
                    )
                    _activeCallState.value = current.copy(statusLabel = "No Answer", callError = "${current.contactName} did not answer.")
                }
            }
        }
    }

    fun answerIncomingOnlineCall() {
        val cur = _activeCallState.value ?: return
        val db = firestoreService ?: return
        val myUid = attachedUid ?: _currentUser.value?.id ?: return
        if (!cur.isIncoming || cur.isConnected) return

        onlineCallTimeoutJob?.cancel()
        OnlineVoiceCallEngine.stopTones()
        _activeCallState.value = cur.copy(
            isConnected = true,
            statusLabel = if (cur.mode == CallMode.INTERNET_VIDEO) "HD Internet Video • Connected" else "HD Internet Audio • Connected"
        )
        repoScope.launch {
            db.updateOnlineCallStatus(cur.callId, "ACCEPTED")
        }
        startConnectedCallSession(db, cur.callId, myUid, cur.peerUid)
    }

    fun declineIncomingOnlineCall() {
        val cur = _activeCallState.value ?: return
        val db = firestoreService
        appContext?.let { OnlineVoiceCallEngine.stopAll(it) }
        onlineCallJob?.cancel()
        onlineCallObserverJob?.cancel()
        onlineCallTimeoutJob?.cancel()
        onlineCallTimerJob?.cancel()
        onlineCallAudioJob?.cancel()

        recordCall(
            name = cur.contactName,
            phone = if (cur.hidePhone) "Hidden Number" else cur.phone,
            type = CallType.MISSED,
            mode = cur.mode,
            simSlot = "Internet",
            duration = "Declined"
        )
        _activeCallState.value = null
        if (db != null) {
            repoScope.launch { db.updateOnlineCallStatus(cur.callId, "DECLINED") }
        }
    }

    private fun attachActiveCallObservers(
        db: FirestoreDatabaseService,
        callId: String,
        myUid: String,
        peerUid: String,
        isOutgoing: Boolean
    ) {
        onlineCallObserverJob?.cancel()
        onlineCallObserverJob = repoScope.launch {
            db.observeOnlineCall(callId).collect { remote ->
                val cur = _activeCallState.value ?: return@collect
                if (cur.callId != callId) return@collect

                when (remote?.status) {
                    "RINGING" -> {
                        if (isOutgoing && !cur.isConnected && cur.statusLabel != "Ringing...") {
                            _activeCallState.value = cur.copy(statusLabel = "Ringing...")
                            OnlineVoiceCallEngine.startRingbackTone()
                        }
                    }
                    "ACCEPTED" -> {
                        if (!cur.isConnected) {
                            onlineCallTimeoutJob?.cancel()
                            OnlineVoiceCallEngine.stopTones()
                            _activeCallState.value = cur.copy(
                                isConnected = true,
                                statusLabel = if (cur.mode == CallMode.INTERNET_VIDEO) "HD Internet Video • Connected" else "HD Internet Audio • Connected"
                            )
                            startConnectedCallSession(db, callId, myUid, peerUid)
                        }
                    }
                    "DECLINED" -> {
                        onlineCallTimeoutJob?.cancel()
                        appContext?.let { OnlineVoiceCallEngine.stopAll(it) }
                        OnlineVoiceCallEngine.playDisconnectTone()
                        onlineCallTimerJob?.cancel()
                        onlineCallAudioJob?.cancel()
                        recordCall(
                            name = cur.contactName,
                            phone = if (cur.hidePhone) "Hidden Number" else cur.phone,
                            type = if (isOutgoing) CallType.OUTGOING else CallType.MISSED,
                            mode = cur.mode,
                            simSlot = "Internet",
                            duration = "Declined"
                        )
                        _activeCallState.value = cur.copy(
                            isConnected = false,
                            statusLabel = "Call Declined",
                            callError = "${cur.contactName} declined the call."
                        )
                        delay(1600L)
                        if (_activeCallState.value?.callId == callId) {
                            _activeCallState.value = null
                        }
                    }
                    "ENDED", "MISSED" -> {
                        onlineCallTimeoutJob?.cancel()
                        appContext?.let { OnlineVoiceCallEngine.stopAll(it) }
                        onlineCallTimerJob?.cancel()
                        onlineCallAudioJob?.cancel()
                        val logType = when {
                            !cur.isConnected && !isOutgoing -> CallType.MISSED
                            isOutgoing -> CallType.OUTGOING
                            else -> CallType.INCOMING
                        }
                        val dur = if (cur.isConnected) "${cur.durationSeconds / 60}m ${cur.durationSeconds % 60}s" else "Missed"
                        recordCall(
                            name = cur.contactName,
                            phone = if (cur.hidePhone) "Hidden Number" else cur.phone,
                            type = logType,
                            mode = cur.mode,
                            simSlot = "Internet",
                            duration = dur
                        )
                        _activeCallState.value = null
                    }
                }
            }
        }
    }

    private fun startConnectedCallSession(
        db: FirestoreDatabaseService,
        callId: String,
        myUid: String,
        peerUid: String
    ) {
        onlineCallTimerJob?.cancel()
        onlineCallTimerJob = repoScope.launch {
            while (isActive) {
                delay(1000L)
                val cur = _activeCallState.value ?: break
                if (cur.callId != callId || !cur.isConnected) break
                _activeCallState.value = cur.copy(durationSeconds = cur.durationSeconds + 1)
            }
        }

        val app = appContext ?: return
        val curState = _activeCallState.value
        OnlineVoiceCallEngine.startAudioStream(
            context = app,
            speakerOn = curState?.isSpeakerOn ?: (curState?.mode == CallMode.INTERNET_VIDEO),
            muted = curState?.isMuted ?: false
        ) { seq, b64 ->
            repoScope.launch {
                db.sendOnlineAudioChunk(callId, myUid, peerUid, seq, b64)
            }
        }

        onlineCallAudioJob?.cancel()
        onlineCallAudioJob = repoScope.launch {
            var lastPlayedSeq = -1L
            db.observeOnlineAudioChunks(callId, myUid).collect { chunks ->
                for (chunk in chunks) {
                    if (chunk.seq > lastPlayedSeq) {
                        lastPlayedSeq = chunk.seq
                        OnlineVoiceCallEngine.playRemoteChunk(chunk.audioBase64)
                    }
                    db.deleteOnlineAudioChunk(callId, chunk.id)
                }
            }
        }
    }

    fun toggleCallMute() {
        val cur = _activeCallState.value ?: return
        val newMuted = !cur.isMuted
        OnlineVoiceCallEngine.setMuted(newMuted)
        _activeCallState.value = cur.copy(isMuted = newMuted)
    }

    fun toggleCallSpeaker() {
        val cur = _activeCallState.value ?: return
        val newSpeaker = !cur.isSpeakerOn
        appContext?.let { OnlineVoiceCallEngine.setSpeakerphone(it, newSpeaker) }
        _activeCallState.value = cur.copy(isSpeakerOn = newSpeaker)
    }

    fun toggleCallVideo() {
        val cur = _activeCallState.value ?: return
        _activeCallState.value = cur.copy(isVideoDisabled = !cur.isVideoDisabled)
    }

    fun endActiveCall() {
        val cur = _activeCallState.value ?: return
        onlineCallJob?.cancel()
        onlineCallJob = null
        onlineCallObserverJob?.cancel()
        onlineCallObserverJob = null
        onlineCallTimeoutJob?.cancel()
        onlineCallTimeoutJob = null
        onlineCallTimerJob?.cancel()
        onlineCallTimerJob = null
        onlineCallAudioJob?.cancel()
        onlineCallAudioJob = null
        appContext?.let { OnlineVoiceCallEngine.stopAll(it) }

        if (cur.callError == null) {
            val type = when {
                cur.isIncoming && !cur.isConnected -> CallType.MISSED
                cur.isIncoming -> CallType.INCOMING
                else -> CallType.OUTGOING
            }
            val dur = if (cur.isConnected) "${cur.durationSeconds / 60}m ${cur.durationSeconds % 60}s" else "0m 0s"
            recordCall(
                name = cur.contactName,
                phone = if (cur.hidePhone) "Hidden Number" else cur.phone,
                type = type,
                mode = cur.mode,
                simSlot = "Internet",
                duration = dur
            )
        }

        val db = firestoreService
        val finalStatus = if (cur.isConnected) "ENDED" else "MISSED"
        _activeCallState.value = null
        if (db != null && cur.peerUid.isNotBlank()) {
            repoScope.launch {
                db.updateOnlineCallStatus(cur.callId, finalStatus)
            }
        }
    }

    fun syncOfflineData(): Int {
        var syncedCount = _pendingSyncItems.value.size
        _pendingSyncItems.value = emptyList()
        val uid = attachedUid ?: _currentUser.value?.id

        val pendingContacts = _userContacts.value.filter { it.syncStatus == SyncStatus.PENDING_SYNC }
        _userContacts.value = _userContacts.value.map {
            if (it.syncStatus == SyncStatus.PENDING_SYNC) {
                syncedCount++
                it.copy(syncStatus = SyncStatus.SYNCED)
            } else it
        }
        persistContacts()

        if (uid != null) {
            firestoreService?.let { db ->
                repoScope.launch {
                    pendingContacts.forEach { db.upsertContact(uid, it.copy(syncStatus = SyncStatus.SYNCED)) }
                }
            }
        }

        _conversations.value = _conversations.value.map { conv ->
            val updatedMessages = conv.messages.map { msg ->
                if (msg.status == MessageDeliveryStatus.SENDING) {
                    syncedCount++
                    msg.copy(status = MessageDeliveryStatus.SENT)
                } else msg
            }
            conv.copy(messages = updatedMessages)
        }
        persistConversations()
        return syncedCount
    }

    private fun persistContacts() {
        val sp = prefs ?: return
        try {
            val arr = JSONArray()
            for (c in _userContacts.value) {
                val obj = JSONObject()
                obj.put("id", c.id)
                obj.put("name", c.name)
                obj.put("phone", c.phone)
                obj.put("phoneType", c.phoneType.name)
                obj.put("secondaryPhone", c.secondaryPhone ?: "")
                obj.put("secondaryPhoneType", c.secondaryPhoneType.name)
                obj.put("email", c.email ?: "")
                obj.put("address", c.address ?: "")
                obj.put("birthday", c.birthday ?: "")
                obj.put("photo", c.photo ?: "")
                obj.put("isFavorite", c.isFavorite)
                obj.put("group", c.group.name)
                obj.put("isRegisteredOnNillBook", c.isRegisteredOnNillBook)
                obj.put("isOnline", c.isOnline)
                obj.put("syncStatus", c.syncStatus.name)
                arr.put(obj)
            }
            sp.edit().putString(KEY_USER_CONTACTS, arr.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun parseContactsFromJson(json: String): List<Contact> {
        val list = mutableListOf<Contact>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    Contact(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        name = obj.optString("name", "Contact"),
                        phone = obj.optString("phone", ""),
                        phoneType = try { PhoneNumberType.valueOf(obj.optString("phoneType", "MOBILE")) } catch (_: Exception) { PhoneNumberType.MOBILE },
                        secondaryPhone = obj.optString("secondaryPhone").takeIf { it.isNotEmpty() },
                        secondaryPhoneType = try { PhoneNumberType.valueOf(obj.optString("secondaryPhoneType", "WORK")) } catch (_: Exception) { PhoneNumberType.WORK },
                        email = obj.optString("email").takeIf { it.isNotEmpty() },
                        address = obj.optString("address").takeIf { it.isNotEmpty() },
                        birthday = obj.optString("birthday").takeIf { it.isNotEmpty() },
                        photo = obj.optString("photo").takeIf { it.isNotEmpty() },
                        isFavorite = obj.optBoolean("isFavorite", false),
                        group = try { ContactGroup.valueOf(obj.optString("group", "ALL")) } catch (_: Exception) { ContactGroup.ALL },
                        isRegisteredOnNillBook = obj.optBoolean("isRegisteredOnNillBook", false),
                        isOnline = obj.optBoolean("isOnline", false),
                        syncStatus = try { SyncStatus.valueOf(obj.optString("syncStatus", "SYNCED")) } catch (_: Exception) { SyncStatus.SYNCED }
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun persistConversations() {
        val sp = prefs ?: return
        try {
            val arr = JSONArray()
            for (conv in _conversations.value) {
                val obj = JSONObject()
                obj.put("id", conv.id)
                obj.put("contactName", conv.contactName)
                obj.put("phone", conv.phone)
                obj.put("lastMessage", conv.lastMessage)
                obj.put("lastTimestamp", conv.lastTimestamp)
                obj.put("unreadCount", conv.unreadCount)
                obj.put("isPinned", conv.isPinned)
                obj.put("isArchived", conv.isArchived)
                obj.put("isMuted", conv.isMuted)
                obj.put("isOnline", conv.isOnline)
                obj.put("isGroup", conv.isGroup)
                val membersArr = JSONArray()
                conv.groupMembers.forEach { membersArr.put(it) }
                obj.put("groupMembers", membersArr)

                val msgArr = JSONArray()
                for (m in conv.messages) {
                    val mObj = JSONObject()
                    mObj.put("id", m.id)
                    mObj.put("text", m.text)
                    mObj.put("timestamp", m.timestamp)
                    mObj.put("isFromMe", m.isFromMe)
                    mObj.put("channel", m.channel.name)
                    mObj.put("status", m.status.name)
                    mObj.put("attachmentUrl", m.attachmentUrl ?: "")
                    mObj.put("attachmentType", m.attachmentType ?: "")
                    mObj.put("audioDurationSeconds", m.audioDurationSeconds ?: 0)
                    mObj.put("replyToText", m.replyToText ?: "")
                    mObj.put("isEdited", m.isEdited)
                    mObj.put("isEncrypted", m.isEncrypted)
                    mObj.put("encryptionAlgorithm", m.encryptionAlgorithm)
                    msgArr.put(mObj)
                }
                obj.put("messages", msgArr)
                arr.put(obj)
            }
            sp.edit().putString(KEY_CONVERSATIONS, arr.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun parseConversationsFromJson(json: String): List<ChatConversation> {
        val list = mutableListOf<ChatConversation>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val msgs = mutableListOf<ChatMessage>()
                val msgArr = obj.optJSONArray("messages")
                if (msgArr != null) {
                    for (j in 0 until msgArr.length()) {
                        val mObj = msgArr.getJSONObject(j)
                        msgs.add(
                            ChatMessage(
                                id = mObj.optString("id", UUID.randomUUID().toString()),
                                text = mObj.optString("text", ""),
                                timestamp = mObj.optString("timestamp", "Just now"),
                                isFromMe = mObj.optBoolean("isFromMe", true),
                                channel = try { MessageChannel.valueOf(mObj.optString("channel", "INTERNET")) } catch (_: Exception) { MessageChannel.INTERNET },
                                status = try { MessageDeliveryStatus.valueOf(mObj.optString("status", "DELIVERED")) } catch (_: Exception) { MessageDeliveryStatus.DELIVERED },
                                attachmentUrl = mObj.optString("attachmentUrl").takeIf { it.isNotEmpty() },
                                attachmentType = mObj.optString("attachmentType").takeIf { it.isNotEmpty() },
                                audioDurationSeconds = mObj.optInt("audioDurationSeconds").takeIf { it > 0 },
                                replyToText = mObj.optString("replyToText").takeIf { it.isNotEmpty() },
                                isEdited = mObj.optBoolean("isEdited", false),
                                isEncrypted = mObj.optBoolean("isEncrypted", true),
                                encryptionAlgorithm = mObj.optString("encryptionAlgorithm", "AES-256-GCM / ECDH-P256")
                            )
                        )
                    }
                }
                val members = mutableListOf<String>()
                val membersArr = obj.optJSONArray("groupMembers")
                if (membersArr != null) {
                    for (k in 0 until membersArr.length()) {
                        members.add(membersArr.getString(k))
                    }
                }
                list.add(
                    ChatConversation(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        contactName = obj.optString("contactName", "Chat"),
                        phone = obj.optString("phone", ""),
                        lastMessage = obj.optString("lastMessage", ""),
                        lastTimestamp = obj.optString("lastTimestamp", "Just now"),
                        unreadCount = obj.optInt("unreadCount", 0),
                        isPinned = obj.optBoolean("isPinned", false),
                        isArchived = obj.optBoolean("isArchived", false),
                        isMuted = obj.optBoolean("isMuted", false),
                        isOnline = obj.optBoolean("isOnline", true),
                        messages = msgs,
                        isGroup = obj.optBoolean("isGroup", false),
                        groupMembers = members
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun persistCallLogs() {
        val sp = prefs ?: return
        try {
            val arr = JSONArray()
            for (c in _callLogs.value) {
                val obj = JSONObject()
                obj.put("id", c.id)
                obj.put("name", c.name)
                obj.put("phone", c.phone)
                obj.put("type", c.type.name)
                obj.put("timestamp", c.timestamp)
                obj.put("duration", c.duration)
                obj.put("mode", c.mode.name)
                obj.put("simSlot", c.simSlot)
                arr.put(obj)
            }
            sp.edit().putString(KEY_CALL_LOGS, arr.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun parseCallLogsFromJson(json: String): List<CallLogEntry> {
        val list = mutableListOf<CallLogEntry>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    CallLogEntry(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        name = obj.optString("name", "Caller"),
                        phone = obj.optString("phone", ""),
                        type = try { CallType.valueOf(obj.optString("type", "OUTGOING")) } catch (_: Exception) { CallType.OUTGOING },
                        timestamp = obj.optString("timestamp", "Just now"),
                        duration = obj.optString("duration", ""),
                        mode = try { CallMode.valueOf(obj.optString("mode", "INTERNET_AUDIO")) } catch (_: Exception) { CallMode.INTERNET_AUDIO },
                        simSlot = obj.optString("simSlot", "SIM 1")
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun serializeUser(u: User): String {
        val obj = JSONObject()
        obj.put("id", u.id)
        obj.put("name", u.name)
        obj.put("email", u.email)
        obj.put("phone", u.phone)
        obj.put("username", u.username)
        obj.put("gender", u.gender)
        obj.put("birthday", u.birthday)
        obj.put("bio", u.bio)
        obj.put("about", u.about)
        obj.put("location", u.location)
        obj.put("photo", u.photo ?: "")
        obj.put("coverPhoto", u.coverPhoto ?: "")
        obj.put("showNumberPublic", u.showNumberPublic)
        obj.put("createdAt", u.createdAt)
        val simArr = JSONArray()
        u.simNumbers.forEach { simArr.put(it) }
        obj.put("simNumbers", simArr)
        return obj.toString()
    }

    private fun parseUserFromJson(json: String): User? {
        return try {
            val obj = JSONObject(json)
            val sims = mutableListOf<String>()
            val simArr = obj.optJSONArray("simNumbers")
            if (simArr != null) {
                for (i in 0 until simArr.length()) {
                    val s = simArr.optString(i)
                    if (s.isNotBlank()) sims.add(s)
                }
            }
            User(
                id = obj.optString("id", "user_me"),
                name = obj.optString("name", "User"),
                email = obj.optString("email", ""),
                phone = obj.optString("phone", ""),
                username = obj.optString("username", "user"),
                gender = obj.optString("gender", "Male"),
                birthday = obj.optString("birthday", "1996-01-01"),
                bio = obj.optString("bio", ""),
                about = obj.optString("about", ""),
                location = obj.optString("location", "Dhaka, Bangladesh"),
                photo = obj.optString("photo").takeIf { it.isNotEmpty() },
                coverPhoto = obj.optString("coverPhoto").takeIf { it.isNotEmpty() },
                showNumberPublic = obj.optBoolean("showNumberPublic", false),
                createdAt = obj.optString("createdAt", "2024-01-01"),
                simNumbers = sims
            )
        } catch (_: Exception) {
            null
        }
    }
}
