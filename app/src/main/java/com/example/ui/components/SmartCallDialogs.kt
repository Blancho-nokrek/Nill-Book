package com.example.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.*
import com.example.ui.theme.*
import kotlinx.coroutines.delay

@Composable
fun rememberDirectCallInvoker(): (name: String, phone: String, simSlot: String) -> Unit {
    val context = LocalContext.current
    var pendingCall by remember { mutableStateOf<Triple<String, String, String>?>(null) }

    val callPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        val call = pendingCall ?: return@rememberLauncherForActivityResult
        pendingCall = null
        DirectCommunicationHelper.makeDirectCall(
            context = context,
            phone = call.second,
            simSlot = call.third,
            allowDialerFallback = true
        )
    }

    return remember(context) {
        { name, phone, simSlot ->
            val cleaned = DirectCommunicationHelper.sanitizeDialNumber(phone)
            if (cleaned.isNotBlank() && !phone.contains("•")) {
                NillBookRepository.recordCall(
                    name = name,
                    phone = cleaned,
                    type = CallType.OUTGOING,
                    mode = CallMode.SIM_CARRIER,
                    simSlot = simSlot
                )
            }
            if (DirectCommunicationHelper.hasCallPermission(context)) {
                DirectCommunicationHelper.makeDirectCall(
                    context = context,
                    phone = phone,
                    simSlot = simSlot,
                    allowDialerFallback = true
                )
            } else {
                pendingCall = Triple(name, phone, simSlot)
                callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
            }
        }
    }
}

@Composable
fun SmartCallOptionDialog(
    contactName: String,
    phone: String,
    isOnline: Boolean,
    onDismiss: () -> Unit,
    onInternetAudioCall: () -> Unit,
    onInternetVideoCall: () -> Unit,
    onSimCall: (simSlot: String) -> Unit,
    secondaryPhone: String? = null,
    onCallSpecificNumber: ((selectedPhone: String, simSlot: String) -> Unit)? = null,
    onInternetCallSpecificNumber: ((selectedPhone: String, mode: CallMode) -> Unit)? = null
) {
    val context = LocalContext.current
    var activePhone by remember(phone) { mutableStateOf(phone) }
    var isDefaultDialer by remember { mutableStateOf(com.example.telecom.CellularCallManager.isDefaultDialer(context)) }
    val dialerRoleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        isDefaultDialer = com.example.telecom.CellularCallManager.isDefaultDialer(context)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = Slate900,
            border = CardDefaults.outlinedCardBorder().copy(
                brush = Brush.verticalGradient(listOf(Emerald400.copy(alpha = 0.55f), Slate800))
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp)
                .testTag("smart_call_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Phone-Style Caller Header
                Box(modifier = Modifier.fillMaxWidth()) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(30.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Slate400)
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ProfileAvatarPlaceholder(name = contactName, size = 54)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = contactName,
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = activePhone,
                            color = Cyan400,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace
                        )

                        if (!secondaryPhone.isNullOrBlank() && secondaryPhone != phone) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(phone to "Primary", secondaryPhone to "Secondary").forEach { (num, label) ->
                                    val isChosen = activePhone == num
                                    Surface(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { activePhone = num },
                                        color = if (isChosen) Cyan400 else Slate800
                                    ) {
                                        Text(
                                            text = "$label: $num",
                                            color = if (isChosen) Slate950 else Slate300,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = Slate800)

                // PHONE CALL VIA SIM (DIRECT CALL — CHOOSE SIM 1 OR SIM 2)
                Text(
                    text = "SIM PHONE CALL (CHOOSE SIM)",
                    color = Amber400,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    listOf("SIM 1", "SIM 2").forEach { sim ->
                        Button(
                            onClick = {
                                val targetNumber = activePhone
                                onDismiss()
                                if (onCallSpecificNumber != null) {
                                    onCallSpecificNumber(targetNumber, sim)
                                } else {
                                    onSimCall(sim)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (sim == "SIM 1") Emerald400 else Amber400,
                                contentColor = Slate950
                            ),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(58.dp)
                                .testTag(if (sim == "SIM 1") "confirm_sim_call_button" else "confirm_sim2_call_button")
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(sim, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                                Text(
                                    text = "Direct Call",
                                    fontSize = 10.sp,
                                    color = Slate950.copy(alpha = 0.8f)
                                )
                            }
                        }
                    }
                }

                Surface(
                    color = if (isDefaultDialer) Emerald400.copy(alpha = 0.12f) else Cyan400.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(
                        0.8.dp,
                        if (isDefaultDialer) Emerald400.copy(alpha = 0.4f) else Cyan400.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !isDefaultDialer) {
                            val roleIntent = com.example.telecom.CellularCallManager.createRequestDefaultDialerIntent(context)
                            if (roleIntent != null) {
                                dialerRoleLauncher.launch(roleIntent)
                            }
                        }
                        .testTag("smart_call_default_dialer_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isDefaultDialer) Icons.Default.CheckCircle else Icons.Default.PhoneAndroid,
                            contentDescription = null,
                            tint = if (isDefaultDialer) Emerald400 else Cyan400,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isDefaultDialer) {
                                "In-App Call Screen Active (calls stay in NillBook)"
                            } else {
                                "Tap to set NillBook as Phone App (keep SIM calls in-app)"
                            },
                            color = if (isDefaultDialer) Emerald400 else Cyan300,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Text(
                    text = LanguageManager.t("sim_charges_disclaimer"),
                    color = Slate400,
                    fontSize = 10.sp
                )

                HorizontalDivider(color = Slate800)

                val isRegisteredPeer = remember(activePhone) {
                    NillBookRepository.isUserRegistered(activePhone)
                }

                // ONLINE CALL (FREE OVER INTERNET)
                Text(
                    text = "ONLINE PHONE CALL (DATA / WI-FI)",
                    color = Cyan400,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isOnline) {
                                val targetNumber = activePhone
                                onDismiss()
                                if (onInternetCallSpecificNumber != null) {
                                    onInternetCallSpecificNumber(targetNumber, CallMode.INTERNET_AUDIO)
                                } else {
                                    onInternetAudioCall()
                                }
                            }
                            .testTag("option_internet_audio_call"),
                        color = if (isOnline) Slate950 else Slate950.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isOnline) Cyan400.copy(alpha = 0.45f) else Slate800
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Default.PhoneInTalk,
                                contentDescription = "Online Audio Call",
                                tint = if (isOnline) Cyan400 else Slate600,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Online Audio",
                                color = if (isOnline) Color.White else Slate500,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    !isOnline -> "Offline"
                                    isRegisteredPeer -> "NillBook HD"
                                    else -> "Check Online"
                                },
                                color = when {
                                    !isOnline -> Red400
                                    isRegisteredPeer -> Emerald400
                                    else -> Cyan400
                                },
                                fontSize = 10.sp
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isOnline) {
                                val targetNumber = activePhone
                                onDismiss()
                                if (onInternetCallSpecificNumber != null) {
                                    onInternetCallSpecificNumber(targetNumber, CallMode.INTERNET_VIDEO)
                                } else {
                                    onInternetVideoCall()
                                }
                            }
                            .testTag("option_internet_video_call"),
                        color = if (isOnline) Slate950 else Slate950.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isOnline) Emerald400.copy(alpha = 0.45f) else Slate800
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Default.Videocam,
                                contentDescription = "Online Video Call",
                                tint = if (isOnline) Emerald400 else Slate600,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Online Video",
                                color = if (isOnline) Color.White else Slate500,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    !isOnline -> "Offline"
                                    isRegisteredPeer -> "NillBook HD"
                                    else -> "Check Online"
                                },
                                color = when {
                                    !isOnline -> Red400
                                    isRegisteredPeer -> Emerald400
                                    else -> Cyan400
                                },
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

