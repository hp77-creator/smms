package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.After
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
class SmsIndexRepositoryTest {

    private lateinit var app: Application
    private lateinit var smsProvider: FakeSmsProvider
    private lateinit var contactsProvider: FakeContactsProvider

    @Before
    fun setUp() {
        invalidateContactCache()
        ActiveChatTracker.setActiveThread(null)
        app = ApplicationProvider.getApplicationContext()
        SmsIndexDatabase.resetForTesting(app)
        smsProvider = FakeSmsProvider()
        contactsProvider = FakeContactsProvider()
        ShadowContentResolver.registerProviderInternal("sms", smsProvider)
        ShadowContentResolver.registerProviderInternal("mms-sms", smsProvider)
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contactsProvider)
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.POST_NOTIFICATIONS
        )
    }

    @After
    fun tearDown() {
        ActiveChatTracker.setActiveThread(null)
        SmsIndexDatabase.resetForTesting(app)
    }

    @Test
    fun syncFromSystemSms_indexesTransactionsOtpsPromosAndReportsProgress() = runTest {
        smsProvider.seedMessage(
            "AD-HDFCBK-S",
            "Rs. 500.00 debited via UPI to swiggy@icici. Avl Bal Rs. 10,000.",
            date = 1000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AD-HDFCBK-T",
            "123456 is your OTP for login. Do not share.",
            date = 2000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AX-MYNTRA-P",
            "Big winter sale! 50% off today.",
            date = 3000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 2L
        )

        val progressUpdates = mutableListOf<SyncProgress>()
        val finalProgress = SmsIndexRepository.syncFromSystemSms(app) {
            progressUpdates.add(it)
        }

        assertTrue(SmsIndexRepository.isInitialSyncDone(app))
        assertEquals(SyncProgress(3, 3), finalProgress)
        assertTrue(progressUpdates.any { it.scanned == 3 && it.total == 3 })

        val txnThreads = SmsIndexRepository.getThreadIdsForFilter(app, MessageCategoryFilter.TRANSACTIONS)
        val otpThreads = SmsIndexRepository.getThreadIdsForFilter(app, MessageCategoryFilter.OTPS)
        val promoThreads = SmsIndexRepository.getThreadIdsForFilter(app, MessageCategoryFilter.PROMOS)

        assertEquals(setOf(1L), txnThreads)
        assertEquals(setOf(1L), otpThreads)
        assertEquals(setOf(2L), promoThreads)
    }

    @Test
    fun searchMessages_fts4MatchesBodySenderFiltersAndHandlesPunctuation() = runTest {
        smsProvider.seedMessage(
            "AD-HDFCBK-S",
            "Rs. 750.00 debited via UPI to amazon@apl.",
            date = 1000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AX-MYNTRA-P",
            "Amazon style partner sale on Myntra!",
            date = 2000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 2L
        )
        smsProvider.seedMessage(
            "JD-ICICIB-T",
            "654321 is your OTP for Amazon Pay.",
            date = 3000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 3L
        )

        SmsIndexRepository.syncFromSystemSms(app)

        val allHits = SmsIndexRepository.searchMessages(app, "Amazon")
        assertEquals(3, allHits.size)
        assertTrue(
            allHits[0].snippet.contains(
                "${SmsIndexRepository.SNIPPET_HIGHLIGHT_START}Amazon${SmsIndexRepository.SNIPPET_HIGHLIGHT_END}"
            )
        )

        val txnHits = SmsIndexRepository.searchMessages(app, "amazon", MessageCategoryFilter.TRANSACTIONS)
        assertEquals(1, txnHits.size)
        assertEquals(1L, txnHits[0].threadId)

        val otpHits = SmsIndexRepository.searchMessages(app, "Amazon", MessageCategoryFilter.OTPS)
        assertEquals(1, otpHits.size)
        assertEquals(3L, otpHits[0].threadId)

        val promoHits = SmsIndexRepository.searchMessages(app, "Amazon", MessageCategoryFilter.PROMOS)
        assertEquals(1, promoHits.size)
        assertEquals(2L, promoHits[0].threadId)

        // Special characters should not throw SQLite FTS syntax errors
        val punctuationHits = SmsIndexRepository.searchMessages(app, "\"amazon@apl\" (UPI) ++ -")
        assertEquals(1, punctuationHits.size)
        assertEquals(emptyList<IndexedSearchHit>(), SmsIndexRepository.searchMessages(app, "\"OR AND NOT\" C++ *()"))
    }

    @Test
    fun insightsQueries_computeSpendHygieneBillsAndDrillDowns() = runTest {
        // 4 debits across UPI and CC + 1 credit + 1 bill reminder + 2 promos
        smsProvider.seedMessage(
            "AD-HDFCBK-S",
            "Rs. 500.00 debited via UPI to swiggy@icici.",
            date = 10_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AD-HDFCBK-S",
            "Rs. 300.00 debited via UPI to swiggy@icici.",
            date = 20_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AD-SBIINB-S",
            "Spent Rs. 2,000.00 on SBI Credit Card XX4321 at AMAZON.",
            date = 30_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 2L
        )
        smsProvider.seedMessage(
            "AX-ICICIB-S",
            "Rs. 649.00 debited via UPI AutoPay mandate towards Netflix.",
            date = 40_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 3L
        )
        smsProvider.seedMessage(
            "AD-HDFCBK-T",
            "INR 1,000.00 credited to Acct XX1234 via UPI refund.",
            date = 50_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AD-SBIINB-S",
            "SBI Credit Card XX4321 statement generated. Total amount due Rs. 12,000.00 due on 25-Dec-2026.",
            date = 60_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 2L
        )
        smsProvider.seedMessage(
            "AX-MYNTRA-P",
            "Sale 1",
            date = 70_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 4L
        )
        smsProvider.seedMessage(
            "AX-MYNTRA-P",
            "Sale 2",
            date = 80_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 4L
        )

        SmsIndexRepository.syncFromSystemSms(app)

        val spend = SmsIndexRepository.getSpendOverview(app, sinceTimestampMs = 0L)
        assertEquals(344900L, spend.totalDebitPaise)
        assertEquals(100000L, spend.totalCreditPaise)
        assertEquals("CC", spend.byRail[0].paymentRail)
        assertEquals(200000L, spend.byRail[0].totalPaise)
        assertEquals("UPI", spend.byRail[1].paymentRail)
        assertEquals(144900L, spend.byRail[1].totalPaise)
        assertEquals("Amazon", spend.topMerchants[0].merchant)
        assertEquals("Swiggy", spend.topMerchants[1].merchant)
        assertEquals(80000L, spend.topMerchants[1].totalPaise)

        val hygiene = SmsIndexRepository.getInboxHygiene(app, sinceTimestampMs = 0L)
        assertEquals(2, hygiene.promoCount)
        assertEquals(1, hygiene.transactionalCount)
        assertEquals(5, hygiene.serviceCount)
        assertEquals("AX-MYNTRA-P", hygiene.topSpammers[0].sender)
        assertEquals(2, hygiene.topSpammers[0].messageCount)
        assertFalse(hygiene.topSpammers[0].isMuted)

        val bills = SmsIndexRepository.getRecurringAndBills(app, sinceTimestampMs = 0L)
        assertTrue(bills.any { it.isBillReminder && it.amountPaise == 1200000L && it.dueDate == "25-Dec-2026" })
        assertTrue(bills.any { it.title == "Netflix" && it.amountPaise == 64900L })

        val swiggyDrillDown = SmsIndexRepository.getMessagesByMerchant(app, "Swiggy")
        assertEquals(2, swiggyDrillDown.size)
        assertEquals(2, SmsIndexRepository.getMessagesBySender(app, "AX-MYNTRA-P").size)
    }

    @Test
    fun deleteAndIncomingSyncAndMuteSender_keepIndexAndNotificationsConsistent() = runTest {
        val m1 = smsProvider.seedMessage(
            "AX-SPAM-P",
            "Promo message to delete",
            date = 1000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 10L
        )
        SmsIndexRepository.syncFromSystemSms(app)
        assertEquals(1, SmsIndexRepository.searchMessages(app, "Promo").size)

        // Delete message via SmsRepository -> triggers FTS4 delete sync
        SmsRepository.deleteMessage(app, m1.id)
        assertTrue(SmsIndexRepository.searchMessages(app, "Promo").isEmpty())

        // Mute sender -> incoming SMS is indexed, but notification is suppressed
        SmsIndexRepository.muteSender(app, "AX-SPAM-P")
        assertTrue(SmsIndexRepository.isSenderMuted(app, "ax-spam-p"))

        SmsReceiver.processIncomingSms(
            context = app,
            messagesBySender = mapOf("AX-SPAM-P" to "New muted promo offer"),
            timestamp = 5000L
        )

        val notificationManager = app.getSystemService(NotificationManager::class.java)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        assertEquals(1, SmsIndexRepository.searchMessages(app, "muted").size)
    }

    @Test
    fun outdatedParserVersion_triggersResyncWhilePreservingMutedSenders() = runTest {
        smsProvider.seedMessage(
            "JX-YESBNK-S",
            "INR 1,151.00 spent on YES BANK Card X5631 @UPI_SWIGGY DINERS 05-12-2026 08:13:19 pm. Avl Lmt INR 253,238.00. SMS BLKCC 5631 to 9840909000 if not you",
            date = 1000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 10L
        )
        SmsIndexRepository.syncFromSystemSms(app)
        SmsIndexRepository.muteSender(app, "AX-SPAM-P")
        assertTrue(SmsIndexRepository.isInitialSyncDone(app))

        // Simulate an older DB synced with parser_version v1
        SmsIndexDatabase.getInstance(app).writableDatabase.delete("sync_state", "key = ?", arrayOf("parser_version"))
        assertFalse(SmsIndexRepository.isInitialSyncDone(app))

        // Re-syncing updates parser_version and keeps muted_senders intact
        SmsIndexRepository.syncFromSystemSms(app)
        assertTrue(SmsIndexRepository.isInitialSyncDone(app))
        assertTrue(SmsIndexRepository.isSenderMuted(app, "AX-SPAM-P"))
        val spend = SmsIndexRepository.getSpendOverview(app, sinceTimestampMs = 0L)
        assertEquals("Swiggy", spend.topMerchants.single().merchant)
    }

    @Test
    fun hygieneCleanup_previousPeriodTrendAndCsvExport_workTogether() = runTest {
        smsProvider.seedMessage(
            "AD-HDFCBK-S",
            "Rs. 500.00 debited via UPI to swiggy@icici.",
            date = 200_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AD-HDFCBK-S",
            "Rs. 250.00 debited via UPI to zomato@icici.",
            date = 100_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 1L
        )
        smsProvider.seedMessage(
            "AD-HDFCBK-T",
            "111222 is your OTP for login.",
            date = 50_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 2L
        )
        smsProvider.seedMessage(
            "AD-HDFCBK-T",
            "333444 is your OTP for login.",
            date = 300_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 2L
        )
        smsProvider.seedMessage(
            "AX-MYNTRA-P",
            "Flat 50% off sale!",
            date = 150_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 3L
        )

        SmsIndexRepository.syncFromSystemSms(app)
        SmsIndexRepository.muteSender(app, "AX-MYNTRA-P")

        val spend = SmsIndexRepository.getSpendOverview(
            context = app,
            sinceTimestampMs = 150_000L,
            previousSinceTimestampMs = 50_000L
        )
        assertEquals(50000L, spend.totalDebitPaise)
        assertEquals(25000L, spend.previousPeriodDebitPaise)

        val csvFile = SmsIndexRepository.exportTransactionsCsv(app, sinceTimestampMs = 0L)
        val csvContent = csvFile.readText()
        assertTrue(csvContent.contains("Date,Sender,Type,Amount_INR,Rail,Merchant,Message"))
        assertTrue(csvContent.contains("500.00"))
        assertTrue(csvContent.contains("Swiggy"))

        val cleanupBefore = SmsIndexRepository.getCleanupSummary(app, otpCutoffMs = 200_000L)
        assertEquals(1, cleanupBefore.expiredOtpCount)
        assertEquals(1, cleanupBefore.mutedPromoCount)

        assertEquals(1, SmsIndexRepository.deleteExpiredOtps(app, otpCutoffMs = 200_000L))
        assertEquals(1, SmsIndexRepository.deleteMutedSenderPromos(app))

        val cleanupAfter = SmsIndexRepository.getCleanupSummary(app, otpCutoffMs = 200_000L)
        assertEquals(0, cleanupAfter.expiredOtpCount)
        assertEquals(0, cleanupAfter.mutedPromoCount)
        assertEquals(3, smsProvider.allMessages().size)
    }

    @Test
    fun searchMatchesContactNameAndLiteralBracketsStayPlainAndRecurringUsesLatestAmount() = runTest {
        contactsProvider.addContact("1", "Alice", "+91 98765 43210")
        invalidateContactCache()
        smsProvider.seedMessage(
            "+919876543210",
            "[HDFC] Meet me at 5pm",
            date = 10_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 10L
        )
        smsProvider.seedMessage(
            "AX-ICICIB-S",
            "Rs. 1,999.00 debited via UPI AutoPay mandate towards Netflix.",
            date = 20_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 20L
        )
        smsProvider.seedMessage(
            "AX-ICICIB-S",
            "Rs. 649.00 debited via UPI AutoPay mandate towards Netflix.",
            date = 30_000L,
            type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            threadId = 20L
        )

        SmsIndexRepository.syncFromSystemSms(app)

        val aliceHits = SmsIndexRepository.searchMessages(app, "Alice")
        assertEquals(1, aliceHits.size)
        assertEquals(10L, aliceHits[0].threadId)

        val bracketHits = SmsIndexRepository.searchMessages(app, "Meet")
        assertEquals(1, bracketHits.size)
        assertTrue(bracketHits[0].snippet.contains("[HDFC]"))
        assertFalse(bracketHits[0].snippet.contains("${SmsIndexRepository.SNIPPET_HIGHLIGHT_START}HDFC"))

        val bills = SmsIndexRepository.getRecurringAndBills(app, sinceTimestampMs = 0L)
        val netflix = bills.first { it.title == "Netflix" }
        assertEquals(64900L, netflix.amountPaise)
        assertEquals(2, netflix.count)
    }

    @Test
    fun computePreviousPeriodWindowMs_matchesElapsedMonthToDateWindow() {
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 6, 12, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val nowMs = cal.timeInMillis
        val window = SmsIndexRepository.computePreviousPeriodWindowMs(InsightsTimeframe.THIS_MONTH, nowMs)!!
        val startCal = java.util.Calendar.getInstance().apply { timeInMillis = window.first }
        val endCal = java.util.Calendar.getInstance().apply { timeInMillis = window.second }

        assertEquals(java.util.Calendar.NOVEMBER, startCal.get(java.util.Calendar.MONTH))
        assertEquals(1, startCal.get(java.util.Calendar.DAY_OF_MONTH))
        assertEquals(java.util.Calendar.NOVEMBER, endCal.get(java.util.Calendar.MONTH))
        assertEquals(6, endCal.get(java.util.Calendar.DAY_OF_MONTH))
    }
}
