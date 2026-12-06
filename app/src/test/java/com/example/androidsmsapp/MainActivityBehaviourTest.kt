package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MainActivityBehaviourTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var smsProvider: FakeSmsProvider
    private lateinit var contactsProvider: FakeContactsProvider

    @Before
    fun setUp() {
        invalidateContactCache()
        app = ApplicationProvider.getApplicationContext()
        SmsRepository.clearSnapshot(app)
        smsProvider = FakeSmsProvider()
        contactsProvider = FakeContactsProvider()
        ShadowContentResolver.registerProviderInternal("sms", smsProvider)
        ShadowContentResolver.registerProviderInternal("mms-sms", smsProvider)
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contactsProvider)
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS
        )
        ActiveChatTracker.setActiveThread(null)
    }

    @Test
    fun showsDefaultAppPrompt_whenAppDoesNotHoldSmsRole() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        // Robolectric starts with no held roles by default
        assert(!roleManager.isRoleHeld(RoleManager.ROLE_SMS))

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithText("Welcome to your ad-free SMS app!").assertIsDisplayed()
            composeRule.onNodeWithText("Set as Default").assertIsDisplayed()
            composeRule.onNodeWithText("Messages").assertDoesNotExist()
        }
    }

    @Test
    fun navigatesFromConversationListToChatScreenAndBack_whenDefaultSmsApp() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)
        contactsProvider.addContact("1", "Alice", "+15551112222")
        smsProvider.seedMessage("+15551112222", "See you soon", date = 2000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.onNodeWithText("Messages").assertIsDisplayed()
            composeRule.onNodeWithText("Alice").assertIsDisplayed()
            composeRule.onNodeWithText("See you soon").assertIsDisplayed()

            // Navigate into ChatScreen
            composeRule.onNodeWithText("Alice").performClick()
            composeRule.onNodeWithText("Alice: See you soon").assertIsDisplayed()
            composeRule.onNodeWithText("Back").assertIsDisplayed()

            // Navigate back to ConversationListScreen
            composeRule.onNodeWithText("Back").performClick()
            composeRule.onNodeWithText("Messages").assertIsDisplayed()
        }
    }

    @Test
    fun deepLinksDirectlyToChatMarksReadAndCancelsNotification() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)
        contactsProvider.addContact("1", "Alice", "+15551112222")
        val seeded = smsProvider.seedMessage(
            "+15551112222",
            "Unread from notification",
            date = 4000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            read = 0,
            threadId = 42L
        )
        NotificationHelper.showIncomingSmsNotification(
            context = app,
            threadId = seeded.threadId,
            address = "+15551112222",
            senderName = "Alice",
            messageBody = "Unread from notification",
            timestamp = 4000L
        )
        val notificationManager = app.getSystemService(NotificationManager::class.java)
        assert(shadowOf(notificationManager).allNotifications.isNotEmpty())

        val launchIntent = Intent(app, MainActivity::class.java).apply {
            putExtra(NotificationHelper.EXTRA_THREAD_ID, seeded.threadId)
            putExtra(NotificationHelper.EXTRA_ADDRESS, "+15551112222")
        }

        ActivityScenario.launch<MainActivity>(launchIntent).use {
            composeRule.waitUntil(timeoutMillis = 3000) {
                smsProvider.allMessages().first().read == 1
            }
            composeRule.onNodeWithText("Alice: Unread from notification").assertIsDisplayed()
            assert(shadowOf(notificationManager).allNotifications.isEmpty())
        }
    }
}
