package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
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
            composeRule.onNodeWithText("Welcome to SiftMS").assertIsDisplayed()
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
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("See you soon").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("See you soon").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Back").assertIsDisplayed()

            // Navigate back to ConversationListScreen
            composeRule.onNodeWithContentDescription("Back").performClick()
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Messages").fetchSemanticsNodes().isNotEmpty()
            }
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
            composeRule.onNodeWithText("Unread from notification").assertIsDisplayed()
            org.junit.Assert.assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }
    }

    @Test
    fun preservesScrollPositionAcrossNavigationAndWhenClickedConversationIsDeleted() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)

        // Seed 25 threads (newest is thread 25 at top, oldest is thread 1 at bottom)
        for (i in 1..25) {
            val suffix = i.toString().padStart(2, '0')
            smsProvider.seedMessage(
                "+155500000$suffix",
                "Thread body $i",
                date = i * 1000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = i.toLong()
            )
        }

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Thread body 25").fetchSemanticsNodes().isNotEmpty()
            }

            // Scroll near the bottom (thread 3), open it, and come back
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Thread body 3"))
            composeRule.onNodeWithText("Thread body 3").performClick()

            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Thread body 3").fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNodeWithContentDescription("Back").performClick()

            // Verify scroll position stayed near thread 3 rather than resetting to thread 25 at top
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Thread body 3").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Thread body 3").assertIsDisplayed()

            // Edge case: click thread 3, delete its only message inside ChatScreen, then go Back
            composeRule.onNodeWithText("Thread body 3").performClick()
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Thread body 3").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Thread body 3").performTouchInput { longClick() }
            composeRule.onNodeWithText("Delete").performClick()

            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("No messages yet.\nSay hello to +15550000003!")
                    .fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNodeWithContentDescription("Back").performClick()

            // Should stay near the bottom (Thread body 4 / Thread body 2 visible) without crashing or jumping to top
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Thread body 4").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Thread body 4").assertIsDisplayed()
            composeRule.onNodeWithText("Thread body 25").assertDoesNotExist()
        }
    }

    @Test
    fun externalPhoneAppSendToIntent_opensContactChatDirectly() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)
        contactsProvider.addContact("1", "Alice", "+15551112222")
        smsProvider.seedMessage(
            "+15551112222",
            "Previous chat message",
            date = 5000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 77L
        )

        val phoneIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:%2B1%20555-111-2222"))

        ActivityScenario.launch<MainActivity>(phoneIntent).use {
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Previous chat message").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Alice").assertIsDisplayed()
            composeRule.onNodeWithText("Previous chat message").assertIsDisplayed()
        }
    }

    @Test
    fun externalActionViewSmsIntent_opensChatAndPrefillsBody() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)
        contactsProvider.addContact("2", "Bob", "+15553334444")

        val externalIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("sms:+15553334444?body=On%20my%20way")
        )

        ActivityScenario.launch<MainActivity>(externalIntent).use {
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText("Bob").fetchSemanticsNodes().isNotEmpty() &&
                    composeRule.onAllNodesWithText("On my way").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Bob").assertIsDisplayed()
            composeRule.onNodeWithText("On my way").assertIsDisplayed()
        }
    }
}
