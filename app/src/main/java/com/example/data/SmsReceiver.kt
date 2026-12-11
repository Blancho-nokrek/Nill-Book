package com.example.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val grouped = linkedMapOf<String, StringBuilder>()
        for (sms in messages) {
            val sender = sms.displayOriginatingAddress ?: sms.originatingAddress ?: continue
            val body = sms.messageBody ?: ""
            grouped.getOrPut(sender) { StringBuilder() }.append(body)
        }

        grouped.forEach { (sender, bodyBuilder) ->
            val fullBody = bodyBuilder.toString().trim()
            if (fullBody.isNotEmpty()) {
                NillBookRepository.receiveIncomingSms(context, sender, fullBody)
                val displayName = NillBookRepository.getContactByPhone(sender)?.name ?: sender
                NotificationHelper.showNotification(
                    context = context,
                    title = "SMS from $displayName",
                    message = fullBody,
                    channelId = NotificationHelper.CHANNEL_MESSAGES,
                    navTarget = "CHAT",
                    chatPhone = sender,
                    chatName = displayName
                )
            }
        }
    }
}
