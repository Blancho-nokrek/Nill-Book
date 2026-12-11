package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.*
import com.example.data.security.E2EEMessagingManager
import com.example.data.security.PermissionManager
import com.example.ui.components.ActiveCallScreenModal
import com.example.ui.components.AppScreen
import com.example.ui.components.NillBookBottomBar
import com.example.ui.components.NillBookTopBar
import com.example.ui.components.SmartCallOptionDialog
import com.example.ui.components.rememberDirectCallInvokerWithPrivacy
import com.example.ui.screens.*
import com.example.ui.theme.Cyan400
import com.example.ui.theme.Emerald400
import com.example.ui.theme.NillBookTheme
import com.example.ui.theme.Slate300
import com.example.ui.theme.Slate400
import com.example.ui.theme.Slate900
import com.example.ui.theme.Slate950
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

private sealed interface OnlineNavDest {
    data class Tab(val screen: AppScreen) : OnlineNavDest
    data class Chat(val phone: String, val name: String) : OnlineNavDest
    data class UserProfile(val userIdOrPhone: String?) : OnlineNavDest
}

class MainActivity : ComponentActivity() {
    private val pendingIntentFlow = MutableStateFlow<Intent?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntentFlow.value = intent
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        NotificationHelper.initializeChannels(this)
        LocalStorageManager.initialize(this)
        E2EEMessagingManager.initialize(this)
        PermissionManager.initialize(this)
        NetworkMonitor.startMonitoring(this)
        NillBookRepository.initialize(this)
        pendingIntentFlow.value = intent

        setContent {
            NillBookTheme {
                val context = LocalContext.current
                val firebaseUser by FirebaseAuthManager.authStateFlow().collectAsState(
                    initial = FirebaseAuthManager.currentUser()
                )
                val user by NillBookRepository.currentUser.collectAsState()
                val profileLoadedFromCloud by NillBookRepository.profileLoadedFromCloud.collectAsState()
                val friendships by NillBookRepository.friendships.collectAsState()
                val conversations by NillBookRepository.conversations.collectAsState()
                val activeCallState by NillBookRepository.activeCallState.collectAsState()
                val latestIntent by pendingIntentFlow.collectAsState()

                val networkState by NetworkMonitor.networkState.collectAsState()
                val isOnline = networkState.isOnline

                val directCallInvoker = rememberDirectCallInvokerWithPrivacy()

                var showInstallDialerPrompt by remember { mutableStateOf(false) }
                val installDialerRoleLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    PermissionManager.markDefaultDialerPrompted(context)
                    showInstallDialerPrompt = false
                }

                // System Permission Request on First Launch (Native Android OS pop-up only)
                val requestPermissionsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    PermissionManager.markFirstLaunchPromptCompleted(context)
                    results.forEach { (perm, granted) ->
                        if (!granted) {
                            PermissionManager.setPermissionDeniedByUser(context, perm, true)
                        }
                    }
                    NillBookRepository.syncDeviceRecords(context)
                    if (!com.example.telecom.CellularCallManager.isDefaultDialer(context) &&
                        !PermissionManager.hasPromptedDefaultDialer(context)
                    ) {
                        showInstallDialerPrompt = true
                    }
                }

                LaunchedEffect(Unit) {
                    if (!PermissionManager.hasCompletedFirstLaunchPrompt(context)) {
                        requestPermissionsLauncher.launch(
                            PermissionManager.getAllRequiredPermissionsArray()
                        )
                    } else {
                        NillBookRepository.syncDeviceRecords(context)
                        if (!com.example.telecom.CellularCallManager.isDefaultDialer(context) &&
                            !PermissionManager.hasPromptedDefaultDialer(context)
                        ) {
                            showInstallDialerPrompt = true
                        }
                    }
                }

                // Silent automatic Google Sign-In attempt when unauthenticated (no manual prompt pop-up)
                LaunchedEffect(Unit) {
                    if (FirebaseAuthManager.currentUser() == null) {
                        FirebaseAuthManager.attemptAutoSignIn(context)
                    }
                }

