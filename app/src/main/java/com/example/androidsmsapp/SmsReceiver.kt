package com.example.androidsmsapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        // Concatenate multi-part SMS PDUs per originating address into one message
        val groupedBodies = LinkedHashMap<String, StringBuilder>()
        for (message in messages) {
            val address = message.displayOriginatingAddress
                ?: message.originatingAddress
                ?: "Unknown"
            groupedBodies.getOrPut(address) { StringBuilder() }
                .append(message.messageBody.orEmpty())
        }
        val messagesBySender = groupedBodies.mapValues { it.value.toString() }
        val pduTimestamp = messages.maxOfOrNull { it.timestampMillis }?.takeIf { it > 0L }
            ?: System.currentTimeMillis()

        val pendingResult: PendingResult? = goAsync()
        val appContext = context.applicationContext
        val handler = CoroutineExceptionHandler { _, throwable ->
            Log.e("SmsReceiver", "Error handling incoming SMS", throwable)
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO + handler).launch {
            try {
                withTimeoutOrNull(8_500L) {
                    processIncomingSms(appContext, messagesBySender, pduTimestamp)
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        internal suspend fun processIncomingSms(
            context: Context,
            messagesBySender: Map<String, String>,
            timestamp: Long
        ) {
            for ((address, body) in messagesBySender) {
                Log.d("SmsReceiver", "Received SMS from: $address")
                val safeAddress = address.ifBlank { "Unknown" }
                val threadId = SmsRepository.getOrCreateThreadId(context, safeAddress)
                val isViewingThread = threadId != -1L && ActiveChatTracker.activeThreadId.value == threadId
                val inserted = SmsRepository.insertIncomingSms(
                    context = context,
                    address = safeAddress,
                    body = body,
                    timestamp = timestamp,
                    read = if (isViewingThread) 1 else 0
                )

                if (inserted.messageId != null && SmsIndexRepository.isInitialSyncDone(context)) {
                    SmsIndexRepository.indexMessage(
                        context = context,
                        id = inserted.messageId,
                        threadId = inserted.threadId,
                        sender = safeAddress,
                        body = body,
                        timestamp = timestamp,
                        isIncoming = true
                    )
                }

                val isMuted = SmsIndexRepository.isSenderMuted(context, safeAddress)
                if (!isViewingThread && !isMuted) {
                    val senderName = getContactName(context, safeAddress)
                    val unreadMessages = if (threadId != -1L) {
                        SmsRepository.getUnreadInboxMessages(context, threadId)
                    } else {
                        emptyList()
                    }
                    val otpCode = SmsParser.extractOtpCode(body)
                    NotificationHelper.showIncomingSmsNotification(
                        context = context,
                        threadId = threadId,
                        address = safeAddress,
                        senderName = senderName,
                        messageBody = body,
                        timestamp = timestamp,
                        recentUnreadMessages = unreadMessages,
                        otpCode = otpCode
                    )
                }
            }
        }
    }
}
