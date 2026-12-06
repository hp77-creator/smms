package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.content.Intent
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SmsDataOperationsTest {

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
            Manifest.permission.POST_NOTIFICATIONS
        )
        ActiveChatTracker.setActiveThread(null)
    }

    @Test
    fun loadConversations_groupsByThreadIdAndUsesLatestSnippet() = runTest {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        smsProvider.seedMessage("+15551112222", "Old message", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        smsProvider.seedMessage("+15551112222", "Latest message", date = 3000L, type = Telephony.Sms.MESSAGE_TYPE_SENT, threadId = 10L)
        smsProvider.seedMessage("+15553334444", "Hey there", date = 2000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 20L)

        val conversations = loadConversations(app)

        assertEquals(2, conversations.size)
        assertEquals(10L, conversations[0].threadId)
        assertEquals("Latest message", conversations[0].snippet)
        assertEquals("Alice", conversations[0].contactName)
        assertEquals(20L, conversations[1].threadId)
        assertEquals("Hey there", conversations[1].snippet)
        assertEquals("+15553334444", conversations[1].contactName)
    }

    @Test
    fun loadConversations_handlesNullAddressAndBodySafely() = runTest {
        smsProvider.seedMessage(address = null, body = null, date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 99L)

        val conversations = loadConversations(app)

        assertEquals(1, conversations.size)
        assertEquals("Unknown", conversations[0].address)
        assertEquals("", conversations[0].snippet)
        assertEquals("Unknown", conversations[0].contactName)
    }

    @Test
    fun deleteConversation_removesOnlyTargetedThread() = runTest {
        smsProvider.seedMessage("+15551112222", "Msg 1", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        smsProvider.seedMessage("+15551112222", "Msg 2", date = 2000L, type = Telephony.Sms.MESSAGE_TYPE_SENT, threadId = 10L)
        smsProvider.seedMessage("+15553334444", "Keep me", date = 3000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 20L)

        deleteConversation(app, 10L)

        val remaining = smsProvider.allMessages()
        assertEquals(1, remaining.size)
        assertEquals(20L, remaining[0].threadId)
        assertEquals("Keep me", remaining[0].body)
    }

    @Test
    fun loadMessages_returnsOnlyThreadMessagesOrderedNewestFirst() = runTest {
        val m1 = smsProvider.seedMessage("+15551112222", "First", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        val m2 = smsProvider.seedMessage("+15551112222", "Reply", date = 2000L, type = Telephony.Sms.MESSAGE_TYPE_SENT, threadId = 10L)
        val m3 = smsProvider.seedMessage("+15551112222", "Followup", date = 2000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        smsProvider.seedMessage("+15553334444", "Other thread", date = 5000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 20L)

        val messages = loadMessages(app, 10L)

        assertEquals(3, messages.size)
        assertEquals(listOf(m3.id, m2.id, m1.id), messages.map { it.id })
        assertFalse(messages[0].isMe)
        assertTrue(messages[1].isMe)
        assertFalse(messages[2].isMe)
    }

    @Test
    fun deleteMessage_removesOnlyTargetedMessage() = runTest {
        val m1 = smsProvider.seedMessage("+15551112222", "First", date = 1000L, type = Telephony.Sms.MESSAGE_TYPE_INBOX, threadId = 10L)
        val m2 = smsProvider.seedMessage("+15551112222", "Second", date = 2000L, type = Telephony.Sms.MESSAGE_TYPE_SENT, threadId = 10L)

        deleteMessage(app, m1.id)

        val remaining = smsProvider.allMessages()
        assertEquals(1, remaining.size)
        assertEquals(m2.id, remaining[0].id)
    }

    @Test
    fun smsReceiver_insertsIncomingSmsIntoInboxUnread() {
        val pdu = buildTestSmsDeliverPdu(sender = "+15551234567", body = "Hello!")
        val intent = Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
            putExtra("pdus", arrayOf(pdu))
            putExtra("format", "3gpp")
        }

        SmsReceiver().onReceive(app, intent)

        val deadline = System.currentTimeMillis() + 3000
        while (smsProvider.allMessages().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }

        val inserted = smsProvider.allMessages()
        assertEquals(1, inserted.size)
        assertEquals("+15551234567", inserted[0].address)
        assertEquals("Hello!", inserted[0].body)
        assertEquals(0, inserted[0].read)
        assertEquals(Telephony.Sms.MESSAGE_TYPE_INBOX, inserted[0].type)
    }

    @Test
    fun smsReceiver_concatenatesMultipartPdusIntoSingleMessage() {
        val pdu1 = buildTestSmsDeliverPdu(sender = "+15551234567", body = "Part 1 ")
        val pdu2 = buildTestSmsDeliverPdu(sender = "+15551234567", body = "Part 2")
        val intent = Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
            putExtra("pdus", arrayOf(pdu1, pdu2))
            putExtra("format", "3gpp")
        }

        SmsReceiver().onReceive(app, intent)

        val deadline = System.currentTimeMillis() + 3000
        while (smsProvider.allMessages().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }

        val inserted = smsProvider.allMessages()
        assertEquals(1, inserted.size)
        assertEquals("Part 1 Part 2", inserted[0].body)
    }

    @Test
    fun smsReceiver_ignoresNonSmsDeliverActions() {
        val pdu = buildTestSmsDeliverPdu(sender = "+15551234567", body = "Hello!")
        val intent = Intent("com.example.OTHER_ACTION").apply {
            putExtra("pdus", arrayOf(pdu))
            putExtra("format", "3gpp")
        }

        SmsReceiver().onReceive(app, intent)

        assertTrue(smsProvider.allMessages().isEmpty())
    }

    @Test
    fun loadMessagesPage_paginatesAndReportsHasMore() = runTest {
        for (i in 1..5) {
            smsProvider.seedMessage(
                "+15551112222",
                "Message $i",
                date = i * 1000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = 10L
            )
        }

        val page1 = SmsRepository.loadMessagesPage(app, threadId = 10L, limit = 3)
        assertEquals(listOf("Message 5", "Message 4", "Message 3"), page1.messages.map { it.body })
        assertTrue(page1.hasMore)

        val page2 = SmsRepository.loadMessagesPage(app, threadId = 10L, limit = 5)
        assertEquals(5, page2.messages.size)
        assertFalse(page2.hasMore)
    }

    @Test
    fun loadConversationsProgressive_emitsSnapshotThenFirstPageThenFullList() = runTest {
        contactsProvider.addContact("1", "Contact 35", "+15550000035")
        SmsRepository.saveSnapshot(
            app,
            listOf(Conversation(999L, "+15559999999", "Cached snippet", "Cached Name", 10L))
        )
        for (i in 1..35) {
            val suffix = i.toString().padStart(2, '0')
            smsProvider.seedMessage(
                "+155500000$suffix",
                "Body $i",
                date = i * 1000L,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                threadId = i.toLong()
            )
        }

        val emissions = SmsRepository.loadConversationsProgressive(
            context = app,
            includeCachedSnapshot = true,
            initialPageSize = 30
        ).toList()

        assertTrue("Expected >= 4 progressive emissions, got ${emissions.size}", emissions.size >= 4)
        assertEquals(1, emissions[0].size)
        assertEquals("Cached Name", emissions[0][0].contactName)
        assertEquals(30, emissions[1].size)
        assertEquals(35L, emissions[1][0].threadId)
        assertEquals(30, emissions[2].size)
        assertEquals("Contact 35", emissions[2][0].contactName)
        assertEquals(35, emissions.last().size)
        assertEquals(25, SmsRepository.readSnapshot(app).size)
        assertEquals("Contact 35", SmsRepository.readSnapshot(app)[0].contactName)
        assertEquals(0, contactsProvider.phoneLookupQueryCount)
    }

    /**
     * Builds a minimal valid 3GPP GSM SMS-DELIVER PDU (7-bit default alphabet).
     */
    private fun buildTestSmsDeliverPdu(sender: String, body: String): ByteArray {
        val digits = sender.removePrefix("+")
        val tonNpi = if (sender.startsWith("+")) 0x91 else 0x81
        val bcdBytes = mutableListOf<Byte>()
        var i = 0
        while (i < digits.length) {
            val d1 = digits[i] - '0'
            val d2 = if (i + 1 < digits.length) digits[i + 1] - '0' else 0x0F
            bcdBytes.add(((d2 shl 4) or d1).toByte())
            i += 2
        }

        // Encode 7-bit GSM septets into octets
        val septets = body.map { it.code and 0x7F }
        val userData = mutableListOf<Byte>()
        var bitBuffer = 0
        var bitCount = 0
        for (septet in septets) {
            bitBuffer = bitBuffer or (septet shl bitCount)
            bitCount += 7
            while (bitCount >= 8) {
                userData.add((bitBuffer and 0xFF).toByte())
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
            }
        }
        if (bitCount > 0) {
            userData.add((bitBuffer and 0xFF).toByte())
        }

        return buildList {
            add(0x00.toByte()) // SMSC length = 0
            add(0x04.toByte()) // SMS-DELIVER
            add(digits.length.toByte()) // Originator address length (in digits)
            add(tonNpi.toByte())
            addAll(bcdBytes)
            add(0x00.toByte()) // PID
            add(0x00.toByte()) // DCS (7-bit)
            // 7-byte SCTS timestamp
            repeat(7) { add(0x00.toByte()) }
            add(septets.size.toByte()) // UDL (in septets)
            addAll(userData)
        }.toByteArray()
    }

    @Test
    fun sendSms_usesMultipartForLongMessagesAndSupportsMultipleRecipients() = runTest {
        val longBody = "A".repeat(200)
        val ok = SmsRepository.sendSms(app, "+15551112222,+15553334444", longBody)
        assertTrue(ok)

        val smsManager = app.getSystemService(SmsManager::class.java)
        val multiParams = shadowOf(smsManager).lastSentMultipartTextMessageParams
        assertEquals("+15553334444", multiParams.destinationAddress)
        assertEquals(listOf("+15551112222", "+15553334444"), smsProvider.allMessages().map { it.address })
    }

    @Test
    fun contactSuffixMatching_skipsA2pAlphanumericSendersAndComparesEquivalentPhones() {
        contactsProvider.addContact("1", "Alice", "+91 98765 43210")
        contactsProvider.addContact("2", "Bank Code", "AX-1234567")
        invalidateContactCache()

        assertTrue(areEquivalentPhoneNumbers("+91 98765-43210", "09876543210"))
        assertFalse(areEquivalentPhoneNumbers("AX-1234567", "+19991234567"))

        val aliceMatches = findNumbersMatchingContactName(app, "Alice")
        assertTrue(aliceMatches.any { areEquivalentPhoneNumbers(it, "+919876543210") })

        val unknownResult = kotlinx.coroutines.runBlocking {
            SmsRepository.insertIncomingSms(app, "   ", "Hello", 1000L, read = 0)
        }
        assertEquals("   ", smsProvider.allMessages().single().address)
        assertTrue(unknownResult.threadId >= -1L)
    }
}
