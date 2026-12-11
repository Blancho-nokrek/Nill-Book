package com.example.telecom

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.ProfileAvatarPlaceholder
import com.example.ui.theme.*
import kotlinx.coroutines.delay

class NillBookInCallActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureLockScreenDisplay()

        setContent {
            NillBookTheme {
                val uiState by CellularCallManager.callUiState.collectAsState()

                LaunchedEffect(uiState?.isEnded, uiState == null) {
                    if (uiState == null) {
                        delay(400L)
                        if (CellularCallManager.callUiState.value == null && !isFinishing) {
                            finish()
                        }
                    } else if (uiState?.isEnded == true) {
                        delay(1200L)
                        if (!isFinishing) {
                            finish()
                        }
                    }
                }

                InCallCellularScreen(
                    state = uiState,
                    onAnswer = { CellularCallManager.answer() },
                    onReject = { CellularCallManager.reject() },
                    onDisconnect = { CellularCallManager.disconnect() },
                    onToggleMute = { CellularCallManager.toggleMute() },
                    onToggleSpeaker = { CellularCallManager.toggleSpeaker() },
                    onToggleHold = { CellularCallManager.toggleHold() },
                    onDtmfDigit = { digit ->
                        CellularCallManager.playDtmf(digit)
                    },
                    onStopDtmf = { CellularCallManager.stopDtmf() },
                    onCloseScreen = { finish() }
                )

                val shouldUseProximity = uiState != null && uiState?.isEnded != true && uiState?.isSpeakerOn != true
                ProximityScreenOffGuard(enabled = shouldUseProximity)
            }
        }
    }

    override fun onDestroy() {
        CallProximityController.setProximityEnabled(this, false)
        super.onDestroy()
    }

    private fun configureLockScreenDisplay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
    }
}

@Composable
private fun InCallCellularScreen(
    state: CellularCallUiState?,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleHold: () -> Unit,
    onDtmfDigit: (Char) -> Unit,
    onStopDtmf: () -> Unit,
    onCloseScreen: () -> Unit
) {
    var showKeypad by remember { mutableStateOf(false) }
    var dtmfInput by remember { mutableStateOf("") }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Slate950
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Slate900, Slate950, Slate950)
                    )
                )
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            if (state == null) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = Cyan400)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Connecting SIM call...", color = Slate300, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(16.dp))
                    TextButton(onClick = onCloseScreen) {
                        Text("Dismiss", color = Slate400)
                    }
                }
            } else {
                val formattedTime = remember(state.durationSeconds) {
                    val m = state.durationSeconds / 60
                    val s = state.durationSeconds % 60
                    String.format("%02d:%02d", m, s)
                }

                // Top caller header
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 36.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(
                        color = Slate900,
                        shape = RoundedCornerShape(20.dp),
                        border = CardDefaults.outlinedCardBorder().copy(
                            brush = androidx.compose.ui.graphics.SolidColor(
                                if (state.isEnded) Red400.copy(alpha = 0.6f)
                                else if (state.isIncomingRinging) Amber400.copy(alpha = 0.7f)
                                else Emerald400.copy(alpha = 0.6f)
                            )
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
                                    .background(
                                        when {
                                            state.isEnded -> Red400
                                            state.isIncomingRinging -> Amber400
                                            state.isOnHold -> Amber400
                                            else -> Emerald400
                                        }
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "NILLBOOK SIM • ${state.stateLabel.uppercase()}",
                                color = when {
                                    state.isEnded -> Red400
                                    state.isIncomingRinging -> Amber400
                                    else -> Emerald400
                                },
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(28.dp))

                    ProfileAvatarPlaceholder(name = state.contactName, size = 104)

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = state.contactName,
                        color = Color.White,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = state.phone,
                        color = Cyan400,
                        fontSize = 15.sp,
                        fontFamily = FontFamily.Monospace
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = if (state.durationSeconds > 0 || state.state == android.telecom.Call.STATE_ACTIVE) formattedTime else state.stateLabel,
                        color = Slate300,
                        fontSize = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium
                    )
                }

                // Bottom controls
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    AnimatedVisibility(visible = showKeypad && !state.isIncomingRinging && !state.isEnded) {
                        Surface(
                            color = Slate900,
                            shape = RoundedCornerShape(22.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Slate800),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = dtmfInput.ifEmpty { "DTMF Keypad" },
                                    color = if (dtmfInput.isEmpty()) Slate500 else Color.White,
                                    fontSize = 18.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                val rows = listOf(
                                    listOf('1', '2', '3'),
                                    listOf('4', '5', '6'),
                                    listOf('7', '8', '9'),
                                    listOf('*', '0', '#')
                                )
                                rows.forEach { r ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                        horizontalArrangement = Arrangement.SpaceEvenly
                                    ) {
                                        r.forEach { digit ->
                                            Surface(
                                                modifier = Modifier
                                                    .size(64.dp, 46.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .clickable {
                                                        dtmfInput += digit
                                                        onDtmfDigit(digit)
                                                        onStopDtmf()
                                                    },
                                                color = Slate800
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = digit.toString(),
                                                        color = Color.White,
                                                        fontSize = 19.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.isIncomingRinging) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = onReject,
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(Red400)
                                        .testTag("incall_decline_btn")
                                ) {
                                    Icon(Icons.Default.CallEnd, contentDescription = "Decline", tint = Slate950, modifier = Modifier.size(30.dp))
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("Decline", color = Red400, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }

                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                IconButton(
                                    onClick = onAnswer,
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(Emerald400)
                                        .testTag("incall_answer_btn")
                                ) {
                                    Icon(Icons.Default.Call, contentDescription = "Answer", tint = Slate950, modifier = Modifier.size(30.dp))
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text("Answer", color = Emerald400, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        Surface(
                            color = Slate900.copy(alpha = 0.96f),
                            shape = RoundedCornerShape(28.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Slate800),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                InCallActionTile(
                                    icon = if (state.isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                    label = if (state.isMuted) "Unmute" else "Mute",
                                    isActive = state.isMuted,
                                    activeColor = Red400,
                                    onClick = onToggleMute,
                                    testTag = "incall_mute_btn"
                                )
                                InCallActionTile(
                                    icon = Icons.Default.Dialpad,
                                    label = "Keypad",
                                    isActive = showKeypad,
                                    activeColor = Cyan400,
                                    onClick = { showKeypad = !showKeypad },
                                    testTag = "incall_keypad_btn"
                                )
                                InCallActionTile(
                                    icon = if (state.isSpeakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeDown,
                                    label = "Speaker",
                                    isActive = state.isSpeakerOn,
                                    activeColor = Cyan400,
                                    onClick = onToggleSpeaker,
                                    testTag = "incall_speaker_btn"
                                )
                                InCallActionTile(
                                    icon = if (state.isOnHold) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    label = if (state.isOnHold) "Resume" else "Hold",
                                    isActive = state.isOnHold,
                                    activeColor = Amber400,
                                    onClick = onToggleHold,
                                    testTag = "incall_hold_btn"
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                if (state.isEnded) onCloseScreen() else onDisconnect()
                            },
                            modifier = Modifier
                                .size(66.dp)
                                .clip(CircleShape)
                                .background(Red400)
                                .testTag("incall_end_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.CallEnd,
                                contentDescription = "End Call",
                                tint = Slate950,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InCallActionTile(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    testTag: String
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(if (isActive) activeColor else Slate800)
                .border(1.dp, if (isActive) activeColor else Slate700, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isActive) Slate950 else Color.White,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            color = if (isActive) activeColor else Slate300,
            fontSize = 11.sp,
            fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
        )
    }
}
