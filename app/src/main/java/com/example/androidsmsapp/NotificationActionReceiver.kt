package com.example.androidsmsapp

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult: PendingResult? = goAsync()
        val appContext = context.applicationContext
        val handler = CoroutineExceptionHandler { _, _ -> }
        CoroutineScope(SupervisorJob() + Dispatchers.IO + handler).launch {
            try {
                withTimeoutOrNull(8_500L) {
                    handleAction(appContext, intent)
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val ACTION_MARK_READ = "com.example.androidsmsapp.ACTION_MARK_READ"
        const val ACTION_DIRECT_REPLY = "com.example.androidsmsapp.ACTION_DIRECT_REPLY"
        const val ACTION_COPY_OTP = "com.example.androidsmsapp.ACTION_COPY_OTP"

        internal suspend fun handleAction(context: Context, intent: Intent) {
            val threadId = intent.getLongExtra(NotificationHelper.EXTRA_THREAD_ID, -1L)
            if (threadId == -1L) return

            when (intent.action) {
                ACTION_MARK_READ -> {
                    SmsRepository.markThreadAsRead(context, threadId)
                    NotificationHelper.cancelThreadNotification(context, threadId)
                }
                ACTION_COPY_OTP -> {
                    val otpCode = intent.getStringExtra(NotificationHelper.EXTRA_OTP_CODE).orEmpty()
                    if (otpCode.isNotEmpty()) {
                        copyOtpToClipboard(context, otpCode)
                    }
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

        private fun copyOtpToClipboard(context: Context, otpCode: String) {
            val copyAction = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("OTP", otpCode))
                Unit
            }
            if (Looper.myLooper() != null) {
                copyAction()
            } else {
                // On real background threads, synchronize before goAsync().finish() returns.
                val latch = CountDownLatch(1)
                Handler(Looper.getMainLooper()).post {
                    try {
                        copyAction()
                    } finally {
                        latch.countDown()
                    }
                }
                latch.await(1_000L, TimeUnit.MILLISECONDS)
            }
        }
    }
}
