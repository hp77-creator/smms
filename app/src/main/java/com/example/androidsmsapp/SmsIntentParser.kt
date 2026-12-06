package com.example.androidsmsapp

import android.content.Intent
import android.net.Uri

data class SmsLaunchTarget(
    val threadId: Long? = null,
    val address: String? = null,
    val initialBody: String? = null
)

private val SMS_URI_SCHEMES = setOf("sms", "smsto", "mms", "mmsto")
private val EXTERNAL_SMS_ACTIONS = setOf(Intent.ACTION_SENDTO, Intent.ACTION_VIEW, Intent.ACTION_SEND)

/**
 * Extracts a target chat thread/recipient and optional draft body from either
 * an internal notification deep link or an external Phone/Contacts/Browser SMS intent.
 */
fun parseSmsLaunchIntent(intent: Intent?): SmsLaunchTarget? {
    if (intent == null) return null

    // 1. Internal notification deep-link extras
    val extraThreadId = intent.getLongExtra(NotificationHelper.EXTRA_THREAD_ID, -1L)
    val extraAddress = intent.getStringExtra(NotificationHelper.EXTRA_ADDRESS)
    if (extraThreadId != -1L && !extraAddress.isNullOrBlank()) {
        return SmsLaunchTarget(threadId = extraThreadId, address = extraAddress)
    }

    // 2. External Phone / Contacts / Browser sms:, smsto:, mms:, mmsto: intents
    val data = intent.data
    val scheme = data?.scheme?.lowercase()
    val hasSmsScheme = scheme in SMS_URI_SCHEMES
    if (intent.action !in EXTERNAL_SMS_ACTIONS && !hasSmsScheme) {
        return null
    }

    val rawSsp = data?.encodedSchemeSpecificPart.orEmpty()
    val decodedRecipientFromUri = if (hasSmsScheme) {
        val rawPath = rawSsp.substringBefore('?').removePrefix("//")
        Uri.decode(rawPath).trim()
    } else {
        ""
    }

    val rawRecipient = decodedRecipientFromUri
        .ifBlank { intent.getStringExtra("address").orEmpty().trim() }
        .ifBlank { intent.getStringExtra(Intent.EXTRA_PHONE_NUMBER).orEmpty().trim() }

    val recipient = sanitizeRecipient(rawRecipient)

    val bodyFromQuery = if (hasSmsScheme && rawSsp.contains('?')) {
        parseQueryBody(rawSsp.substringAfter('?'))
    } else {
        null
    }
    val draftBody = bodyFromQuery
        ?.takeIf { it.isNotEmpty() }
        ?: intent.getStringExtra("sms_body")?.takeIf { it.isNotEmpty() }
        ?: intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotEmpty() }

    if (recipient.isNullOrBlank()) return null

    return SmsLaunchTarget(
        threadId = null,
        address = recipient,
        initialBody = draftBody
    )
}

private fun sanitizeRecipient(raw: String): String? {
    if (raw.isBlank()) return null
    val first = raw.substringBefore(',').substringBefore(';').trim()
    if (first.isEmpty()) return null
    return if (first.any { it.isLetter() }) {
        first
    } else {
        first.replace(Regex("[^0-9+*#]"), "").ifBlank { first }
    }
}

private fun parseQueryBody(query: String): String? {
    for (param in query.split('&')) {
        val eqIdx = param.indexOf('=')
        if (eqIdx <= 0) continue
        val key = Uri.decode(param.substring(0, eqIdx))
        if (key == "body") {
            return Uri.decode(param.substring(eqIdx + 1))
        }
    }
    return null
}
