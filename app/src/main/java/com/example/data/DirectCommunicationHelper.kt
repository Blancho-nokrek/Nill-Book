package com.example.data

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.Telephony
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.UUID

data class SimCardInfo(
    val slotIndex: Int,
    val carrierName: String,
    val number: String
)

object DirectCommunicationHelper {

    private const val TAG = "DirectCommHelper"
    const val ACTION_SMS_SENT = "com.example.NILLBOOK_SMS_SENT"
    const val ACTION_SMS_DELIVERED = "com.example.NILLBOOK_SMS_DELIVERED"
    private const val EXTRA_PHONE = "extra_phone"
    private const val EXTRA_MSG_ID = "extra_msg_id"

    private var smsStatusReceiverRegistered = false

    fun hasCallPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    fun hasSendSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasReadSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasReadCallLogPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    fun hasReadPhoneNumbersPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_NUMBERS) == PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Reads active SIM phone numbers from SubscriptionManager / TelephonyManager when permission is granted.
     */
    fun readDeviceSimNumbers(context: Context): List<SimCardInfo> {
        if (!hasReadPhoneNumbersPermission(context)) return emptyList()
        val found = mutableListOf<SimCardInfo>()
        val seenDigits = mutableSetOf<String>()

        try {
            val subMgr = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            @Suppress("MissingPermission")
            val activeSubs = subMgr?.activeSubscriptionInfoList.orEmpty()
            for (sub in activeSubs) {
                val rawNum = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        @Suppress("MissingPermission")
                        subMgr?.getPhoneNumber(sub.subscriptionId).orEmpty()
                    } else {
                        @Suppress("DEPRECATION")
                        sub.number.orEmpty()
                    }
                } catch (_: SecurityException) {
                    ""
                } catch (_: Exception) {
                    ""
                }.trim()
                val digits = rawNum.filter { it.isDigit() }
                if (digits.length >= 6 && seenDigits.add(digits.takeLast(10))) {
                    val formatted = PhoneUtils.toE164(rawNum) ?: rawNum
                    val carrier = sub.carrierName?.toString()?.takeIf { it.isNotBlank() } ?: "SIM ${sub.simSlotIndex + 1}"
                    found.add(
                        SimCardInfo(
                            slotIndex = sub.simSlotIndex + 1,
                            carrierName = carrier,
                            number = formatted
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "SIM SubscriptionManager access denied: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "SIM SubscriptionManager failed: ${e.message}")
        }

        if (found.isEmpty()) {
            try {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                @Suppress("MissingPermission", "DEPRECATION")
                val line1 = tm?.line1Number?.trim().orEmpty()
                val digits = line1.filter { it.isDigit() }
                if (digits.length >= 6 && seenDigits.add(digits.takeLast(10))) {
                    found.add(
                        SimCardInfo(
                            slotIndex = 1,
                            carrierName = tm?.networkOperatorName?.takeIf { it.isNotBlank() } ?: "SIM 1",
                            number = PhoneUtils.toE164(line1) ?: line1
                        )
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "TelephonyManager line1Number unavailable: ${e.message}")
            }
        }
        return found
    }

    /**
     * Strips formatting spaces/hyphens/parentheses while preserving +, *, #, commas, semicolons, and digits.
     */
    fun sanitizeDialNumber(raw: String): String =
        raw.trim().filter { it.isDigit() || it == '+' || it == '*' || it == '#' || it == ',' || it == ';' }

    /**
     * Initiates a direct cellular call directly from NillBook using Intent.ACTION_CALL
     * (and TelecomManager.placeCall fallback) without sending the user to Google Dialer first.
     * Falls back to Intent.ACTION_DIAL if CALL_PHONE permission was denied or direct call cannot resolve.
     */
    fun makeDirectCall(
        context: Context,
        phone: String,
        simSlot: String = "SIM 1",
        allowDialerFallback: Boolean = true
    ): Boolean {
        if (phone.contains("•")) {
            Toast.makeText(context, "Phone number is hidden by privacy settings", Toast.LENGTH_SHORT).show()
            return false
        }
        val cleaned = sanitizeDialNumber(phone)
        if (cleaned.isBlank()) {
            Toast.makeText(context, "Enter a valid phone number to call", Toast.LENGTH_SHORT).show()
            return false
        }

        val telUri = Uri.fromParts("tel", cleaned, null)

        if (!hasCallPermission(context)) {
            if (allowDialerFallback) {
                return openFallbackDialer(context, telUri)
            }
            Toast.makeText(context, "Phone permission required to place direct calls", Toast.LENGTH_SHORT).show()
            return false
        }

        val slotIndex = if (simSlot.contains("2")) 1 else 0
        val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
        val accounts = try {
            telecom?.callCapablePhoneAccounts
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
        val selectedAccount = if (!accounts.isNullOrEmpty() && accounts.size > 1) {
            accounts[slotIndex.coerceIn(0, accounts.lastIndex)]
        } else {
            accounts?.firstOrNull()
        }

        // When NillBook is Default Phone App, placeCall stays directly in NillBookInCallService UI
        if (com.example.telecom.CellularCallManager.isDefaultDialer(context) && telecom != null) {
            try {
                val extras = Bundle().apply {
                    if (selectedAccount != null) {
                        putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, selectedAccount)
                    }
                }
                @Suppress("MissingPermission")
                telecom.placeCall(telUri, extras)
                return true
            } catch (e: Exception) {
                Log.w(TAG, "Default dialer TelecomManager.placeCall failed, trying ACTION_CALL: ${e.message}")
            }
        }

        val callIntent = Intent(Intent.ACTION_CALL, telUri).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            if (simSlot.contains("2")) {
                putExtra("com.android.phone.extra.slot", slotIndex)
                putExtra("slot", slotIndex)
                putExtra("simSlot", slotIndex)
            }
            if (selectedAccount != null && accounts != null && accounts.size > 1) {
                putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, selectedAccount)
            }
        }

        try {
            context.startActivity(callIntent)
            return true
        } catch (e: SecurityException) {
            Log.w(TAG, "Direct ACTION_CALL denied at runtime: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Direct ACTION_CALL activity launch failed: ${e.message}", e)
        }

        // Fallback 1: TelecomManager.placeCall directly via Telecom service
        try {
            if (telecom != null) {
                @Suppress("MissingPermission")
                telecom.placeCall(telUri, Bundle())
                return true
            }
        } catch (e: Exception) {
            Log.w(TAG, "TelecomManager.placeCall failed: ${e.message}")
        }

        // Fallback 2: Standard system dialer if direct call is unavailable on this device
        return if (allowDialerFallback && openFallbackDialer(context, telUri)) {
            true
        } else {
            Toast.makeText(context, "No phone app available on this device to place cellular calls", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun openFallbackDialer(context: Context, telUri: Uri): Boolean {
        return try {
            val dialIntent = Intent(Intent.ACTION_DIAL, telUri).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(dialIntent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Fallback dialer failed: ${e.message}", e)
            Toast.makeText(context, "Unable to open phone dialer on this device", Toast.LENGTH_LONG).show()
            false
        }
    }

    fun registerSmsDeliveryReceiver(context: Context) {
        if (smsStatusReceiverRegistered) return
        val appCtx = context.applicationContext
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val phone = intent.getStringExtra(EXTRA_PHONE) ?: return
                val msgId = intent.getStringExtra(EXTRA_MSG_ID) ?: return

                when (action) {
                    ACTION_SMS_SENT -> {
                        val status = if (resultCode == Activity.RESULT_OK) {
                            MessageDeliveryStatus.SENT
                        } else {
                            MessageDeliveryStatus.FAILED
                        }
                        NillBookRepository.updateMessageStatus(phone, msgId, status)
                    }
                    ACTION_SMS_DELIVERED -> {
                        val status = if (resultCode == Activity.RESULT_OK) {
                            MessageDeliveryStatus.DELIVERED
                        } else {
                            MessageDeliveryStatus.SENT
                        }
                        NillBookRepository.updateMessageStatus(phone, msgId, status)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_SMS_SENT)
            addAction(ACTION_SMS_DELIVERED)
        }
        ContextCompat.registerReceiver(appCtx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        smsStatusReceiverRegistered = true
    }

    /**
     * Dispatches a real carrier SMS via Android SmsManager with SENT & DELIVERED tracking intents.
     */
    fun sendCarrierSms(
        context: Context,
        phone: String,
        messageId: String,
        body: String
    ): Boolean {
        if (!hasSendSmsPermission(context)) return false
        val cleanedPhone = phone.trim()
        if (cleanedPhone.isBlank() || body.isBlank()) return false

        registerSmsDeliveryReceiver(context)

        return try {
            val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java) ?: @Suppress("DEPRECATION") SmsManager.getDefault()
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }

            val reqCode = messageId.hashCode()
            val sentIntent = PendingIntent.getBroadcast(
                context,
                reqCode,
                Intent(ACTION_SMS_SENT).apply {
                    setPackage(context.packageName)
                    putExtra(EXTRA_PHONE, cleanedPhone)
                    putExtra(EXTRA_MSG_ID, messageId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val deliveredIntent = PendingIntent.getBroadcast(
                context,
                reqCode + 1,
                Intent(ACTION_SMS_DELIVERED).apply {
                    setPackage(context.packageName)
                    putExtra(EXTRA_PHONE, cleanedPhone)
                    putExtra(EXTRA_MSG_ID, messageId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val parts = smsManager.divideMessage(body)
            if (parts.size > 1) {
                val sentIntents = ArrayList<PendingIntent>(parts.size).apply { repeat(parts.size) { add(sentIntent) } }
                val deliveredIntents = ArrayList<PendingIntent>(parts.size).apply { repeat(parts.size) { add(deliveredIntent) } }
                smsManager.sendMultipartTextMessage(cleanedPhone, null, parts, sentIntents, deliveredIntents)
            } else {
                smsManager.sendTextMessage(cleanedPhone, null, body, sentIntent, deliveredIntent)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Real SMS dispatch failed: ${e.message}", e)
            NillBookRepository.updateMessageStatus(cleanedPhone, messageId, MessageDeliveryStatus.FAILED)
            false
        }
    }

    /**
     * Reads recent call logs directly from Android CallLog.Calls provider when READ_CALL_LOG is granted.
     */
    fun readDeviceCallLogs(context: Context, limit: Int = 50): List<CallLogEntry> {
        if (!hasReadCallLogPermission(context)) return emptyList()

        val logs = mutableListOf<CallLogEntry>()
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )
        try {
            val cursor = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )
            cursor?.use {
                val idIdx = it.getColumnIndex(CallLog.Calls._ID)
                val nameIdx = it.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val numIdx = it.getColumnIndex(CallLog.Calls.NUMBER)
                val typeIdx = it.getColumnIndex(CallLog.Calls.TYPE)
                val dateIdx = it.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = it.getColumnIndex(CallLog.Calls.DURATION)

                var count = 0
                while (it.moveToNext() && count < limit) {
                    val number = if (numIdx != -1) it.getString(numIdx).orEmpty() else ""
                    if (number.isBlank()) continue
                    val cachedName = if (nameIdx != -1) it.getString(nameIdx) else null
                    val rawId = if (idIdx != -1) it.getString(idIdx) else UUID.randomUUID().toString()
                    val rawType = if (typeIdx != -1) it.getInt(typeIdx) else CallLog.Calls.OUTGOING_TYPE
                    val dateMs = if (dateIdx != -1) it.getLong(dateIdx) else System.currentTimeMillis()
                    val durationSec = if (durIdx != -1) it.getLong(durIdx) else 0L

                    val callType = when (rawType) {
                        CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
                        CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE -> CallType.MISSED
                        else -> CallType.OUTGOING
                    }
                    val formattedTime = DateUtils.getRelativeTimeSpanString(
                        dateMs,
                        System.currentTimeMillis(),
                        DateUtils.MINUTE_IN_MILLIS
                    ).toString()
                    val formattedDuration = if (durationSec > 0) "${durationSec / 60}m ${durationSec % 60}s" else ""

                    logs.add(
                        CallLogEntry(
                            id = "sys_call_$rawId",
                            name = cachedName?.takeIf { n -> n.isNotBlank() } ?: number,
                            phone = number,
                            type = callType,
                            timestamp = formattedTime,
                            duration = formattedDuration,
                            mode = CallMode.SIM_CARRIER,
                            simSlot = "SIM 1"
                        )
                    )
                    count++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed reading system CallLog: ${e.message}")
        }
        return logs
    }

    /**
     * Reads recent SMS threads from Android Telephony.Sms provider when READ_SMS is granted.
     */
    fun readDeviceSmsMessages(context: Context, limit: Int = 60): List<Pair<String, ChatMessage>> {
        if (!hasReadSmsPermission(context)) return emptyList()

        val result = mutableListOf<Pair<String, ChatMessage>>()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE
        )
        try {
            val cursor = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )
            cursor?.use {
                val idIdx = it.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = it.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = it.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = it.getColumnIndex(Telephony.Sms.DATE)
                val typeIdx = it.getColumnIndex(Telephony.Sms.TYPE)

                var count = 0
                while (it.moveToNext() && count < limit) {
                    val address = if (addrIdx != -1) it.getString(addrIdx).orEmpty().trim() else ""
                    val body = if (bodyIdx != -1) it.getString(bodyIdx).orEmpty() else ""
                    if (address.isBlank() || body.isBlank()) continue
                    val rawId = if (idIdx != -1) it.getString(idIdx) else UUID.randomUUID().toString()
                    val dateMs = if (dateIdx != -1) it.getLong(dateIdx) else System.currentTimeMillis()
                    val msgType = if (typeIdx != -1) it.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX
                    val isFromMe = msgType != Telephony.Sms.MESSAGE_TYPE_INBOX
                    val formattedTime = DateUtils.getRelativeTimeSpanString(
                        dateMs,
                        System.currentTimeMillis(),
                        DateUtils.MINUTE_IN_MILLIS
                    ).toString()

                    result.add(
                        address to ChatMessage(
                            id = "sys_sms_$rawId",
                            text = body,
                            timestamp = formattedTime,
                            isFromMe = isFromMe,
                            channel = MessageChannel.SMS,
                            status = if (isFromMe) MessageDeliveryStatus.SENT else MessageDeliveryStatus.READ,
                            isEncrypted = false,
                            encryptionAlgorithm = "None (Carrier SIM)"
                        )
                    )
                    count++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed reading system SMS: ${e.message}")
        }
        return result.reversed()
    }
}
