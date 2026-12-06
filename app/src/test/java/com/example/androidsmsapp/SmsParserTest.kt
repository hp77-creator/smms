package com.example.androidsmsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsParserTest {

    @Test
    fun extractTraiCategory_parsesStandardIndianA2pSuffixes() {
        assertEquals("P", SmsParser.extractTraiCategory("AX-MYNTRA-P"))
        assertEquals("S", SmsParser.extractTraiCategory("AD-HDFCBK-S"))
        assertEquals("T", SmsParser.extractTraiCategory("JD-ICICIB-T"))
        assertEquals("G", SmsParser.extractTraiCategory("VM-MYGOVT-G"))
        assertNull(SmsParser.extractTraiCategory("AD-HDFCBK"))
        assertNull(SmsParser.extractTraiCategory("+919876543210"))
    }

    @Test
    fun parse_upiDebitWithAvailableBalance_picksTransactionAmountInPaise() {
        val parsed = SmsParser.parse(
            sender = "AD-HDFCBK-S",
            body = "Rs. 450.75 debited from A/c XX1234 on 06-12-26 to VPA swiggy@icici (UPI Ref 123456). Avl Bal: Rs. 24,500.50."
        )

        assertEquals("S", parsed.traiCategory)
        assertFalse(parsed.isOtp)
        assertEquals("DEBIT", parsed.txnType)
        assertEquals(45075L, parsed.amountPaise)
        assertEquals("UPI", parsed.paymentRail)
        assertEquals("Swiggy", parsed.merchant)

        val meta = parsed.metadataJson!!
        assertTrue(meta.contains("\"cardLast4\":\"1234\""))
        assertTrue(meta.contains("\"avlBalPaise\":2450050"))
        assertTrue(meta.contains("\"vpa\":\"swiggy@icici\""))
    }

    @Test
    fun parse_upiCreditRefund_extractsCreditAndAmount() {
        val parsed = SmsParser.parse(
            sender = "JD-ICICIB-T",
            body = "Dear Customer, INR 1,299.00 credited to your Acct XX9988 via UPI from amazon@apl. Avl Bal INR 15,000.00"
        )

        assertEquals("T", parsed.traiCategory)
        assertEquals("CREDIT", parsed.txnType)
        assertEquals(129900L, parsed.amountPaise)
        assertEquals("UPI", parsed.paymentRail)
    }

    @Test
    fun parse_creditCardSpend_extractsCcRailMerchantAndCardDigits() {
        val parsed = SmsParser.parse(
            sender = "AD-SBIINB-S",
            body = "Spent ₹2,499.50 on SBI Credit Card XX4321 at ZOMATO on 06-Dec-26. Avl Limit Rs 80,000."
        )

        assertEquals("DEBIT", parsed.txnType)
        assertEquals(249950L, parsed.amountPaise)
        assertEquals("CC", parsed.paymentRail)
        assertEquals("Zomato", parsed.merchant)
        assertTrue(parsed.metadataJson!!.contains("\"cardLast4\":\"4321\""))
    }

    @Test
    fun parse_debitCardAtmWithdrawal_extractsDcRail() {
        val parsed = SmsParser.parse(
            sender = "AX-AXISBK-S",
            body = "Rs 5,000 withdrawn at ATM using Debit Card ending 8899 on 06-12-26."
        )

        assertEquals("DEBIT", parsed.txnType)
        assertEquals(500000L, parsed.amountPaise)
        assertEquals("DC", parsed.paymentRail)
        assertTrue(parsed.metadataJson!!.contains("\"cardLast4\":\"8899\""))
    }

    @Test
    fun parse_neftTransfer_extractsNetbankingRailAndMerchant() {
        val parsed = SmsParser.parse(
            sender = "VM-KOTAKB-T",
            body = "A/c XX1122 debited by Rs. 15,000 via NEFT to Acme Corp on 06-12-26."
        )

        assertEquals("DEBIT", parsed.txnType)
        assertEquals(1500000L, parsed.amountPaise)
        assertEquals("NETBANKING", parsed.paymentRail)
        assertEquals("Acme Corp", parsed.merchant)
    }

    @Test
    fun parse_otpWithTransactionAmount_marksOtpWithoutDoubleCountingSpend() {
        val parsed = SmsParser.parse(
            sender = "AD-HDFCBK-T",
            body = "482910 is your OTP for transaction of Rs. 9,999.00 at Amazon. Do not share with anyone."
        )

        assertTrue(parsed.isOtp)
        assertEquals("T", parsed.traiCategory)
        assertNull(parsed.txnType)
        assertNull(parsed.amountPaise)
    }

    @Test
    fun parse_failedTransaction_doesNotCountAsSpend() {
        val parsed = SmsParser.parse(
            sender = "AD-HDFCBK-S",
            body = "Transaction of Rs. 1,200.00 at Swiggy failed due to insufficient balance."
        )

        assertNull(parsed.txnType)
        assertNull(parsed.amountPaise)
        assertTrue(parsed.metadataJson!!.contains("\"failed\":true"))
    }

    @Test
    fun parse_creditCardBillReminder_flagsBillReminderWithoutDebitSpend() {
        val parsed = SmsParser.parse(
            sender = "AD-HDFCBK-S",
            body = "HDFC Credit Card XX4321 statement generated. Total amount due Rs. 18,450.00 due on 22-Dec-2026."
        )

        assertTrue(parsed.isBillReminder)
        assertTrue(parsed.isRecurring)
        assertNull(parsed.txnType)
        assertEquals(1845000L, parsed.amountPaise)
        assertEquals("CC", parsed.paymentRail)
        val meta = parsed.metadataJson!!
        assertTrue(meta.contains("\"cardLast4\":\"4321\""))
        assertTrue(meta.contains("\"dueDate\":\"22-Dec-2026\""))
    }

    @Test
    fun parse_recurringMandateDebit_setsBothDebitAndRecurring() {
        val parsed = SmsParser.parse(
            sender = "AX-ICICIB-S",
            body = "Rs. 649.00 debited via UPI AutoPay e-mandate towards Netflix on 06-12-26."
        )

        assertEquals("DEBIT", parsed.txnType)
        assertEquals(64900L, parsed.amountPaise)
        assertEquals("UPI", parsed.paymentRail)
        assertEquals("Netflix", parsed.merchant)
        assertTrue(parsed.isRecurring)
    }

    @Test
    fun parse_traiPromotionalSms_setsPromoCategory() {
        val parsed = SmsParser.parse(
            sender = "AX-MYNTRA-P",
            body = "Flat 50% off on winter sale! Use code SAVE50. Reply STOP to opt out."
        )

        assertEquals("P", parsed.traiCategory)
        assertFalse(parsed.isOtp)
        assertNull(parsed.txnType)
        assertFalse(parsed.needsAiClassification)
    }

    @Test
    fun parse_ambiguousA2pMessage_flagsNeedsAiClassificationForFutureAiCore() {
        val parsed = SmsParser.parse(
            sender = "AD-INSURE",
            body = "Your policy document has been updated in the customer portal."
        )

        assertNull(parsed.traiCategory)
        assertNull(parsed.txnType)
        assertTrue(parsed.needsAiClassification)
    }

    @Test
    fun parse_yesBankCardAtUpiWithBlockFooter_extractsMerchantInsteadOfReportNumber() {
        val swiggy = SmsParser.parse(
            sender = "JX-YESBNK-S",
            body = "INR 1,151.00 spent on YES BANK Card X5631 @UPI_SWIGGY DINERS 05-12-2026 08:13:19 pm. Avl Lmt INR 253,238.00. SMS BLKCC 5631 to 9840909000 if not you"
        )
        assertEquals("DEBIT", swiggy.txnType)
        assertEquals(115100L, swiggy.amountPaise)
        assertEquals("UPI", swiggy.paymentRail)
        assertEquals("Swiggy", swiggy.merchant)
        assertTrue(swiggy.metadataJson!!.contains("\"cardLast4\":\"5631\""))
        assertTrue(swiggy.metadataJson!!.contains("\"avlBalPaise\":25323800"))

        val blinkit = SmsParser.parse(
            sender = "JX-YESBNK-S",
            body = "INR 1,513.00 spent on YES BANK Card X5631 @UPI_BLINKIT 05-12-2026 03:59:37 pm. Avl Lmt INR 254,837.00. SMS BLKCC 5631 to 9840909000 if not you"
        )
        assertEquals("Blinkit", blinkit.merchant)

        val kiosk = SmsParser.parse(
            sender = "JK-YESBNK-S",
            body = "INR 361.00 spent on YES BANK Card X5631 @UPI_BT HSR KIOSK 05-12-2026 01:56:21 pm. Avl Lmt INR 256,520.00. SMS BLKCC 5631 to 9840909000 if not you"
        )
        assertEquals("BT HSR Kiosk", kiosk.merchant)

        val zepto = SmsParser.parse(
            sender = "AX-YESBNK-S",
            body = "INR 694.00 spent on YES BANK Card X5631 @UPI_ZEPTO 04-12-2026 07:24:34 pm. Avl Lmt INR 259,022.00. SMS BLKCC 5631 to 9840909000 if not you"
        )
        assertEquals("Zepto", zepto.merchant)
    }

    @Test
    fun parse_reportPhoneNumberWithoutExplicitMerchant_neverTagsPhoneAsMerchant() {
        val parsed = SmsParser.parse(
            sender = "AD-HDFCBK-S",
            body = "INR 500.00 debited from A/c XX1234. SMS BLOCK 1234 to 9840909000 if not you"
        )

        assertEquals("DEBIT", parsed.txnType)
        assertEquals(50000L, parsed.amountPaise)
        assertEquals("Hdfcbk", parsed.merchant)
    }

    @Test
    fun extractOtpCode_extractsCodeAcrossCommonIndianFormatsAndIgnoresAmounts() {
        assertEquals(
            "482910",
            SmsParser.extractOtpCode(
                "482910 is your OTP for transaction of Rs. 9,999.00 on Card XX4321."
            )
        )
        assertEquals(
            "654321",
            SmsParser.extractOtpCode(
                "Your OTP for Amazon Pay login is 654321. Valid for 10 mins."
            )
        )
        assertEquals(
            "9012",
            SmsParser.extractOtpCode(
                "Use verification code: 9012 for Card X5631."
            )
        )
        assertNull(
            SmsParser.extractOtpCode(
                "INR 1,151.00 spent on YES BANK Card X5631 @UPI_SWIGGY"
            )
        )
    }

    @Test
    fun parse_handlesIgnoreIfAlreadyPaidCancelledRefundSecurityWarningAndMerchantTime() {
        val reminder = SmsParser.parse(
            "AD-AIRTEL-S",
            "Your Airtel bill of Rs. 799.00 is due on 10-Dec-2026. Ignore if already paid."
        )
        assertEquals(null, reminder.txnType)
        assertTrue(reminder.isBillReminder)

        val refund = SmsParser.parse(
            "AD-HDFCBK-S",
            "Your order at Swiggy is cancelled. Refund of Rs. 250.00 credited to card XX1234."
        )
        assertEquals("CREDIT", refund.txnType)
        assertEquals(25000L, refund.amountPaise)

        val securityNotice = SmsParser.parse(
            "AD-SBIINB-S",
            "Dear Customer, never share your OTP or PIN with anyone. Service Ref No 987654 logged."
        )
        assertFalse(securityNotice.isOtp)
        assertNull(SmsParser.extractOtpCode("Never share OTP with anyone. Ref No 987654 registered."))

        val merchantWithTime = SmsParser.parse(
            "AD-ICICIB-S",
            "Spent Rs. 450.00 on Card XX1234 at Amazon at 10 pm on 05-Dec."
        )
        assertEquals("Amazon", merchantWithTime.merchant)

        val onlyTimeAfterAt = SmsParser.parse(
            "AD-ICICIB-S",
            "Spent Rs. 450.00 on Card XX1234 at 10:30 PM on 05-Dec."
        )
        assertEquals("Icicib", onlyTimeAfterAt.merchant)
    }
}
