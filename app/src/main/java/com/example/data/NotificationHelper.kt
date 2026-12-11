package com.example.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

object NotificationHelper {

    const val CHANNEL_MESSAGES = "nillbook_messages"
    const val CHANNEL_CALLS = "nillbook_calls"
    const val CHANNEL_FRIENDS = "nillbook_friends"
    const val CHANNEL_SYSTEM = "nillbook_system"

    const val EXTRA_NAV_TARGET = "nillbook_nav_target"
    const val EXTRA_CHAT_PHONE = "nillbook_chat_phone"
    const val EXTRA_CHAT_NAME = "nillbook_chat_name"

    private val _inAppAlerts = MutableSharedFlow<InAppAlert>(extraBufferCapacity = 8)
    val inAppAlerts: SharedFlow<InAppAlert> = _inAppAlerts.asSharedFlow()

    data class InAppAlert(
        val title: String,
        val message: String,
        val type: String = CHANNEL_SYSTEM,
        val navTarget: String? = null,
        val chatPhone: String? = null,
        val chatName: String? = null
    )

    fun initializeChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val defaultMsgSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val msgChannel = NotificationChannel(
                CHANNEL_MESSAGES,
                "Messages & SMS",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Incoming encrypted messages and carrier SMS alerts"
                enableVibration(true)
                enableLights(true)
                setShowBadge(true)
                setSound(
                    defaultMsgSound,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }

            val callChannel = NotificationChannel(
                CHANNEL_CALLS,
                "Cellular & Online Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Ongoing and incoming voice & video calls"
                enableVibration(true)
                setShowBadge(true)
            }

            val friendChannel = NotificationChannel(
                CHANNEL_FRIENDS,
                "Friend Requests & Activity",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Friend invitations, acceptances, and caller updates"
                enableVibration(true)
                setShowBadge(true)
            }

            val systemChannel = NotificationChannel(
                CHANNEL_SYSTEM,
                "App Alerts & Sync",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Data sync, SMS status, and security updates"
                setShowBadge(true)
            }

            notificationManager.createNotificationChannels(
                listOf(msgChannel, callChannel, friendChannel, systemChannel)
            )
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun openNotificationSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.fromParts("package", context.packageName, null)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    fun showNotification(
        context: Context,
        title: String,
        message: String,
        channelId: String = CHANNEL_MESSAGES,
        navTarget: String? = null,
        chatPhone: String? = null,
        chatName: String? = null
    ) {
        val notifId = ((System.currentTimeMillis() and 0x7FFFFFFF).toInt()).coerceAtLeast(100)
        showNotification(
            context = context,
            channelId = channelId,
            notificationId = notifId,
            title = title,
            message = message,
            navTarget = navTarget,
            chatPhone = chatPhone,
            chatName = chatName
        )
    }

    private var cachedLogoBitmap: Bitmap? = null

    fun getLargeLogoBitmap(context: Context): Bitmap? {
        cachedLogoBitmap?.let { return it }
        return try {
            val raw = BitmapFactory.decodeResource(context.resources, R.drawable.logo) ?: return null
            val size = 128
            val scaled = Bitmap.createScaledBitmap(raw, size, size, true)
            val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val rect = Rect(0, 0, size, size)
            canvas.drawARGB(0, 0, 0, 0)
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            canvas.drawBitmap(scaled, rect, rect, paint)
            cachedLogoBitmap = output
            output
        } catch (_: Exception) {
            null
        }
    }

    fun showNotification(
        context: Context,
        channelId: String,
        notificationId: Int,
        title: String,
        message: String,
        navTarget: String? = null,
        chatPhone: String? = null,
        chatName: String? = null
    ) {
        initializeChannels(context)
        _inAppAlerts.tryEmit(
            InAppAlert(
                title = title,
                message = message,
                type = channelId,
                navTarget = navTarget,
                chatPhone = chatPhone,
                chatName = chatName
            )
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (navTarget != null) putExtra(EXTRA_NAV_TARGET, navTarget)
            if (chatPhone != null) putExtra(EXTRA_CHAT_PHONE, chatPhone)
            if (chatName != null) putExtra(EXTRA_CHAT_NAME, chatName)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val priority = when (channelId) {
            CHANNEL_MESSAGES, CHANNEL_CALLS, CHANNEL_FRIENDS -> NotificationCompat.PRIORITY_HIGH
            else -> NotificationCompat.PRIORITY_DEFAULT
        }
        val category = when (channelId) {
            CHANNEL_MESSAGES -> NotificationCompat.CATEGORY_MESSAGE
            CHANNEL_CALLS -> NotificationCompat.CATEGORY_CALL
            else -> NotificationCompat.CATEGORY_SOCIAL
        }

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_nillbook)
            .setColor(0xFF06B6D4.toInt())
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(priority)
            .setCategory(category)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        getLargeLogoBitmap(context)?.let { builder.setLargeIcon(it) }

        try {
            NotificationManagerCompat.from(context).notify(notificationId, builder.build())
        } catch (_: SecurityException) {
        }
    }
}
