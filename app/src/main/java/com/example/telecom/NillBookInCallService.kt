package com.example.telecom

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.NillBookRepository
import com.example.data.NotificationHelper

class NillBookCallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
            ACTION_ANSWER_CALL -> CellularCallManager.answer()
            ACTION_DECLINE_CALL -> CellularCallManager.reject()
            ACTION_END_CALL -> CellularCallManager.disconnect()
        }
    }

    companion object {
        const val ACTION_ANSWER_CALL = "com.example.telecom.ACTION_ANSWER_CALL"
        const val ACTION_DECLINE_CALL = "com.example.telecom.ACTION_DECLINE_CALL"
        const val ACTION_END_CALL = "com.example.telecom.ACTION_END_CALL"
    }
}

class NillBookInCallService : InCallService() {

    companion object {
        private const val ONGOING_CALL_NOTIFICATION_ID = 9401
    }

    override fun onBind(intent: Intent?): IBinder? {
        CellularCallManager.attachService(this)
        return super.onBind(intent)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        CellularCallManager.detachService(this)
        cancelCallNotification()
        return super.onUnbind(intent)
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CellularCallManager.attachService(this)
        CellularCallManager.onCallAdded(call)
        postCallNotification(call)
        launchInCallScreen()
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        cancelCallNotification()
        CellularCallManager.onCallRemoved(call)
    }

    @Deprecated("Deprecated in Java")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        @Suppress("DEPRECATION")
        super.onCallAudioStateChanged(audioState)
        CellularCallManager.onAudioStateChanged(audioState)
    }

    private fun launchInCallScreen() {
        val intent = Intent(this, NillBookInCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun postCallNotification(call: Call) {
        NotificationHelper.initializeChannels(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val phone = call.details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"
        val callerName = call.details?.callerDisplayName?.takeIf { it.isNotBlank() }
            ?: NillBookRepository.getContactByPhone(phone)?.name
            ?: phone

        val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            call.details.state
        } else {
            @Suppress("DEPRECATION")
            call.state
        }
        val isRinging = state == Call.STATE_RINGING

        val fullScreenIntent = Intent(this, NillBookInCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            ONGOING_CALL_NOTIFICATION_ID,
            fullScreenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, NotificationHelper.CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification_nillbook)
            .setColor(0xFF06B6D4.toInt())
            .setContentTitle(callerName)
            .setContentText(if (isRinging) "Incoming SIM call • $phone" else "In-App SIM call • $phone")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(contentPendingIntent)
            .setFullScreenIntent(contentPendingIntent, true)

        NotificationHelper.getLargeLogoBitmap(this)?.let { builder.setLargeIcon(it) }

        if (isRinging) {
            val answerIntent = PendingIntent.getBroadcast(
                this,
                ONGOING_CALL_NOTIFICATION_ID + 1,
                Intent(this, NillBookCallActionReceiver::class.java).apply {
                    action = NillBookCallActionReceiver.ACTION_ANSWER_CALL
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val declineIntent = PendingIntent.getBroadcast(
                this,
                ONGOING_CALL_NOTIFICATION_ID + 2,
                Intent(this, NillBookCallActionReceiver::class.java).apply {
                    action = NillBookCallActionReceiver.ACTION_DECLINE_CALL
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, "Answer", answerIntent)
            builder.addAction(0, "Decline", declineIntent)
        } else {
            val endIntent = PendingIntent.getBroadcast(
                this,
                ONGOING_CALL_NOTIFICATION_ID + 3,
                Intent(this, NillBookCallActionReceiver::class.java).apply {
                    action = NillBookCallActionReceiver.ACTION_END_CALL
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, "End Call", endIntent)
        }

        try {
            NotificationManagerCompat.from(this).notify(ONGOING_CALL_NOTIFICATION_ID, builder.build())
        } catch (_: SecurityException) {
        }
    }

    private fun cancelCallNotification() {
        try {
            NotificationManagerCompat.from(this).cancel(ONGOING_CALL_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }
}
