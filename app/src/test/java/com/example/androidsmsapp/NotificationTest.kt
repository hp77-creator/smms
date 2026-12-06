package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NotificationTest {

    private lateinit var app: Application
    private lateinit var smsProvider: FakeSmsProvider
    private lateinit var contactsProvider: FakeContactsProvider
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        invalidateContactCache()
        ActiveChatTracker.setActiveThread(null)
        app = ApplicationProvider.getApplicationContext()
        smsProvider = FakeSmsProvider()
        contactsProvider = FakeContactsProvider()
        ShadowContentResolver.registerProviderInternal("sms", smsProvider)
        ShadowContentResolver.registerProviderInternal("mms-sms", smsProvider)
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contactsProvider)
        notificationManager = app.getSystemService(NotificationManager::class.java)
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS
        )
    }

    @After
    fun tearDown() {
        ActiveChatTracker.setActiveThread(null)
    }

    @Test
    fun ensureNotificationChannel_createsHighImportanceSmsChannel() {
        NotificationHelper.ensureNotificationChannel(app)

        val channel = notificationManager.getNotificationChannel(NotificationHelper.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
    }

    @Test
    fun processIncomingSms_postsMessagingStyleNotificationWithActions() = runTest {
        contactsProvider.addContact("1", "Alice", "+15551112222")

        SmsReceiver.processIncomingSms(
            context = app,
            messagesBySender = mapOf("+15551112222" to "Hey, are you free?"),
            timestamp = 5000L
        )

        val notifications = shadowOf(notificationManager).allNotifications
        assertEquals(1, notifications.size)

        val notification = notifications[0]
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        assertNotNull(style)
        assertEquals(1, style!!.messages.size)
        assertEquals("Hey, are you free?", style.messages[0].text.toString())
        assertEquals("Alice", style.messages[0].person?.name?.toString())
        assertEquals(2, notification.actions.size)
        assertEquals("Reply", notification.actions[0].title.toString())
        assertEquals("Mark as read", notification.actions[1].title.toString())
    }

    @Test
    fun processIncomingSms_suppressesNotificationWhenThreadCurrentlyOpen() = runTest {
        val existing = smsProvider.seedMessage(
            "+15551112222",
            "Earlier message",
            date = 1000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 10L
        )
        ActiveChatTracker.setActiveThread(existing.threadId)

        SmsReceiver.processIncomingSms(
            context = app,
            messagesBySender = mapOf("+15551112222" to "Live message"),
            timestamp = 2000L
        )

        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        val stored = smsProvider.allMessages().last()
        assertEquals("Live message", stored.body)
        assertEquals(1, stored.read)
    }

    @Test
    fun processIncomingSms_skipsNotificationSafelyWhenPermissionDenied() = runTest {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        SmsReceiver.processIncomingSms(
            context = app,
            messagesBySender = mapOf("+15551112222" to "Still stored"),
            timestamp = 3000L
        )

        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        assertEquals(1, smsProvider.allMessages().size)
        assertEquals(0, smsProvider.allMessages()[0].read)
    }

    @Test
    fun notificationActionReceiver_markAsReadUpdatesDbAndCancelsNotification() = runTest {
        val seeded = smsProvider.seedMessage(
            "+15551112222",
            "Unread msg",
            date = 1000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            read = 0,
            threadId = 10L
        )
        NotificationHelper.showIncomingSmsNotification(
            context = app,
            threadId = seeded.threadId,
            address = "+15551112222",
            senderName = "+15551112222",
            messageBody = "Unread msg",
            timestamp = 1000L
        )
        assertEquals(1, shadowOf(notificationManager).allNotifications.size)

        val intent = Intent(NotificationActionReceiver.ACTION_MARK_READ).apply {
            putExtra(NotificationHelper.EXTRA_THREAD_ID, seeded.threadId)
        }
        NotificationActionReceiver.handleAction(app, intent)

        assertEquals(1, smsProvider.allMessages()[0].read)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun notificationActionReceiver_directReplySendsSmsMarksReadAndCancelsNotification() = runTest {
        val seeded = smsProvider.seedMessage(
            "+15551112222",
            "Question?",
            date = 1000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            read = 0,
            threadId = 10L
        )
        NotificationHelper.showIncomingSmsNotification(
            context = app,
            threadId = seeded.threadId,
            address = "+15551112222",
            senderName = "+15551112222",
            messageBody = "Question?",
            timestamp = 1000L
        )

        val replyIntent = Intent(NotificationActionReceiver.ACTION_DIRECT_REPLY).apply {
            putExtra(NotificationHelper.EXTRA_THREAD_ID, seeded.threadId)
            putExtra(NotificationHelper.EXTRA_ADDRESS, "+15551112222")
        }
        val remoteInput = RemoteInput.Builder(NotificationHelper.KEY_TEXT_REPLY).build()
        val results = Bundle().apply {
            putCharSequence(NotificationHelper.KEY_TEXT_REPLY, "On my way!")
        }
        RemoteInput.addResultsToIntent(arrayOf(remoteInput), replyIntent, results)

        NotificationActionReceiver.handleAction(app, replyIntent)

        val smsManager = app.getSystemService(SmsManager::class.java)
        val sentParams = shadowOf(smsManager).lastSentTextMessageParams
        assertEquals("+15551112222", sentParams.destinationAddress)
        assertEquals("On my way!", sentParams.text)

        val messages = smsProvider.allMessages()
        assertEquals(2, messages.size)
        assertEquals(1, messages[0].read)
        assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, messages[1].type)
        assertEquals("On my way!", messages[1].body)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun processIncomingOtpSms_addsCopyOtpActionAndReceiverCopiesCodeToClipboard() = runTest {
        SmsReceiver.processIncomingSms(
            context = app,
            messagesBySender = mapOf("AD-HDFCBK-T" to "482910 is your OTP for login. Do not share."),
            timestamp = 6000L
        )

        val notifications = shadowOf(notificationManager).allNotifications
        assertEquals(1, notifications.size)
        val notification = notifications[0]
        assertEquals(3, notification.actions.size)
        assertEquals("Copy 482910", notification.actions[2].title.toString())

        val copyIntent = Intent(NotificationActionReceiver.ACTION_COPY_OTP).apply {
            putExtra(NotificationHelper.EXTRA_THREAD_ID, smsProvider.allMessages().single().threadId)
            putExtra(NotificationHelper.EXTRA_OTP_CODE, "482910")
        }
        NotificationActionReceiver.handleAction(app, copyIntent)

        val clipboard = app.getSystemService(ClipboardManager::class.java)
        assertEquals("482910", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(1, smsProvider.allMessages().single().read)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun multipleThreadNotifications_useDistinctNotificationIdsAndPreserveActionExtras() {
        NotificationHelper.showIncomingSmsNotification(
            context = app,
            threadId = 101L,
            address = "+15551110001",
            senderName = "Alice",
            messageBody = "111222 is your OTP",
            timestamp = 1000L,
            otpCode = "111222"
        )
        NotificationHelper.showIncomingSmsNotification(
            context = app,
            threadId = 202L,
            address = "+15551110002",
            senderName = "Bob",
            messageBody = "333444 is your OTP",
            timestamp = 2000L,
            otpCode = "333444"
        )

        val notifications = shadowOf(notificationManager).allNotifications
        assertEquals(2, notifications.size)
        val threadIdsSeen = notifications.map { n ->
            assertEquals(3, n.actions.size)
            val actionIntents = n.actions.map { shadowOf(it.actionIntent).savedIntent }
            assertEquals(
                listOf(
                    NotificationActionReceiver.ACTION_DIRECT_REPLY,
                    NotificationActionReceiver.ACTION_MARK_READ,
                    NotificationActionReceiver.ACTION_COPY_OTP
                ),
                actionIntents.map { it.action }
            )
            actionIntents[0].getLongExtra(NotificationHelper.EXTRA_THREAD_ID, -1L)
        }.toSet()
        assertEquals(setOf(101L, 202L), threadIdsSeen)
    }
}
