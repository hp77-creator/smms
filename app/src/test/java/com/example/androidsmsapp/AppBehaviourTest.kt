package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.content.ClipboardManager
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AppBehaviourTest {

    @get:Rule
    val composeRule = createComposeRule()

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

    private fun waitUntilWithMainLooper(
        timeoutMs: Long = 5000,
        onTimeout: () -> String = { "" },
        condition: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            if (condition()) return
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertTrue("Condition not satisfied within ${timeoutMs}ms: ${onTimeout()}", condition())
    }

    @Test
    fun conversationList_displaysSeededThreadsAndRefreshesOnNewSms() {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        smsProvider.seedMessage("+15551112222", "First hello", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)

        composeRule.setContent {
            ConversationListScreen(
                context = app,
                onChatSelected = { _, _ -> }
            )
        }

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Messages").assertIsDisplayed()
        composeRule.onNodeWithText("Alice").assertIsDisplayed()
        composeRule.onNodeWithText("First hello").assertIsDisplayed()

        // Simulate incoming SMS inserted into Telephony.Sms provider
        smsProvider.seedMessage("+15551112222", "Updated snippet", date = 5000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        app.contentResolver.notifyChange(Telephony.Sms.CONTENT_URI, null)

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Updated snippet", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Updated snippet", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun conversationList_newChatDialogOpensCancelsAndStartsChat() {
        var selectedThread: Long? = null
        var selectedAddress: String? = null

        composeRule.setContent {
            ConversationListScreen(
                context = app,
                onChatSelected = { tid, addr ->
                    selectedThread = tid
                    selectedAddress = addr
                }
            )
        }

        // Open New Chat dialog
        composeRule.onNodeWithContentDescription("New message").performClick()
        composeRule.onNodeWithText("New Chat").assertIsDisplayed()
        composeRule.onNodeWithText("Pick from Contacts").assertIsDisplayed()

        // Cancel closes dialog
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("New Chat").assertDoesNotExist()

        // Open again, enter phone number, click Chat
        composeRule.onNodeWithContentDescription("New message").performClick()
        composeRule.onNodeWithText("Phone number").performTextInput("+15559998888")
        composeRule.onNodeWithText("Chat").performClick()

        waitUntilWithMainLooper { selectedAddress != null }

        assertEquals("+15559998888", selectedAddress)
        assertTrue((selectedThread ?: -1L) > 0L)
    }

    @Test
    fun conversationList_longPressDeletesConversationOnConfirm() {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        smsProvider.seedMessage("+15551112222", "Delete me", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)

        composeRule.setContent {
            ConversationListScreen(
                context = app,
                onChatSelected = { _, _ -> }
            )
        }

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Alice").performTouchInput { longClick() }

        composeRule.onNodeWithText("Delete Conversation").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("Alice").assertIsDisplayed()

        composeRule.onNodeWithText("Alice").performTouchInput { longClick() }
        composeRule.onNodeWithText("Delete").performClick()

        waitUntilWithMainLooper { smsProvider.allMessages().isEmpty() }
        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Alice")
                .fetchSemanticsNodes()
                .none { it.layoutInfo.isPlaced }
        }

        composeRule.onNodeWithText("Alice").assertDoesNotExist()
        composeRule.onNodeWithText("No messages yet").assertIsDisplayed()
    }

    @Test
    fun chatScreen_displaysMessagesSendsNewMessageAndDeletesMessage() {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        smsProvider.seedMessage("+15551112222", "Hi there", date = 1700000000000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)

        var backPressed = false
        composeRule.setContent {
            ChatScreen(
                context = app,
                threadId = 10L,
                address = "+15551112222",
                onBack = { backPressed = true }
            )
        }

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Hi there").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Alice").assertIsDisplayed()
        composeRule.onNodeWithText("Hi there").assertIsDisplayed()

        // Blank text does not send
        composeRule.onNodeWithContentDescription("Send").performClick()
        assertEquals(1, smsProvider.allMessages().size)

        // Type and send a message
        composeRule.onNodeWithText("Type a message").performTextInput("Hello back!")
        composeRule.onNodeWithContentDescription("Send").performClick()

        waitUntilWithMainLooper {
            smsProvider.allMessages().size == 2 &&
                composeRule.onAllNodesWithText("Hello back!").fetchSemanticsNodes().isNotEmpty()
        }

        val smsManager = app.getSystemService(SmsManager::class.java)
        val sentParams = shadowOf(smsManager).lastSentTextMessageParams
        assertEquals("+15551112222", sentParams.destinationAddress)
        assertEquals("Hello back!", sentParams.text)

        val storedSent = smsProvider.allMessages().last()
        assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, storedSent.type)
        assertEquals(1, storedSent.read)
        assertEquals("Hello back!", storedSent.body)

        composeRule.onNodeWithText("Hello back!").assertIsDisplayed()

        // Long-press to delete sent message
        composeRule.onNodeWithText("Hello back!").performTouchInput { longClick() }
        composeRule.onNodeWithText("Delete Message").assertIsDisplayed()
        composeRule.onNodeWithText("Delete").performClick()

        waitUntilWithMainLooper { smsProvider.allMessages().size == 1 }
        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Hello back!")
                .fetchSemanticsNodes()
                .none { it.layoutInfo.isPlaced }
        }

        composeRule.onNodeWithText("Hello back!").assertIsNotDisplayed()
        composeRule.onNodeWithText("Hi there").assertIsDisplayed()

        // Back button triggers onBack
        composeRule.onNodeWithContentDescription("Back").performClick()
        assertTrue(backPressed)
    }

    @Test
    fun chatScreen_refreshesOnIncomingSmsAndDisplaysFormattedTimestamp() {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        val timestamp = 1700000000000L
        smsProvider.seedMessage("+15551112222", "First msg", date = timestamp, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)

        composeRule.setContent {
            ChatScreen(
                context = app,
                threadId = 10L,
                address = "+15551112222",
                onBack = {}
            )
        }

        val expectedTime = java.text.SimpleDateFormat("MMM dd, hh:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(timestamp))

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("First msg").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedTime).assertIsDisplayed()

        // Simulate incoming SMS in the same thread while ChatScreen is open
        smsProvider.seedMessage("+15551112222", "Incoming live msg", date = timestamp + 60_000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        app.contentResolver.notifyChange(Telephony.Sms.CONTENT_URI, null)

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Incoming live msg").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Incoming live msg").assertIsDisplayed()
    }

    @Test
    fun chatScreen_typingDoesNotRequeryDatabase() {
        smsProvider.seedMessage("+15551112222", "Hello", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)

        composeRule.setContent {
            ChatScreen(
                context = app,
                threadId = 10L,
                address = "+15551112222",
                onBack = {}
            )
        }

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Hello").fetchSemanticsNodes().isNotEmpty()
        }

        smsProvider.resetQueryCount()
        composeRule.onNodeWithText("Type a message").performTextInput("Typing a long draft message")
        composeRule.waitForIdle()

        assertEquals(0, smsProvider.queryCount)
    }

    @Test
    fun chatScreen_loadOlderMessagesLoadsNextPage() {
        for (i in 1..55) {
            smsProvider.seedMessage(
                "+15551112222",
                "Msg #$i",
                date = i * 1000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = 10L
            )
        }

        composeRule.setContent {
            ChatScreen(
                context = app,
                threadId = 10L,
                address = "+15551112222",
                onBack = {}
            )
        }

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Msg #55").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Msg #1").assertDoesNotExist()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Load older messages"))
        composeRule.onNodeWithText("Load older messages").performClick()

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Load older messages")
                .fetchSemanticsNodes()
                .none { it.layoutInfo.isPlaced }
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Msg #1"))
        composeRule.onNodeWithText("Msg #1").assertIsDisplayed()
        composeRule.onNodeWithText("Load older messages").assertDoesNotExist()
    }

    @Test
    fun conversationList_searchFiltersConversationsAndShowsUnreadBadge() {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        contactsProvider.addContact("2", "Bob", "+15553334444")
        smsProvider.seedMessage("+15551112222", "Lunch today?", date = 2000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, read = 0, threadId = 10L)
        smsProvider.seedMessage("+15551112222", "Ping!", date = 2500L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, read = 0, threadId = 10L)
        smsProvider.seedMessage("+15553334444", "See you tomorrow", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, read = 1, threadId = 20L)

        composeRule.setContent {
            ConversationListScreen(
                context = app,
                onChatSelected = { _, _ -> }
            )
        }

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("2").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Search").performClick()
        composeRule.onNodeWithText("Search messages").performTextInput("tomorrow")

        composeRule.onNodeWithText("Bob").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("Alice")
                .fetchSemanticsNodes()
                .none { it.layoutInfo.isPlaced }
        )

        composeRule.onNodeWithContentDescription("Close search").performClick()
        composeRule.onNodeWithText("Alice").assertIsDisplayed()
    }

    @Test
    fun chatScreen_urlSafetyDialogOtpCopyMessageCopyAndDualSimSwitch_work() {
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        var sentSimId: Int? = null
        var selectedSimId: Int? = 101
        val sims = listOf(
            SmsSimInfo(subscriptionId = 101, slotIndex = 0, displayName = "SIM 1", carrierName = "Jio"),
            SmsSimInfo(subscriptionId = 202, slotIndex = 1, displayName = "SIM 2", carrierName = "Airtel")
        )
        val messages = listOf(
            ChatMessage(
                id = 1L,
                body = "482910 is your OTP. Verify at http://bit.ly/demo-link",
                isMe = false,
                timestamp = 2000L,
                formattedTime = "10:00 AM"
            )
        )

        composeRule.setContent {
            var currentSim by remember { mutableStateOf(selectedSimId) }
            ChatScreen(
                contactName = "+919876543210",
                address = "+919876543210",
                messages = messages,
                hasMoreMessages = false,
                availableSims = sims,
                selectedSubscriptionId = currentSim,
                onSimSelected = {
                    currentSim = it
                    selectedSimId = it
                },
                onLoadMore = {},
                onSendMessage = { sentSimId = currentSim },
                onDeleteMessage = {},
                onBack = {}
            )
        }

        // TopBar dialable Call and unsaved Add contact icons appear
        composeRule.onNodeWithContentDescription("Call").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Add contact").assertIsDisplayed()

        // One-tap OTP copy chip
        composeRule.onNodeWithText("Copy OTP 482910").performClick()
        assertEquals("482910", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        // URL chip opens safety dialog with destination & warnings
        composeRule.onNodeWithText("Link · bit.ly").performClick()
        composeRule.onNodeWithText("Check Link Before Opening").assertIsDisplayed()
        composeRule.onNodeWithText("Destination: bit.ly").assertIsDisplayed()
        composeRule.onNodeWithText("Warning: Shortened URL hides the final website.").assertIsDisplayed()
        composeRule.onNodeWithText("Warning: Unencrypted HTTP link.").assertIsDisplayed()
        composeRule.onNodeWithText("Copy Link").performClick()
        assertEquals("http://bit.ly/demo-link", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        // Long-press bubble offers Copy message text & Delete Message
        composeRule.onNodeWithText("482910 is your OTP.", substring = true).performTouchInput { longClick() }
        composeRule.onNodeWithText("Copy message text").performClick()
        assertEquals("482910 is your OTP. Verify at http://bit.ly/demo-link", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        // Dual-SIM switcher cycles SIM 1 -> SIM 2 when sending
        composeRule.onNodeWithText("SIM 1").performClick()
        composeRule.onNodeWithText("SIM 2").assertIsDisplayed()
        composeRule.onNodeWithText("Type a message").performTextInput("Hello from SIM 2")
        composeRule.onNodeWithContentDescription("Send").performClick()
        assertEquals(202, selectedSimId)
        assertEquals(202, sentSimId)
    }
}
