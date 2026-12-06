package com.example.androidsmsapp

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SmsIntentParserTest {

    @Test
    fun parseSmsLaunchIntent_handlesNotificationExtrasFirst() {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            putExtra(NotificationHelper.EXTRA_THREAD_ID, 42L)
            putExtra(NotificationHelper.EXTRA_ADDRESS, "+15551234567")
        }

        val target = parseSmsLaunchIntent(intent)

        assertEquals(SmsLaunchTarget(threadId = 42L, address = "+15551234567"), target)
    }

    @Test
    fun parseSmsLaunchIntent_parsesPhoneAppSendToSmstoUri() {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:%2B1%20555-123-4567"))

        val target = parseSmsLaunchIntent(intent)

        assertEquals(
            SmsLaunchTarget(
                threadId = null,
                address = "+15551234567",
                initialBody = null,
                recipients = listOf("+15551234567")
            ),
            target
        )
    }

    @Test
    fun parseSmsLaunchIntent_parsesActionViewSmsUriWithBodyQuery() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("sms:+15559876543?body=See%20you%20at%205"))

        val target = parseSmsLaunchIntent(intent)

        assertEquals(
            SmsLaunchTarget(
                threadId = null,
                address = "+15559876543",
                initialBody = "See you at 5",
                recipients = listOf("+15559876543")
            ),
            target
        )
    }

    @Test
    fun parseSmsLaunchIntent_fallsBackToAddressAndSmsBodyExtras() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            putExtra("address", "+1 (555) 222-3333")
            putExtra("sms_body", "Shared text")
        }

        val target = parseSmsLaunchIntent(intent)

        assertEquals(
            SmsLaunchTarget(
                threadId = null,
                address = "+15552223333",
                initialBody = "Shared text",
                recipients = listOf("+15552223333")
            ),
            target
        )
    }

    @Test
    fun parseSmsLaunchIntent_fallsBackToExtraPhoneNumberAndExtraText() {
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            putExtra(Intent.EXTRA_PHONE_NUMBER, "555-888-9999")
            putExtra(Intent.EXTRA_TEXT, "Hello!")
        }

        val target = parseSmsLaunchIntent(intent)

        assertEquals(
            SmsLaunchTarget(
                threadId = null,
                address = "5558889999",
                initialBody = "Hello!",
                recipients = listOf("5558889999")
            ),
            target
        )
    }

    @Test
    fun parseSmsLaunchIntent_returnsNullForPlainLauncherIntent() {
        val intent = Intent(Intent.ACTION_MAIN)

        assertNull(parseSmsLaunchIntent(intent))
        assertNull(parseSmsLaunchIntent(null))
    }

    @Test
    fun parseSmsLaunchIntent_supportsBodyOnlyUriPlusSignSpacesAndMultiRecipients() {
        val bodyOnly = Intent(Intent.ACTION_SENDTO, Uri.parse("sms:?body=Hello%20world"))
        assertEquals(
            SmsLaunchTarget(threadId = null, address = null, initialBody = "Hello world", recipients = emptyList()),
            parseSmsLaunchIntent(bodyOnly)
        )

        val plusEncoded = Intent(Intent.ACTION_VIEW, Uri.parse("sms:+15551112222?body=See+you+soon"))
        assertEquals(
            SmsLaunchTarget(
                threadId = null,
                address = "+15551112222",
                initialBody = "See you soon",
                recipients = listOf("+15551112222")
            ),
            parseSmsLaunchIntent(plusEncoded)
        )

        val multiRecipient = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+15551112222,+15553334444?body=Hi"))
        assertEquals(
            SmsLaunchTarget(
                threadId = null,
                address = "+15551112222",
                initialBody = "Hi",
                recipients = listOf("+15551112222", "+15553334444")
            ),
            parseSmsLaunchIntent(multiRecipient)
        )
    }
}