                // Bind Firestore real-time database listeners whenever authenticated uid changes
                LaunchedEffect(firebaseUser?.uid) {
                    val uid = firebaseUser?.uid
                    if (uid != null) {
                        NillBookRepository.attachCloudSync(context, uid)
                    } else {
                        NillBookRepository.detachCloudSync()
                    }
                }

                if (firebaseUser == null || user == null) {
                    AuthScreen(
                        firebaseUser = firebaseUser,
                        profileLoadedFromCloud = profileLoadedFromCloud,
                        onDismiss = {}
                    )
                } else {
                    key(firebaseUser?.uid) {
                        val navStack = remember {
                            mutableStateListOf<OnlineNavDest>(OnlineNavDest.Tab(AppScreen.SEARCH))
                        }
                        val currentDest = navStack.last()

                        fun pushDest(dest: OnlineNavDest) {
                            if (navStack.lastOrNull() != dest) {
                                if (navStack.size >= 30) {
                                    navStack.removeAt(1)
                                }
                                navStack.add(dest)
                            }
                        }

                        fun popDest() {
                            if (navStack.size > 1) {
                                navStack.removeAt(navStack.lastIndex)
                            }
                        }

                        val currentScreen = when (currentDest) {
                            is OnlineNavDest.Tab -> currentDest.screen
                            is OnlineNavDest.Chat -> AppScreen.MESSAGES
                            is OnlineNavDest.UserProfile -> AppScreen.PROFILE
                        }
                        val activeChatPhone = (currentDest as? OnlineNavDest.Chat)?.phone
                        val activeChatName = (currentDest as? OnlineNavDest.Chat)?.name
                        val viewingProfileUserId = (currentDest as? OnlineNavDest.UserProfile)?.userIdOrPhone
                        val isChatActive = currentDest is OnlineNavDest.Chat

                        var activeInAppAlert by remember { mutableStateOf<NotificationHelper.InAppAlert?>(null) }
                        var globalCallTarget by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }
                        var pendingAddName by remember { mutableStateOf<String?>(null) }
                        var pendingAddPhone by remember { mutableStateOf<String?>(null) }
                        var pendingDialNumber by remember { mutableStateOf<String?>(null) }

                        LaunchedEffect(latestIntent) {
                            val incoming = latestIntent ?: return@LaunchedEffect
                            if (incoming.action == Intent.ACTION_DIAL) {
                                val dialNum = incoming.data?.schemeSpecificPart
                                if (!dialNum.isNullOrBlank()) {
                                    pendingDialNumber = dialNum
                                }
                                pushDest(OnlineNavDest.Tab(AppScreen.CALLS))
                                pendingIntentFlow.value = null
                            } else {
                                val navTarget = incoming.getStringExtra(NotificationHelper.EXTRA_NAV_TARGET)
                                if (!navTarget.isNullOrBlank()) {
                                    when (navTarget) {
                                        "CHAT" -> {
                                            val phone = incoming.getStringExtra(NotificationHelper.EXTRA_CHAT_PHONE)
                                            val name = incoming.getStringExtra(NotificationHelper.EXTRA_CHAT_NAME)
                                            if (!phone.isNullOrBlank()) {
                                                pushDest(OnlineNavDest.Chat(phone, name ?: phone))
                                            } else {
                                                pushDest(OnlineNavDest.Tab(AppScreen.MESSAGES))
                                            }
                                        }
                                        "MESSAGES" -> pushDest(OnlineNavDest.Tab(AppScreen.MESSAGES))
                                        "FRIENDS" -> pushDest(OnlineNavDest.Tab(AppScreen.FRIENDS))
                                        "CALLS" -> pushDest(OnlineNavDest.Tab(AppScreen.CALLS))
                                        "PROFILE" -> pushDest(OnlineNavDest.UserProfile(null))
                                    }
                                    pendingIntentFlow.value = null
                                }
                            }
                        }

                        val incomingRequestsCount = remember(friendships, user) {
                            val meId = user?.id ?: ""
                            friendships.count { it.addresseeId == meId && it.status == "PENDING" }
                        }

                        val unreadMessagesCount = remember(conversations) {
                            conversations.sumOf { it.unreadCount }
                        }

                        var previousOnlineState by remember { mutableStateOf<Boolean?>(null) }
                        LaunchedEffect(isOnline) {
                            if (previousOnlineState != null && previousOnlineState != isOnline) {
                                if (isOnline) {
                                    NillBookRepository.syncOfflineData()
                                    NillBookRepository.syncOfflineMessagesForCurrentUser()
                                }
                            }
                            previousOnlineState = isOnline
                        }

                        LaunchedEffect(Unit) {
                            NotificationHelper.inAppAlerts.collect { alert ->
                                activeInAppAlert = alert
                            }
                        }

                        LaunchedEffect(activeInAppAlert) {
                            if (activeInAppAlert != null) {
                                delay(4000L)
                                activeInAppAlert = null
                            }
                        }

                        BackHandler(
                            enabled = globalCallTarget != null || (isOnline && navStack.size > 1)
                        ) {
                            if (globalCallTarget != null) {
                                globalCallTarget = null
                            } else if (isOnline) {
                                popDest()
                            }
                        }

                        Box(modifier = Modifier.fillMaxSize()) {
                            AnimatedContent(
                                targetState = isOnline,
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "dual_ui_system_switch"
                            ) { isOnlineActive ->
                                if (isOnlineActive) {
                                    Scaffold(
                                        modifier = Modifier.fillMaxSize(),
                                        containerColor = Slate950,
                                        contentWindowInsets = if (isChatActive) WindowInsets(0, 0, 0, 0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
                                        topBar = {
                                            if (!isChatActive) {
                                                NillBookTopBar(
                                                    currentScreen = currentScreen,
                                                    userName = user?.name ?: "NillBook",
                                                    userPhoto = user?.photo,
                                                    friendRequestsCount = incomingRequestsCount,
                                                    isOnline = true,
                                                    networkState = networkState,
                                                    onToggleOnlineMode = { NetworkMonitor.toggleSimulationMode() },
                                                    onProfileClick = {
                                                        pushDest(OnlineNavDest.UserProfile(null))
                                                    }
                                                )
                                            }
                                        },
                                        bottomBar = {
                                            if (!isChatActive) {
                                                NillBookBottomBar(
                                                    currentScreen = currentScreen,
                                                    friendRequestsCount = incomingRequestsCount,
                                                    unreadMessagesCount = unreadMessagesCount,
                                                    onScreenSelected = { screen ->
                                                        if (screen == AppScreen.PROFILE) {
                                                            pushDest(OnlineNavDest.UserProfile(null))
                                                        } else {
                                                            pushDest(OnlineNavDest.Tab(screen))
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    ) { innerPadding ->
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(innerPadding)
                                        ) {
                                            AnimatedContent(
                                                targetState = currentScreen,
                                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                                label = "screen_transition"
                                            ) { screen ->
                                                when (screen) {
                                                    AppScreen.SEARCH -> {
                                                        SearchScreen(
                                                            onAddContactDirectly = { name, phone ->
                                                                pendingAddName = name
                                                                pendingAddPhone = phone
                                                                pushDest(OnlineNavDest.Tab(AppScreen.CONTACTS))
                                                            },
                                                            onOpenChat = { phone, name ->
                                                                pushDest(OnlineNavDest.Chat(phone, name))
                                                            },
                                                            onViewProfile = { uid ->
                                                                pushDest(OnlineNavDest.UserProfile(uid))
                                                            },
                                                             onTriggerCall = { name, phone, hidePhone ->
                                                                globalCallTarget = Triple(name, phone, hidePhone)
                                                            }
                                                        )
                                                    }
                                                    AppScreen.MESSAGES -> {
                                                        MessagesScreen(
                                                            initialPhone = activeChatPhone,
                                                            initialName = activeChatName,
                                                            onOpenChat = { phone, name ->
                                                                pushDest(OnlineNavDest.Chat(phone, name))
                                                            },
                                                            onClearTarget = {
                                                                if (navStack.lastOrNull() is OnlineNavDest.Chat) {
                                                                    popDest()
                                                                }
                                                            },
                                                            onViewProfile = { uidOrPhone ->
                                                                pushDest(OnlineNavDest.UserProfile(uidOrPhone))
                                                            },
                                                            onTriggerCall = { name, phone ->
                                                                globalCallTarget = Triple(name, phone, false)
                                                            }
                                                        )
                                                    }
                                                    AppScreen.CONTACTS -> {
                                                        ContactsScreen(
                                                            initialAddName = pendingAddName,
                                                            initialAddPhone = pendingAddPhone,
                                                            onOpenChat = { phone, name ->
                                                                pushDest(OnlineNavDest.Chat(phone, name))
                                                            },
                                                            onViewProfile = { phoneOrUid ->
                                                                pushDest(OnlineNavDest.UserProfile(phoneOrUid))
                                                            }
                                                        )
                                                        LaunchedEffect(pendingAddName, pendingAddPhone) {
                                                            if (pendingAddName != null || pendingAddPhone != null) {
                                                                pendingAddName = null
                                                                pendingAddPhone = null
                                                            }
                                                        }
                                                    }
                                                    AppScreen.FRIENDS -> {
                                                        FriendsScreen(
                                                            onOpenChat = { phone, name ->
                                                                pushDest(OnlineNavDest.Chat(phone, name))
                                                            },
                                                            onViewProfile = { uid ->
                                                                pushDest(OnlineNavDest.UserProfile(uid))
                                                            },
                                                            onTriggerCall = { name, phone ->
                                                                globalCallTarget = Triple(name, phone, false)
                                                            }
                                                        )
                                                    }
                                                    AppScreen.CALLS -> {
                                                        CallsScreen(
                                                            onTriggerCall = { name, phone ->
                                                                globalCallTarget = Triple(name, phone, false)
                                                            },
                                                            onOpenChat = { phone, name ->
                                                                pushDest(OnlineNavDest.Chat(phone, name))
                                                            },
                                                            onViewProfile = { phoneOrUid ->
                                                                pushDest(OnlineNavDest.UserProfile(phoneOrUid))
                                                            },
                                                            initialDialNumber = pendingDialNumber,
                                                            onClearInitialDial = { pendingDialNumber = null }
                                                        )
                                                    }
                                                    AppScreen.PROFILE -> {
                                                        ProfileScreen(
                                                            targetUserId = viewingProfileUserId,
                                                            onOpenAuth = {
                                                                NillBookRepository.logout(context)
                                                            },
                                                            onBack = if (navStack.size > 1) {
                                                                { popDest() }
                                                            } else null,
                                                            onOpenChat = { phone, name ->
                                                                pushDest(OnlineNavDest.Chat(phone, name))
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                     OfflineDashboardScreen(
                                        onTriggerCall = { name, phone ->
                                            globalCallTarget = Triple(name, phone, false)
                                        }
                                    )
                                }
                            }

                            activeInAppAlert?.let { alert ->
                                Surface(
                                    color = Slate900,
                                    shape = RoundedCornerShape(14.dp),
                                    border = CardDefaults.outlinedCardBorder().copy(
                                        brush = androidx.compose.ui.graphics.SolidColor(Cyan400.copy(alpha = 0.7f))
                                    ),
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .statusBarsPadding()
                                        .padding(top = 10.dp, start = 16.dp, end = 16.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            when (alert.navTarget) {
                                                "CHAT" -> if (!alert.chatPhone.isNullOrBlank()) {
                                                    pushDest(OnlineNavDest.Chat(alert.chatPhone, alert.chatName ?: alert.chatPhone))
                                                } else {
                                                    pushDest(OnlineNavDest.Tab(AppScreen.MESSAGES))
                                                }
                                                "FRIENDS" -> pushDest(OnlineNavDest.Tab(AppScreen.FRIENDS))
                                                "CALLS" -> pushDest(OnlineNavDest.Tab(AppScreen.CALLS))
                                                "MESSAGES" -> pushDest(OnlineNavDest.Tab(AppScreen.MESSAGES))
                                            }
                                            activeInAppAlert = null
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.logo),
                                            contentDescription = "NillBook Logo",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column {
                                            Text(alert.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            Text(alert.message, color = Slate300, fontSize = 11.sp, maxLines = 2)
                                        }
                                    }
                                }
                            }

                            globalCallTarget?.let { (targetName, targetPhone, hidePhone) ->
                                SmartCallOptionDialog(
                                    contactName = targetName,
                                    phone = targetPhone,
                                    isOnline = isOnline,
                                    hidePhone = hidePhone,
                                    onDismiss = { globalCallTarget = null },
                                    onInternetAudioCall = {
                                        NillBookRepository.startInternetCall(
                                            targetName,
                                            targetPhone,
                                            CallMode.INTERNET_AUDIO,
                                            hidePhone = hidePhone
                                        )
                                    },
                                    onInternetVideoCall = {
                                        NillBookRepository.startInternetCall(
                                            targetName,
                                            targetPhone,
                                            CallMode.INTERNET_VIDEO,
                                            hidePhone = hidePhone
                                        )
                                    },
                                    onSimCall = { simSlot ->
                                        directCallInvoker(targetName, targetPhone, simSlot, hidePhone)
                                    }
                                )
                            }

                            activeCallState?.let { callState ->
                                ActiveCallScreenModal(
                                    callState = callState,
                                    onMuteToggle = { NillBookRepository.toggleCallMute() },
                                    onSpeakerToggle = { NillBookRepository.toggleCallSpeaker() },
                                    onVideoToggle = { NillBookRepository.toggleCallVideo() },
                                    onEndCall = { NillBookRepository.endActiveCall() },
                                    onAnswerCall = { NillBookRepository.answerIncomingOnlineCall() },
                                    onDeclineCall = { NillBookRepository.declineIncomingOnlineCall() },
                                    onFallbackSimCall = {
                                        val name = callState.contactName
                                        val phone = callState.phone
                                        val hidden = callState.hidePhone
                                        NillBookRepository.endActiveCall()
                                        directCallInvoker(name, phone, "SIM 1", hidden)
                                    }
                                )
                            }
                        }
                    }
                }

                if (showInstallDialerPrompt) {
                    AlertDialog(
                        onDismissRequest = {
                            PermissionManager.markDefaultDialerPrompted(context)
                            showInstallDialerPrompt = false
                        },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.PhoneInTalk,
                                contentDescription = null,
                                tint = Emerald400
                            )
                        },
                        title = {
                            Text(
                                text = "Enable In-App Calls?",
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        text = {
                            Text(
                                text = "Set NillBook as your default Phone app so incoming and outgoing SIM calls open directly inside NillBook. If you skip now, you can turn it on anytime from Profile → Settings.",
                                color = Slate300,
                                fontSize = 13.sp
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    PermissionManager.markDefaultDialerPrompted(context)
                                    val roleIntent = com.example.telecom.CellularCallManager
                                        .createRequestDefaultDialerIntent(context)
                                    if (roleIntent != null) {
                                        installDialerRoleLauncher.launch(roleIntent)
                                    } else {
                                        showInstallDialerPrompt = false
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Emerald400,
                                    contentColor = Slate950
                                ),
                                modifier = Modifier.testTag("install_dialer_enable_btn")
                            ) {
                                Text("Enable", fontWeight = FontWeight.Bold)
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    PermissionManager.markDefaultDialerPrompted(context)
                                    showInstallDialerPrompt = false
                                },
                                modifier = Modifier.testTag("install_dialer_skip_btn")
                            ) {
                                Text("Later (in Settings)", color = Slate400)
                            }
                        },
                        containerColor = Slate900
                    )
                }
            }
        }
    }
}
