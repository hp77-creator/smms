package com.example.androidsmsapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult: PendingResult? = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                handleAction(appContext, intent)
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_READ = "com.example.androidsmsapp.ACTION_MARK_READ"
        const val ACTION_DIRECT_REPLY = "com.example.androidsmsapp.ACTION_DIRECT_REPLY"

        internal suspend fun handleAction(context: Context, intent: Intent) {
            val threadId = intent.getLongExtra(NotificationHelper.EXTRA_THREAD_ID, -1L)
            if (threadId == -1L) return

            when (intent.action) {
                ACTION_MARK_READ -> {
                    SmsRepository.markThreadAsRead(context, threadId)
                    NotificationHelper.cancelThreadNotification(context, threadId)
                }
                ACTION_DIRECT_REPLY -> {
                    val address = intent.getStringExtra(NotificationHelper.EXTRA_ADDRESS) ?: return
                    val replyText = RemoteInput.getResultsFromIntent(intent)
                        ?.getCharSequence(NotificationHelper.KEY_TEXT_REPLY)
                        ?.toString()
                        ?.trim()
                        .orEmpty()
                    if (replyText.isNotEmpty()) {
                        SmsRepository.sendSms(context, address, replyText)
                        SmsRepository.markThreadAsRead(context, threadId)
                        NotificationHelper.cancelThreadNotification(context, threadId)
                    }
                }
            }
        }
    }
}
