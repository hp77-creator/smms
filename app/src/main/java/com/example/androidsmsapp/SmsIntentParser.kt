package com.example.androidsmsapp

import android.content.Intent
import android.net.Uri
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class SmsLaunchTarget(
    val threadId: Long? = null,
    val address: String? = null,
    val initialBody: String? = null,
    val recipients: List<String> = emptyList()
)

private val SMS_URI_SCHEMES = setOf("sms", "smsto", "mms", "mmsto")
private val EXTERNAL_SMS_ACTIONS = setOf(Intent.ACTION_SENDTO, Intent.ACTION_VIEW, Intent.ACTION_SEND)

/**
 * Extracts a target chat thread/recipients and optional draft body from either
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

    val recipients = parseRecipients(rawRecipient)
    val address = recipients.firstOrNull()

    val bodyFromQuery = if (hasSmsScheme && rawSsp.contains('?')) {
        parseQueryBody(rawSsp.substringAfter('?'))
    } else {
        null
    }
    val draftBody = bodyFromQuery
        ?.takeIf { it.isNotEmpty() }
        ?: intent.getStringExtra("sms_body")?.takeIf { it.isNotEmpty() }
        ?: intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotEmpty() }

    if (address.isNullOrBlank() && draftBody.isNullOrBlank()) return null

    return SmsLaunchTarget(
        threadId = null,
        address = address,
        initialBody = draftBody,
        recipients = recipients
    )
}

internal fun parseRecipients(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    return raw.split(',', ';')
        .mapNotNull { part ->
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            if (trimmed.any { it.isLetter() }) {
                trimmed
            } else {
                trimmed.replace(Regex("[^0-9+*#]"), "").ifBlank { trimmed }
            }
        }
        .distinct()
}

private fun parseQueryBody(query: String): String? {
    for (param in query.split('&')) {
        val eqIdx = param.indexOf('=')
        if (eqIdx <= 0) continue
        val key = decodeQueryComponent(param.substring(0, eqIdx))
        if (key == "body") {
            return decodeQueryComponent(param.substring(eqIdx + 1))
        }
    }
    return null
}

private fun decodeQueryComponent(raw: String): String {
    return try {
        URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
    } catch (e: IllegalArgumentException) {
        Uri.decode(raw.replace('+', ' '))
    }
}
