package com.example.telecom

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import com.example.data.CallMode
import com.example.data.CallType
import com.example.data.NillBookRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class CellularCallUiState(
    val phone: String,
    val contactName: String,
    val state: Int,
    val stateLabel: String,
    val isIncomingRinging: Boolean,
    val isOnHold: Boolean,
    val isMuted: Boolean,
    val isSpeakerOn: Boolean,
    val durationSeconds: Int,
    val isEnded: Boolean
)

object CellularCallManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeService: InCallService? = null
    private var activeCall: Call? = null
    private var timerJob: Job? = null
    private var callStartTimeMs: Long = 0L

    private val _callUiState = MutableStateFlow<CellularCallUiState?>(null)
    val callUiState: StateFlow<CellularCallUiState?> = _callUiState.asStateFlow()

    fun isDefaultDialer(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                rm?.isRoleHeld(RoleManager.ROLE_DIALER) == true
            } else {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                tm?.defaultDialerPackage == context.packageName
            }
        } catch (_: Exception) {
            false
        }
    }

    fun createRequestDefaultDialerIntent(context: Context): Intent? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
                    rm.createRequestRoleIntent(RoleManager.ROLE_DIALER)
                } else null
            } else {
                @Suppress("DEPRECATION")
                Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
                    putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, context.packageName)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            syncStateFromCall(call)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            syncStateFromCall(call)
        }
    }

    fun attachService(service: InCallService) {
        activeService = service
    }

    fun detachService(service: InCallService) {
        if (activeService === service) {
            activeService = null
        }
    }

    fun onCallAdded(call: Call) {
        activeCall?.unregisterCallback(callCallback)
        activeCall = call
        callStartTimeMs = 0L
        timerJob?.cancel()
        call.registerCallback(callCallback)
        syncStateFromCall(call)
    }

    fun onCallRemoved(call: Call) {
        if (activeCall === call) {
            call.unregisterCallback(callCallback)
            timerJob?.cancel()
            val prev = _callUiState.value
            if (prev != null) {
                _callUiState.value = prev.copy(
                    state = Call.STATE_DISCONNECTED,
                    stateLabel = "Call Ended",
                    isEnded = true
                )
            }
            activeCall = null
            scope.launch {
                delay(1200L)
                if (activeCall == null) {
                    _callUiState.value = null
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun onAudioStateChanged(audioState: CallAudioState?) {
        val current = _callUiState.value ?: return
        val muted = audioState?.isMuted ?: current.isMuted
        val speaker = (audioState?.route == CallAudioState.ROUTE_SPEAKER)
        _callUiState.value = current.copy(isMuted = muted, isSpeakerOn = speaker)
    }

    @Suppress("DEPRECATION")
    private fun syncStateFromCall(call: Call) {
        val handle = call.details?.handle
        val phone = handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"
        val resolvedName = call.details?.callerDisplayName?.takeIf { it.isNotBlank() }
            ?: NillBookRepository.getContactByPhone(phone)?.name
            ?: phone

        val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            call.details.state
        } else {
            @Suppress("DEPRECATION")
            call.state
        }

        val label = when (state) {
            Call.STATE_NEW, Call.STATE_CONNECTING -> "Connecting..."
            Call.STATE_DIALING -> "Dialing via SIM..."
            Call.STATE_RINGING -> "Incoming SIM Call"
            Call.STATE_ACTIVE -> "Connected"
            Call.STATE_HOLDING -> "On Hold"
            Call.STATE_DISCONNECTING -> "Ending..."
            Call.STATE_DISCONNECTED -> "Call Ended"
            else -> "Cellular Call"
        }

        if (state == Call.STATE_ACTIVE && callStartTimeMs == 0L) {
            callStartTimeMs = System.currentTimeMillis()
            startTimer()
        }

        val audio = activeService?.callAudioState
        val elapsed = if (callStartTimeMs > 0L) {
            ((System.currentTimeMillis() - callStartTimeMs) / 1000L).toInt().coerceAtLeast(0)
        } else {
            _callUiState.value?.durationSeconds ?: 0
        }

        val prevEnded = _callUiState.value?.isEnded == true
        val endedNow = state == Call.STATE_DISCONNECTED
        if (endedNow && !prevEnded) {
            timerJob?.cancel()
            val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (call.details?.callDirection == Call.Details.DIRECTION_INCOMING) CallType.INCOMING else CallType.OUTGOING
            } else CallType.OUTGOING
            val durText = if (elapsed > 0) "${elapsed / 60}m ${elapsed % 60}s" else "0m 0s"
            NillBookRepository.recordCall(
                name = resolvedName,
                phone = phone,
                type = dir,
                mode = CallMode.SIM_CARRIER,
                simSlot = "SIM",
                duration = durText
            )
        }

        _callUiState.value = CellularCallUiState(
            phone = phone,
            contactName = resolvedName,
            state = state,
            stateLabel = label,
            isIncomingRinging = state == Call.STATE_RINGING,
            isOnHold = state == Call.STATE_HOLDING,
            isMuted = audio?.isMuted ?: false,
            isSpeakerOn = audio?.route == CallAudioState.ROUTE_SPEAKER,
            durationSeconds = elapsed,
            isEnded = endedNow
        )
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (true) {
                delay(1000L)
                val cur = _callUiState.value ?: break
                if (cur.isEnded) break
                val secs = if (callStartTimeMs > 0L) ((System.currentTimeMillis() - callStartTimeMs) / 1000L).toInt() else cur.durationSeconds + 1
                _callUiState.value = cur.copy(durationSeconds = secs)
            }
        }
    }

    fun answer() {
        val call = activeCall ?: return
        call.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY)
    }

    fun reject() {
        val call = activeCall ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            call.reject(Call.REJECT_REASON_DECLINED)
        } else {
            @Suppress("DEPRECATION")
            call.reject(false, null)
        }
    }

    fun disconnect() {
        val call = activeCall ?: return
        call.disconnect()
    }

    fun toggleHold() {
        val call = activeCall ?: return
        val cur = _callUiState.value ?: return
        if (cur.isOnHold) call.unhold() else call.hold()
    }

    fun toggleMute() {
        val cur = _callUiState.value ?: return
        activeService?.setMuted(!cur.isMuted)
    }

    @Suppress("DEPRECATION")
    fun toggleSpeaker() {
        val cur = _callUiState.value ?: return
        val newRoute = if (cur.isSpeakerOn) {
            CallAudioState.ROUTE_WIRED_OR_EARPIECE
        } else {
            CallAudioState.ROUTE_SPEAKER
        }
        activeService?.setAudioRoute(newRoute)
    }

    fun playDtmf(digit: Char) {
        activeCall?.playDtmfTone(digit)
    }

    fun stopDtmf() {
        activeCall?.stopDtmfTone()
    }
}
