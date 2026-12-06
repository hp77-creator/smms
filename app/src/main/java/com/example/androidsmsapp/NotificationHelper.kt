package com.example.androidsmsapp

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat

object NotificationHelper {

    const val CHANNEL_ID = "incoming_sms"
    const val EXTRA_THREAD_ID = "extra_thread_id"
    const val EXTRA_ADDRESS = "extra_address"
    const val EXTRA_OTP_CODE = "extra_otp_code"
    const val KEY_TEXT_REPLY = "key_text_reply"

    fun notificationIdForThread(threadId: Long): Int = threadId.hashCode()

    private fun requestCodeFor(threadId: Long, actionOffset: Int): Int =
        threadId.hashCode() * 4 + actionOffset

    fun ensureNotificationChannel(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        val existing = notificationManager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Incoming Messages",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts for new incoming SMS messages"
            enableVibration(true)
        }
        notificationManager.createNotificationChannel(channel)
    }

    fun canPostNotifications(context: Context): Boolean {
        val hasRuntimePermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return hasRuntimePermission && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    @SuppressLint("MissingPermission")
    fun showIncomingSmsNotification(
        context: Context,
        threadId: Long,
        address: String,
        senderName: String,
        messageBody: String,
        timestamp: Long,
        recentUnreadMessages: List<ChatMessage> = emptyList(),
        otpCode: String? = null
    ) {
        ensureNotificationChannel(context)
        if (!canPostNotifications(context)) return

        val mePerson = Person.Builder().setName("Me").build()
        val senderPerson = Person.Builder()
            .setName(senderName)
            .setKey(address)
            .build()

        val messagingStyle = NotificationCompat.MessagingStyle(mePerson)
        if (recentUnreadMessages.isNotEmpty()) {
            for (msg in recentUnreadMessages) {
                messagingStyle.addMessage(msg.body, msg.timestamp, senderPerson)
            }
        } else {
            messagingStyle.addMessage(messageBody, timestamp, senderPerson)
        }

        val notificationId = notificationIdForThread(threadId)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_THREAD_ID, threadId)
            putExtra(EXTRA_ADDRESS, address)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            requestCodeFor(threadId, 0),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val replyRemoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("Reply")
            .build()
        val replyIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_DIRECT_REPLY
            putExtra(EXTRA_THREAD_ID, threadId)
            putExtra(EXTRA_ADDRESS, address)
        }
        val replyPendingIntentFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeFor(threadId, 1),
            replyIntent,
            replyPendingIntentFlags
        )
        val replyAction = NotificationCompat.Action.Builder(
            R.drawable.ic_sms_notification,
            "Reply",
            replyPendingIntent
        )
            .addRemoteInput(replyRemoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val markReadIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_READ
            putExtra(EXTRA_THREAD_ID, threadId)
        }
        val markReadPendingIntent = PendingIntent.getBroadcast(
            context,
            requestCodeFor(threadId, 2),
            markReadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val markReadAction = NotificationCompat.Action.Builder(
            R.drawable.ic_sms_notification,
            "Mark as read",
            markReadPendingIntent
        ).build()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sms_notification)
            .setStyle(messagingStyle)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(replyAction)
            .addAction(markReadAction)
            .apply {
                if (!otpCode.isNullOrBlank()) {
                    val copyOtpIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                        action = NotificationActionReceiver.ACTION_COPY_OTP
                        putExtra(EXTRA_THREAD_ID, threadId)
                        putExtra(EXTRA_OTP_CODE, otpCode)
                    }
                    val copyOtpPendingIntent = PendingIntent.getBroadcast(
                        context,
                        requestCodeFor(threadId, 3),
                        copyOtpIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val copyOtpAction = NotificationCompat.Action.Builder(
                        R.drawable.ic_sms_notification,
                        "Copy $otpCode",
                        copyOtpPendingIntent
                    ).build()
                    addAction(copyOtpAction)
                }
            }
            .build()

        NotificationManagerCompat.from(context).notify(notificationId, notification)
    }

    fun cancelThreadNotification(context: Context, threadId: Long) {
        NotificationManagerCompat.from(context).cancel(notificationIdForThread(threadId))
    }
}
