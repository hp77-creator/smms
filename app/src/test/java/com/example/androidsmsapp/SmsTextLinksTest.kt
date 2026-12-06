package com.example.androidsmsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsTextLinksTest {

    @Test
    fun extractEntities_detectsSchemeUrlsBareShortenersAndSafetyFlags() {
        val body = "Track at https://amazon.in/orders?id=123 or http://pay.example.com/login and bit.ly/3xyz!"
        val urls = SmsTextLinks.extractEntities(body).filter { it.type == LinkEntityType.URL }

        assertEquals(3, urls.size)

        assertEquals("https://amazon.in/orders?id=123", urls[0].target)
        assertEquals("amazon.in", urls[0].host)
        assertFalse(urls[0].isHttpOnly)
        assertFalse(urls[0].isShortener)

        assertEquals("http://pay.example.com/login", urls[1].target)
        assertEquals("pay.example.com", urls[1].host)
        assertTrue(urls[1].isHttpOnly)
        assertFalse(urls[1].isShortener)

        assertEquals("bit.ly/3xyz", urls[2].displayText)
        assertEquals("https://bit.ly/3xyz", urls[2].target)
        assertEquals("bit.ly", urls[2].host)
        assertTrue(urls[2].isShortener)
    }

    @Test
    fun extractEntities_ignoresAmountsDatesAndVpasWhileDetectingHelplines() {
        val body = "INR 1,151.00 spent on Card X5631 to swiggy@icici on 05-12-2026. Call 9840909000 or +91 80-4000-1234."
        val entities = SmsTextLinks.extractEntities(body)

        assertEquals(2, entities.size)
        assertTrue(entities.all { it.type == LinkEntityType.PHONE })
        assertEquals("9840909000", entities[0].target)
        assertEquals("+918040001234", entities[1].target)
    }

    @Test
    fun isDialableAddress_distinguishesNumericSendersFromA2pHeaders() {
        assertTrue(SmsTextLinks.isDialableAddress("+919876543210"))
        assertTrue(SmsTextLinks.isDialableAddress("56767"))
        assertFalse(SmsTextLinks.isDialableAddress("JX-YESBNK-S"))
        assertFalse(SmsTextLinks.isDialableAddress("Unknown"))
    }

    @Test
    fun extractEntities_rejectsUtrRefOrderIdsAndDetectsIndianBankAndGovDomains() {
        val body = "Paid Rs. 500. UTR 123456789012, Ref No: 9988776655, Order #1122334455. Visit portal.bank.in or india.gov"
        val entities = SmsTextLinks.extractEntities(body)

        val phoneEntities = entities.filter { it.type == LinkEntityType.PHONE }
        assertTrue("Expected no phone links for UTR/Ref/Order IDs, got $phoneEntities", phoneEntities.isEmpty())

        val urlHosts = entities.filter { it.type == LinkEntityType.URL }.map { it.host }
        assertEquals(listOf("portal.bank.in", "india.gov"), urlHosts)
    }
}
