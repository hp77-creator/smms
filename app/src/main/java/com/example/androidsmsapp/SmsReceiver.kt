package com.example.androidsmsapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
        val timestamp = System.currentTimeMillis()

        val pendingResult: PendingResult? = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                processIncomingSms(appContext, messagesBySender, timestamp)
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
                val threadId = SmsRepository.getOrCreateThreadId(context, address)
                val isViewingThread = ActiveChatTracker.activeThreadId.value == threadId
                val inserted = SmsRepository.insertIncomingSms(
                    context = context,
                    address = address,
                    body = body,
                    timestamp = timestamp,
                    read = if (isViewingThread) 1 else 0
                )

                if (inserted.messageId != null && SmsIndexRepository.isInitialSyncDone(context)) {
                    SmsIndexRepository.indexMessage(
                        context = context,
                        id = inserted.messageId,
                        threadId = inserted.threadId,
                        sender = address,
                        body = body,
                        timestamp = timestamp,
                        isIncoming = true
                    )
                }

                val isMuted = SmsIndexRepository.isSenderMuted(context, address)
                if (!isViewingThread && !isMuted) {
                    val senderName = getContactName(context, address)
                    val unreadMessages = SmsRepository.getUnreadInboxMessages(context, threadId)
                    val otpCode = SmsParser.extractOtpCode(address, body)
                    NotificationHelper.showIncomingSmsNotification(
                        context = context,
                        threadId = threadId,
                        address = address,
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