// Active In-App Online Call Screen Modal with Signaling, Ringing, Answer/Decline & Audio Controls
@Composable
fun ActiveCallScreenModal(
    callState: ActiveCallState,
    onMuteToggle: () -> Unit,
    onSpeakerToggle: () -> Unit,
    onVideoToggle: () -> Unit,
    onEndCall: () -> Unit,
    onAnswerCall: () -> Unit = {},
    onDeclineCall: () -> Unit = {},
    onFallbackSimCall: () -> Unit = {}
) {
    val context = LocalContext.current
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    val audioPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(callState.callId, callState.mode) {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (callState.mode == CallMode.INTERNET_VIDEO &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.CAMERA
        }
        if (needed.isNotEmpty()) {
            audioPermLauncher.launch(needed.toTypedArray())
        }
    }

    val formattedDuration = remember(callState.durationSeconds) {
        val mins = callState.durationSeconds / 60
        val secs = callState.durationSeconds % 60
        String.format("%02d:%02d", mins, secs)
    }

    val badgeColor = when {
        callState.callError != null -> Red400
        callState.isConnected -> Emerald400
        else -> Amber400
    }

    Dialog(
        onDismissRequest = {
            if (callState.isIncoming && !callState.isConnected) onDeclineCall() else onEndCall()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Slate950
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                if (callState.mode == CallMode.INTERNET_VIDEO) Slate900 else Slate950,
                                Slate950,
                                if (callState.mode == CallMode.INTERNET_VIDEO) Slate900 else Slate950
                            )
                        )
                    )
            ) {
                // Top header
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 56.dp, start = 20.dp, end = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Status Badge
                    Surface(
                        color = Slate900,
                        shape = RoundedCornerShape(20.dp),
                        border = CardDefaults.outlinedCardBorder().copy(
                            brush = androidx.compose.ui.graphics.SolidColor(badgeColor.copy(alpha = 0.55f))
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(badgeColor)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = callState.statusLabel,
                                color = badgeColor,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(32.dp))

                    ProfileAvatarPlaceholder(name = callState.contactName, size = 110)

                    Spacer(modifier = Modifier.height(18.dp))

                    Text(
                        text = callState.contactName,
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = callState.phone,
                        color = Cyan400,
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Monospace
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = when {
                            callState.isConnected -> formattedDuration
                            callState.callError != null -> "Unable to Connect"
                            callState.isIncoming -> "Tap Answer to Connect"
                            else -> "Calling over Internet..."
                        },
                        color = if (callState.isConnected) Slate300 else badgeColor,
                        fontSize = if (callState.isConnected) 20.sp else 15.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium
                    )

                    if (!micGranted && callState.callError == null) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Surface(
                            color = Amber400.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Amber400.copy(alpha = 0.45f)),
                            modifier = Modifier.clickable {
                                audioPermLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                            }
                        ) {
                            Text(
                                text = "Tap to allow Microphone permission for voice",
                                color = Amber400,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }

                    if (callState.callError != null) {
                        Spacer(modifier = Modifier.height(22.dp))
                        Surface(
                            color = Slate900,
                            shape = RoundedCornerShape(18.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Red400.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = callState.callError,
                                    color = Slate300,
                                    fontSize = 13.sp
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = onFallbackSimCall,
                                        colors = ButtonDefaults.buttonColors(containerColor = Emerald400, contentColor = Slate950),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("fallback_sim_call_btn")
                                    ) {
                                        Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Call via SIM", fontWeight = FontWeight.Bold)
                                    }
                                    OutlinedButton(
                                        onClick = onEndCall,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("close_call_error_btn")
                                    ) {
                                        Text("Close", color = Slate300)
                                    }
                                }
                            }
                        }
                    }
                }

                // If Video Call: Picture-in-picture self camera
                if (callState.mode == CallMode.INTERNET_VIDEO && callState.callError == null) {
                    Card(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 130.dp, end = 20.dp)
                            .size(width = 100.dp, height = 140.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Slate900),
                        border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(Cyan400))
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (callState.isVideoDisabled) {
                                Icon(Icons.Default.VideocamOff, contentDescription = null, tint = Red400, modifier = Modifier.size(32.dp))
                            } else {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.Face, contentDescription = null, tint = Cyan400, modifier = Modifier.size(38.dp))
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text("Self Camera", color = Slate400, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }

                // Bottom Call Controls
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 54.dp, start = 20.dp, end = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (callState.isIncoming && !callState.isConnected && callState.callError == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = onDeclineCall,
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(Red400)
                                        .testTag("decline_online_call_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CallEnd,
                                        contentDescription = "Decline Call",
                                        tint = Slate950,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("Decline", color = Red400, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }

                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = onAnswerCall,
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(Emerald400)
                                        .testTag("answer_online_call_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Call,
                                        contentDescription = "Answer Call",
                                        tint = Slate950,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("Answer", color = Emerald400, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else if (callState.callError == null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(32.dp))
                                .background(Slate900.copy(alpha = 0.95f))
                                .border(1.dp, Slate800, RoundedCornerShape(32.dp))
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Mic Mute toggle
                            IconButton(
                                onClick = onMuteToggle,
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(if (callState.isMuted) Red400 else Slate800)
                                    .testTag("call_mute_toggle")
                            ) {
                                Icon(
                                    imageVector = if (callState.isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                    contentDescription = "Mute",
                                    tint = if (callState.isMuted) Slate950 else Color.White
                                )
                            }

                            // Speakerphone toggle
                            IconButton(
                                onClick = onSpeakerToggle,
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(if (callState.isSpeakerOn) Cyan400 else Slate800)
                                    .testTag("call_speaker_toggle")
                            ) {
                                Icon(
                                    imageVector = if (callState.isSpeakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeDown,
                                    contentDescription = "Speaker",
                                    tint = if (callState.isSpeakerOn) Slate950 else Color.White
                                )
                            }

                            // Video toggle (if video call)
                            if (callState.mode == CallMode.INTERNET_VIDEO) {
                                IconButton(
                                    onClick = onVideoToggle,
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(if (callState.isVideoDisabled) Red400 else Slate800)
                                        .testTag("call_video_toggle")
                                ) {
                                    Icon(
                                        imageVector = if (callState.isVideoDisabled) Icons.Default.VideocamOff else Icons.Default.Videocam,
                                        contentDescription = "Camera",
                                        tint = if (callState.isVideoDisabled) Slate950 else Color.White
                                    )
                                }

                                // Switch Camera (Front / Back)
                                var isFrontCam by remember { mutableStateOf(true) }
                                IconButton(
                                    onClick = { isFrontCam = !isFrontCam },
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(if (isFrontCam) Slate800 else Cyan950)
                                        .testTag("call_switch_camera")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Cameraswitch,
                                        contentDescription = "Switch Camera",
                                        tint = Cyan400
                                    )
                                }
                            }

                            // End Call (Red)
                            IconButton(
                                onClick = onEndCall,
                                modifier = Modifier
                                    .size(60.dp)
                                    .clip(CircleShape)
                                    .background(Red400)
                                    .testTag("end_active_call_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CallEnd,
                                    contentDescription = "End Call",
                                    tint = Slate950,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
