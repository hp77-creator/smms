package com.example.androidsmsapp

import java.util.Locale

enum class LinkEntityType {
    URL,
    PHONE
}

data class ParsedLinkEntity(
    val type: LinkEntityType,
    val displayText: String,
    val target: String,
    val host: String? = null,
    val isShortener: Boolean = false,
    val isHttpOnly: Boolean = false,
    val start: Int,
    val end: Int
)

/**
 * Pure-Kotlin extractor for clickable URLs and phone numbers in SMS bodies,
 * plus link safety metadata (destination host, unencrypted HTTP, URL shorteners).
 */
object SmsTextLinks {

    private val SCHEME_URL_REGEX = Regex(
        "https?://[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+",
        RegexOption.IGNORE_CASE
    )

    private val BARE_URL_REGEX = Regex(
        "(?<![A-Za-z0-9@._])(?:www\\.[A-Za-z0-9\\-]+(?:\\.[A-Za-z0-9\\-]+)+|[A-Za-z0-9\\-]{2,}\\.(?:com|in|co\\.in|co\\.uk|org|org\\.in|net|io|ly|me|app|dev|edu|gov|gov\\.in|nic\\.in|ac\\.in|bank\\.in|be|co|ai|bank|info|biz|xyz|shop|live|online)(?:/[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]*)?)",
        RegexOption.IGNORE_CASE
    )

    private val PHONE_CANDIDATE_REGEX = Regex(
        "(?:(?<=^)|(?<=[\\s(:]))(\\+?\\d[\\d\\s\\-().]{5,16}\\d)(?=$|[\\s.,;:!?)])"
    )

    private val NON_PHONE_PREFIX_REGEX = Regex(
        "(?:ref(?:erence)?(?:\\s+no\\.?)?|utr|rrn|txn(?:\\s+id)?|order(?:\\s+id)?|a/c(?:\\s+no\\.?)?|acct|account|card|folio|policy|ticket|awb|id|no\\.?|#)\\s*[:\\-]?\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val DATE_LIKE_REGEX = Regex(
        "^(?:\\d{1,2}[-/]\\d{1,2}[-/]\\d{2,4}|\\d{4}[-/]\\d{1,2}[-/]\\d{1,2})$"
    )

    private val CURRENCY_PREFIX_REGEX = Regex(
        "(?:rs\\.?|inr|₹)\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val SHORTENER_HOSTS = setOf(
        "bit.ly",
        "tinyurl.com",
        "t.co",
        "goo.gl",
        "rb.gy",
        "is.gd",
        "ow.ly",
        "shorturl.at",
        "tiny.cc",
        "cutt.ly",
        "rebrand.ly"
    )

    fun extractEntities(text: String): List<ParsedLinkEntity> {
        if (text.isBlank()) return emptyList()
        val entities = mutableListOf<ParsedLinkEntity>()

        fun overlapsExisting(start: Int, end: Int): Boolean =
            entities.any { start < it.end && end > it.start }

        // 1. Explicit http/https URLs
        for (match in SCHEME_URL_REGEX.findAll(text)) {
            val trimmedEnd = trimTrailingPunctuation(text, match.range.first, match.range.last + 1)
            if (trimmedEnd <= match.range.first) continue
            val raw = text.substring(match.range.first, trimmedEnd)
            val host = extractHost(raw)
            entities.add(
                ParsedLinkEntity(
                    type = LinkEntityType.URL,
                    displayText = raw,
                    target = raw,
                    host = host,
                    isShortener = isShortenerHost(host),
                    isHttpOnly = raw.lowercase(Locale.ROOT).startsWith("http://"),
                    start = match.range.first,
                    end = trimmedEnd
                )
            )
        }

        // 2. Bare web URLs (www.example.com, bit.ly/xyz, hdfcbk.io/abc)
        for (match in BARE_URL_REGEX.findAll(text)) {
            val trimmedEnd = trimTrailingPunctuation(text, match.range.first, match.range.last + 1)
            if (trimmedEnd <= match.range.first) continue
            if (overlapsExisting(match.range.first, trimmedEnd)) continue
            val raw = text.substring(match.range.first, trimmedEnd)
            val normalized = "https://$raw"
            val host = extractHost(normalized)
            entities.add(
                ParsedLinkEntity(
                    type = LinkEntityType.URL,
                    displayText = raw,
                    target = normalized,
                    host = host,
                    isShortener = isShortenerHost(host),
                    isHttpOnly = false,
                    start = match.range.first,
                    end = trimmedEnd
                )
            )
        }

        // 3. Phone / helpline numbers outside URL spans
        for (match in PHONE_CANDIDATE_REGEX.findAll(text)) {
            val group = match.groups[1] ?: continue
            val start = group.range.first
            val end = group.range.last + 1
            if (overlapsExisting(start, end)) continue
            val raw = group.value.trim()
            if (DATE_LIKE_REGEX.matches(raw)) continue
            if (raw.contains('.')) continue
            val prefix = text.substring(0, start)
            if (CURRENCY_PREFIX_REGEX.containsMatchIn(prefix)) continue
            if (NON_PHONE_PREFIX_REGEX.containsMatchIn(prefix)) continue

            val dialNumber = buildString {
                raw.forEachIndexed { idx, ch ->
                    if (ch.isDigit() || (ch == '+' && idx == 0)) append(ch)
                }
            }
            val digitCount = dialNumber.count { it.isDigit() }
            val hasPhoneFormatting = raw.startsWith("+") || raw.contains(' ') || raw.contains('-')
            val looksTollFreeOrLocal = raw.startsWith("1800") || raw.startsWith("1860") || raw.startsWith("0")
            if (digitCount in 7..15 && (digitCount <= 10 || hasPhoneFormatting || looksTollFreeOrLocal)) {
                entities.add(
                    ParsedLinkEntity(
                        type = LinkEntityType.PHONE,
                        displayText = raw,
                        target = dialNumber,
                        start = start,
                        end = end
                    )
                )
            }
        }

        return entities.sortedBy { it.start }
    }

    fun isDialableAddress(address: String): Boolean {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it.isLetter() }) return false
        return trimmed.count { it.isDigit() } >= 3
    }

    internal fun extractHost(url: String): String {
        val withoutScheme = url.substringAfter("://", url)
        val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val hostPort = authority.substringAfter('@')
        return hostPort.substringBefore(':').lowercase(Locale.ROOT)
    }

    private fun isShortenerHost(host: String): Boolean =
        SHORTENER_HOSTS.any { host == it || host.endsWith(".$it") }

    private fun trimTrailingPunctuation(text: String, start: Int, initialEnd: Int): Int {
        var end = initialEnd
        while (end > start) {
            val last = text[end - 1]
            val shouldStrip = when (last) {
                '.', ',', ';', ':', '!', '?', ']' -> true
                ')' -> {
                    val sub = text.substring(start, end)
                    sub.count { it == ')' } > sub.count { it == '(' }
                }
                else -> false
            }
            if (!shouldStrip) break
            end--
        }
        return end
    }
}
