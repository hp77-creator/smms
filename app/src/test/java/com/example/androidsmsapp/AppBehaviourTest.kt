package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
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
        composeRule.onNodeWithText("+").performClick()
        composeRule.onNodeWithText("New Chat").assertIsDisplayed()
        composeRule.onNodeWithText("Pick from Contacts").assertIsDisplayed()

        // Cancel closes dialog
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("New Chat").assertDoesNotExist()

        // Open again, enter phone number, click Chat
        composeRule.onNodeWithText("+").performClick()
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

        composeRule.onNodeWithText("Alice").assertIsNotDisplayed()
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
            composeRule.onAllNodesWithText("Alice: Hi there").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Alice").assertIsDisplayed()
        composeRule.onNodeWithText("Alice: Hi there").assertIsDisplayed()

        // Blank text does not send
        composeRule.onNodeWithText("Send").performClick()
        assertEquals(1, smsProvider.allMessages().size)

        // Type and send a message
        composeRule.onNodeWithText("Type a message").performTextInput("Hello back!")
        composeRule.onNodeWithText("Send").performClick()

        waitUntilWithMainLooper {
            smsProvider.allMessages().size == 2 &&
                composeRule.onAllNodesWithText("Me: Hello back!").fetchSemanticsNodes().isNotEmpty()
        }

        val smsManager = app.getSystemService(SmsManager::class.java)
        val sentParams = shadowOf(smsManager).lastSentTextMessageParams
        assertEquals("+15551112222", sentParams.destinationAddress)
        assertEquals("Hello back!", sentParams.text)

        val storedSent = smsProvider.allMessages().last()
        assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, storedSent.type)
        assertEquals(1, storedSent.read)
        assertEquals("Hello back!", storedSent.body)

        composeRule.onNodeWithText("Me: Hello back!").assertIsDisplayed()

        // Long-press to delete sent message
        composeRule.onNodeWithText("Me: Hello back!").performTouchInput { longClick() }
        composeRule.onNodeWithText("Delete Message").assertIsDisplayed()
        composeRule.onNodeWithText("Delete").performClick()

        waitUntilWithMainLooper { smsProvider.allMessages().size == 1 }
        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Me: Hello back!")
                .fetchSemanticsNodes()
                .none { it.layoutInfo.isPlaced }
        }

        composeRule.onNodeWithText("Me: Hello back!").assertIsNotDisplayed()
        composeRule.onNodeWithText("Alice: Hi there").assertIsDisplayed()

        // Back button triggers onBack
        composeRule.onNodeWithText("Back").performClick()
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
            composeRule.onAllNodesWithText("Alice: First msg").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedTime).assertIsDisplayed()

        // Simulate incoming SMS in the same thread while ChatScreen is open
        smsProvider.seedMessage("+15551112222", "Incoming live msg", date = timestamp + 60_000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        app.contentResolver.notifyChange(Telephony.Sms.CONTENT_URI, null)

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Alice: Incoming live msg").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Alice: Incoming live msg").assertIsDisplayed()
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
            composeRule.onAllNodesWithText("+15551112222: Hello").fetchSemanticsNodes().isNotEmpty()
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
            composeRule.onAllNodesWithText("+15551112222: Msg #55").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("+15551112222: Msg #1").assertDoesNotExist()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Load older messages"))
        composeRule.onNodeWithText("Load older messages").performClick()

        waitUntilWithMainLooper {
            composeRule.onAllNodesWithText("Load older messages")
                .fetchSemanticsNodes()
                .none { it.layoutInfo.isPlaced }
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("+15551112222: Msg #1"))
        composeRule.onNodeWithText("+15551112222: Msg #1").assertIsDisplayed()
        composeRule.onNodeWithText("Load older messages").assertDoesNotExist()
    }
}
