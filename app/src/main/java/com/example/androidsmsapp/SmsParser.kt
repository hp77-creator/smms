package com.example.androidsmsapp

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

enum class TraiCategory(val code: String) {
    PROMOTIONAL("P"),
    SERVICE("S"),
    TRANSACTIONAL("T"),
    GOVERNMENT("G");

    companion object {
        fun fromCode(code: String?): TraiCategory? =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
    }
}

enum class TxnType {
    DEBIT,
    CREDIT
}

enum class PaymentRail {
    UPI,
    CC,
    DC,
    NETBANKING
}

data class ParsedSms(
    val traiCategory: String? = null,
    val isOtp: Boolean = false,
    val txnType: String? = null,
    val amountPaise: Long? = null,
    val paymentRail: String? = null,
    val merchant: String? = null,
    val isBillReminder: Boolean = false,
    val isRecurring: Boolean = false,
    val metadataJson: String? = null,
    val needsAiClassification: Boolean = false
)

/**
 * Deterministic, zero-dependency parser for Indian A2P headers (-P/-S/-T/-G),
 * OTPs, UPI/Card/Bank transactions, bill reminders, and recurring mandates.
 */
object SmsParser {

    // Indian A2P DLT sender formats like AD-HDFCBK-S, AX-SWIGGY-P, JD-ICICIB-T, VM-MYGOVT-G
    private val TRAI_SUFFIX_REGEX = Regex("^[A-Za-z0-9]{2}-[A-Za-z0-9]{2,12}-([PSTG])$", RegexOption.IGNORE_CASE)
    private val A2P_HEADER_REGEX = Regex("^[A-Za-z]{2}-[A-Za-z0-9]{2,15}(?:-[PSTG])?$", RegexOption.IGNORE_CASE)

    private val OTP_KEYWORD_REGEX = Regex(
        "\\b(?:otp|one[-\\s]?time\\s+password|verification\\s+code|security\\s+code|login\\s+code|mpin|pin\\s+is|passcode|auth\\s+code)\\b",
        RegexOption.IGNORE_CASE
    )
    private val OTP_DIGITS_REGEX = Regex("\\b\\d{4,8}\\b")
    private val OTP_AFTER_KEYWORD_REGEX = Regex(
        "\\b(?:otp|one[-\\s]?time\\s+password|verification\\s+code|security\\s+code|login\\s+code|mpin|passcode|auth\\s+code|pin)\\s*(?:for\\s+[^:\\n]{1,40}?\\s+is|is|[:\\-])\\s*(\\d{4,8})\\b",
        RegexOption.IGNORE_CASE
    )
    private val OTP_BEFORE_KEYWORD_REGEX = Regex(
        "\\b(\\d{4,8})\\s+is\\s+(?:your|the)\\s+(?:otp|one[-\\s]?time\\s+password|verification\\s+code|security\\s+code|login\\s+code|mpin|passcode|auth\\s+code)\\b",
        RegexOption.IGNORE_CASE
    )
    private val OTP_SECURITY_WARNING_REGEX = Regex(
        "\\b(?:never|do\\s+not|don'?t)\\s+(?:ever\\s+)?(?:share|disclose|forward)\\s+(?:this\\s+|your\\s+|the\\s+)?(?:otp|pin|mpin|cvv|passcode|password)\\b[^.!\\n]*",
        RegexOption.IGNORE_CASE
    )
    private val IGNORE_IF_PAID_REGEX = Regex(
        "\\b(?:kindly\\s+|please\\s+)?(?:ignore|disregard)\\s+if\\s+(?:already\\s+)?paid\\b[^.!\\n]*",
        RegexOption.IGNORE_CASE
    )

    private val FAILED_TXN_REGEX = Regex(
        "\\b(?:failed|declined|unsuccessful|rejected|could\\s+not\\s+be\\s+processed|insufficient\\s+(?:funds|balance)|reversed|cancelled|canceled)\\b",
        RegexOption.IGNORE_CASE
    )

    private val BILL_REMINDER_REGEX = Regex(
        "\\b(?:statement\\s+(?:generated|is\\s+ready|due)|total\\s+(?:amount\\s+)?due|min(?:imum)?\\s+(?:amount\\s+)?due|bill\\s+(?:of|is)\\s+due|payment\\s+due|due\\s+(?:on|by|date)|auto[-\\s]?debit\\s+scheduled|upcoming\\s+emi)\\b",
        RegexOption.IGNORE_CASE
    )

    private val RECURRING_REGEX = Regex(
        "\\b(?:emi|e-?mandate|mandate|auto[-\\s]?pay|autopay|auto[-\\s]?debit|nach|standing\\s+instruction|subscription|sip)\\b",
        RegexOption.IGNORE_CASE
    )

    private val DEBIT_VERB_REGEX = Regex(
        "\\b(?:debited|spent|paid|sent|withdrawn|charged|deducted|purchase\\s+of|txn\\s+of|transferred)\\b",
        RegexOption.IGNORE_CASE
    )

    private val CREDIT_VERB_REGEX = Regex(
        "\\b(?:credited|received|deposited|refund(?:ed)?|cashback|reversed\\s+to)\\b",
        RegexOption.IGNORE_CASE
    )

    // Currency amount patterns: Rs. 1,234.50 | Rs 500 | INR 10,000 | ₹499.00
    private val CURRENCY_AMOUNT_REGEX = Regex(
        "(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)",
        RegexOption.IGNORE_CASE
    )

    // Balance / limit phrases to exclude when extracting transaction amount
    private val BALANCE_CONTEXT_REGEX = Regex(
        "(?:avl\\.?\\s*(?:bal(?:ance)?|lmt|limit)|available\\s+(?:bal(?:ance)?|lmt|limit)|total\\s+bal(?:ance)?|closing\\s+bal(?:ance)?|bal\\s*(?:is|:)|credit\\s+limit)\\s*(?:is|:)?\\s*(?:rs\\.?|inr|₹)?\\s*[0-9][0-9,]*(?:\\.\\d{1,2})?",
        RegexOption.IGNORE_CASE
    )

    private val DEBIT_AMOUNT_REGEX = Regex(
        "(?:debited(?:\\s+(?:by|with|for))?|spent|paid|sent|withdrawn|charged|deducted|purchase\\s+of|txn\\s+of|transferred)\\s*(?:by|with|for|of)?\\s*(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)",
        RegexOption.IGNORE_CASE
    )

    private val CREDIT_AMOUNT_REGEX = Regex(
        "(?:credited(?:\\s+(?:by|with|for))?|received|deposited|refund(?:ed)?(?:\\s+of)?|cashback\\s+of)\\s*(?:by|with|for|of)?\\s*(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.\\d{1,2})?)",
        RegexOption.IGNORE_CASE
    )

    private val UPI_VPA_REGEX = Regex(
        "\\b([a-zA-Z0-9.\\-_]{2,}@[a-zA-Z0-9]{2,})\\b"
    )

    private val CARD_LAST4_REGEX = Regex(
        "(?:(?:card|a/c|acct|account)\\s*(?:ending(?:\\s+with)?|no\\.?\\s*|x+|\\*+)|(?:ending(?:\\s+with)?|xx+|\\*+))\\s*(\\d{4})\\b",
        RegexOption.IGNORE_CASE
    )

    private val DUE_DATE_REGEX = Regex(
        "\\b(?:due\\s+(?:on|by|date)\\s*[:\\-]?\\s*)([0-9]{1,2}[-/\\s][A-Za-z0-9]{2,9}(?:[-/\\s][0-9]{2,4})?)",
        RegexOption.IGNORE_CASE
    )

    // Fraud / card-block / dispute disclaimers appended by banks (e.g., "SMS BLKCC 5631 to 9840909000 if not you")
    private val DISPUTE_FOOTER_REGEX = Regex(
        "(?:\\bsms\\s+(?:blk\\w*|block\\w*)\\b.*|\\bif\\s+not\\s+(?:you|done)\\b.*|\\bnot\\s+done\\s+by\\s+you\\b.*|\\bto\\s+(?:report|block|dispute)\\b.*|\\bforward\\s+.*\\bto\\s+\\d{4,12}\\b.*|\\bcall\\s+(?:us\\s+)?(?:on|at)?\\s*\\d[\\d\\s-]{4,}.*)$",
        RegexOption.IGNORE_CASE
    )

    private val MERCHANT_PHRASE_REGEX = Regex(
        "(?:(?:\\bat\\b|\\bto\\b|\\btowards\\b|\\binfo[:\\s]*|\\bmerchant[:\\s]*|\\bpaid\\s+to\\b|\\btransfer\\s+to\\b)\\s+|(?:^|\\s)@)([A-Za-z0-9][A-Za-z0-9 &._*/@-]{1,40}?)(?=\\s+(?:at\\b|on\\b|via\\b|using\\b|through\\b|ref\\b|utr\\b|avl\\b|bal\\b|lmt\\b|not\\s+you\\b|if\\s+not\\b|\\d{2}[-/]\\d{2})|[.,;(]|$)",
        RegexOption.IGNORE_CASE
    )
    private val UPI_RAIL_REGEX = Regex("(?:\\b|@)upi(?:\\b|[_\\-/])", RegexOption.IGNORE_CASE)
    private val CC_RAIL_REGEX = Regex("\\b(?:cc|blkcc)\\b", RegexOption.IGNORE_CASE)
    private val DC_RAIL_REGEX = Regex("\\bdc\\b", RegexOption.IGNORE_CASE)
    private val MERCHANT_PREFIX_STRIP_REGEX = Regex(
        "^(?:@|(?:vpa|upi|imps|neft|rtgs)[_\\-/:\\s]+)+",
        RegexOption.IGNORE_CASE
    )
    private val MASKED_TOKEN_REGEX = Regex("^[x*]+\\d{4}$", RegexOption.IGNORE_CASE)
    private val TIME_EXPR_REGEX = Regex(
        "^\\d{1,2}(?::\\d{2}(?::\\d{2})?)?\\s*(?:am|pm|hrs?)?$",
        RegexOption.IGNORE_CASE
    )
    private val STAR_UNDERSCORE_REGEX = Regex("[*_]+")
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

    private val PROMO_KEYWORD_REGEX = Regex(
        "\\b(?:offer|discount|%\\s*off|flat\\s+off|sale|coupon|promo\\s*code|apply\\s+now|win\\s+|hurry|limited\\s+period|unsubscribe|opt[-\\s]?out)\\b",
        RegexOption.IGNORE_CASE
    )

    private val KNOWN_MERCHANT_ALIASES = mapOf(
        "amzn" to "Amazon",
        "amazon" to "Amazon",
        "amazonpay" to "Amazon Pay",
        "swiggy" to "Swiggy",
        "zomato" to "Zomato",
        "uber" to "Uber",
        "ola" to "Ola",
        "flipkart" to "Flipkart",
        "blinkit" to "Blinkit",
        "zepto" to "Zepto",
        "bigbasket" to "BigBasket",
        "netflix" to "Netflix",
        "spotify" to "Spotify",
        "airtel" to "Airtel",
        "jio" to "Jio",
        "bms" to "BookMyShow",
        "bookmyshow" to "BookMyShow",
        "irctc" to "IRCTC",
        "dmart" to "DMart",
        "nykaa" to "Nykaa",
        "myntra" to "Myntra",
        "phonepe" to "PhonePe",
        "gpay" to "Google Pay",
        "paytm" to "Paytm",
        "cred" to "CRED"
    )

    fun parse(sender: String, body: String, isIncoming: Boolean = true): ParsedSms {
        val trimmedSender = sender.trim()
        val trimmedBody = body.trim()

        val traiCategory = extractTraiCategory(trimmedSender)
        val isA2p = traiCategory != null || A2P_HEADER_REGEX.matches(trimmedSender)
        val isOtp = detectOtp(trimmedBody)
        val cardLast4 = CARD_LAST4_REGEX.find(trimmedBody)?.groupValues?.getOrNull(1)
        val avlBalPaise = extractBalancePaise(trimmedBody)
        val vpa = UPI_VPA_REGEX.find(trimmedBody)?.groupValues?.getOrNull(1)

        // 1. OTPs take precedence so "OTP for txn of Rs 5000" is never logged as spend.
        if (isOtp) {
            return ParsedSms(
                traiCategory = traiCategory,
                isOtp = true,
                metadataJson = buildMetadata(cardLast4 = cardLast4, avlBalPaise = avlBalPaise, vpa = vpa),
                needsAiClassification = false
            )
        }

        // Ignore boilerplate reminders like "Ignore if already paid" when deciding debit/credit verbs.
        val evalBody = IGNORE_IF_PAID_REGEX.replace(trimmedBody, " ").trim()
        val hasDebitVerb = DEBIT_VERB_REGEX.containsMatchIn(evalBody)
        val hasCreditVerb = CREDIT_VERB_REGEX.containsMatchIn(evalBody)

        // 2. Failed/declined transactions should not count toward spend totals unless a credit/refund succeeded.
        if (FAILED_TXN_REGEX.containsMatchIn(evalBody) && !hasCreditVerb) {
            return ParsedSms(
                traiCategory = traiCategory,
                isOtp = false,
                paymentRail = detectPaymentRail(trimmedBody, vpa)?.name,
                merchant = extractMerchant(trimmedBody, vpa, trimmedSender),
                metadataJson = buildMetadata(cardLast4 = cardLast4, avlBalPaise = avlBalPaise, vpa = vpa, failed = true),
                needsAiClassification = false
            )
        }

        val isRecurring = RECURRING_REGEX.containsMatchIn(trimmedBody)
        val isBillReminder = BILL_REMINDER_REGEX.containsMatchIn(trimmedBody)
        val paymentRail = detectPaymentRail(trimmedBody, vpa)
        val dueDate = DUE_DATE_REGEX.find(trimmedBody)?.groupValues?.getOrNull(1)?.trim()

        // 3. Bill/statement reminders: track due amount for Recurring & Bills, not as new debit spend
        // unless it explicitly states an executed debit.
        if (isBillReminder && !hasDebitVerb && !hasCreditVerb) {
            val dueAmountPaise = extractPrimaryAmountPaise(trimmedBody, txnType = null)
            return ParsedSms(
                traiCategory = traiCategory,
                isOtp = false,
                txnType = null,
                amountPaise = dueAmountPaise,
                paymentRail = paymentRail?.name,
                merchant = extractMerchant(trimmedBody, vpa, trimmedSender),
                isBillReminder = true,
                isRecurring = isRecurring || dueAmountPaise != null,
                metadataJson = buildMetadata(
                    cardLast4 = cardLast4,
                    avlBalPaise = avlBalPaise,
                    vpa = vpa,
                    dueDate = dueDate
                ),
                needsAiClassification = false
            )
        }

        // 4. Financial debit / credit transaction
        val txnType = when {
            hasDebitVerb && !hasCreditVerb -> TxnType.DEBIT
            hasCreditVerb && !hasDebitVerb -> TxnType.CREDIT
            hasDebitVerb && hasCreditVerb -> {
                val debitIdx = DEBIT_VERB_REGEX.find(trimmedBody)?.range?.first ?: Int.MAX_VALUE
                val creditIdx = CREDIT_VERB_REGEX.find(trimmedBody)?.range?.first ?: Int.MAX_VALUE
                if (debitIdx <= creditIdx) TxnType.DEBIT else TxnType.CREDIT
            }
            else -> null
        }

        val amountPaise = if (txnType != null) {
            extractPrimaryAmountPaise(trimmedBody, txnType)
        } else {
            null
        }

        if (txnType != null && amountPaise != null) {
            return ParsedSms(
                traiCategory = traiCategory,
                isOtp = false,
                txnType = txnType.name,
                amountPaise = amountPaise,
                paymentRail = paymentRail?.name,
                merchant = extractMerchant(trimmedBody, vpa, trimmedSender),
                isBillReminder = false,
                isRecurring = isRecurring,
                metadataJson = buildMetadata(
                    cardLast4 = cardLast4,
                    avlBalPaise = avlBalPaise,
                    vpa = vpa,
                    dueDate = dueDate
                ),
                needsAiClassification = false
            )
        }

        // 5. Fallback / ambiguous A2P messages (candidates for optional future AICore classification)
        val promoHint = traiCategory == TraiCategory.PROMOTIONAL.code || PROMO_KEYWORD_REGEX.containsMatchIn(trimmedBody)
        val needsAi = isIncoming && isA2p && traiCategory == null && !promoHint
        return ParsedSms(
            traiCategory = traiCategory,
            isOtp = false,
            isBillReminder = isBillReminder,
            isRecurring = isRecurring,
            metadataJson = buildMetadata(cardLast4 = cardLast4, avlBalPaise = avlBalPaise, vpa = vpa),
            needsAiClassification = needsAi
        )
    }

    internal fun extractTraiCategory(sender: String): String? {
        val match = TRAI_SUFFIX_REGEX.matchEntire(sender.trim()) ?: return null
        return match.groupValues[1].uppercase(Locale.ROOT)
    }

    private fun detectOtp(body: String): Boolean {
        val withoutSecurityWarning = OTP_SECURITY_WARNING_REGEX.replace(body, " ")
        return OTP_KEYWORD_REGEX.containsMatchIn(withoutSecurityWarning) &&
            OTP_DIGITS_REGEX.containsMatchIn(withoutSecurityWarning)
    }

    fun extractOtpCode(body: String): String? {
        val withoutSecurityWarning = OTP_SECURITY_WARNING_REGEX.replace(body, " ")
        if (!detectOtp(withoutSecurityWarning)) return null
        val cleaned = CURRENCY_AMOUNT_REGEX.replace(withoutSecurityWarning, " ")
            .let { CARD_LAST4_REGEX.replace(it, " ") }

        OTP_BEFORE_KEYWORD_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.let { return it }
        OTP_AFTER_KEYWORD_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.let { return it }

        val keywordMatch = OTP_KEYWORD_REGEX.find(cleaned) ?: return null
        val anchor = keywordMatch.range.first
        return OTP_DIGITS_REGEX.findAll(cleaned)
            .minByOrNull { kotlin.math.abs(it.range.first - anchor) }
            ?.value
    }

    private fun detectPaymentRail(body: String, vpa: String?): PaymentRail? {
        val lower = body.lowercase(Locale.ROOT)
        return when {
            vpa != null || UPI_RAIL_REGEX.containsMatchIn(body) -> PaymentRail.UPI
            lower.contains("credit card") || CC_RAIL_REGEX.containsMatchIn(lower) -> PaymentRail.CC
            lower.contains("debit card") || DC_RAIL_REGEX.containsMatchIn(lower) ||
                lower.contains("atm") || lower.contains("pos ") -> PaymentRail.DC
            lower.contains("neft") || lower.contains("imps") || lower.contains("rtgs") ||
                lower.contains("netbanking") || lower.contains("net banking") ||
                lower.contains("a/c") || lower.contains("acct") || lower.contains("account") -> PaymentRail.NETBANKING
            else -> null
        }
    }

    private fun extractBalancePaise(body: String): Long? {
        val balMatch = BALANCE_CONTEXT_REGEX.find(body) ?: return null
        val amtMatch = CURRENCY_AMOUNT_REGEX.find(balMatch.value) ?: return null
        return parseRupeesToPaise(amtMatch.groupValues[1])
    }

    private fun extractPrimaryAmountPaise(body: String, txnType: TxnType?): Long? {
        // Prefer amount directly anchored to debit/credit verbs so Avl Bal isn't picked by mistake.
        when (txnType) {
            TxnType.DEBIT -> DEBIT_AMOUNT_REGEX.find(body)?.groupValues?.getOrNull(1)?.let {
                return parseRupeesToPaise(it)
            }
            TxnType.CREDIT -> CREDIT_AMOUNT_REGEX.find(body)?.groupValues?.getOrNull(1)?.let {
                return parseRupeesToPaise(it)
            }
            null -> Unit
        }

        // Strip balance clauses before taking the first currency amount
        val withoutBalance = BALANCE_CONTEXT_REGEX.replace(body, " ")
        val match = CURRENCY_AMOUNT_REGEX.find(withoutBalance) ?: return null
        return parseRupeesToPaise(match.groupValues[1])
    }

    internal fun parseRupeesToPaise(rawAmount: String): Long? {
        val cleaned = rawAmount.replace(",", "").trim()
        if (cleaned.isEmpty()) return null
        return try {
            BigDecimal(cleaned)
                .multiply(BigDecimal(100))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
        } catch (e: Exception) {
            null
        }
    }

    private fun extractMerchant(body: String, vpa: String?, sender: String): String? {
        val sanitizedBody = DISPUTE_FOOTER_REGEX.replace(body, " ").trim()
        for (match in MERCHANT_PHRASE_REGEX.findAll(sanitizedBody)) {
            val rawPhrase = match.groupValues.getOrNull(1)?.trim() ?: continue
            val phraseCandidate = stripMerchantPrefix(rawPhrase)
            if (isPlausibleMerchant(phraseCandidate)) {
                return normalizeMerchant(phraseCandidate)
            }
        }
        if (!vpa.isNullOrBlank()) {
            val handle = stripMerchantPrefix(vpa.substringBefore('@'))
            return findCanonicalMerchantAlias(handle) ?: vpa
        }
        // Fallback to A2P sender code (e.g., AD-HDFCBK-S -> HDFCBK)
        val parts = sender.split('-')
        if (parts.size >= 2 && parts[1].length >= 3) {
            return normalizeMerchant(parts[1])
        }
        return null
    }

    private fun stripMerchantPrefix(raw: String): String =
        MERCHANT_PREFIX_STRIP_REGEX.replace(raw, "").trim()

    private fun isPlausibleMerchant(candidate: String): Boolean {
        if (candidate.isEmpty()) return false
        // Reject pure phone/helpline numbers (e.g. 9840909000, 56767), time tokens ("10 pm"), and masked tokens
        if (!candidate.any { it.isLetter() }) return false
        if (TIME_EXPR_REGEX.matches(candidate)) return false
        val lower = candidate.lowercase(Locale.ROOT)
        if (MASKED_TOKEN_REGEX.matches(lower)) return false
        if (
            lower.startsWith("your ") ||
            lower.startsWith("a/c") ||
            lower.startsWith("acct") ||
            lower.startsWith("card") ||
            lower in setOf("upi", "vpa", "atm", "bank", "you", "sms")
        ) {
            return false
        }
        return true
    }

    private fun findCanonicalMerchantAlias(text: String): String? {
        val lower = text.lowercase(Locale.ROOT)
        for ((alias, canonical) in KNOWN_MERCHANT_ALIASES) {
            if (
                lower == alias ||
                lower.startsWith("$alias ") ||
                lower.startsWith("$alias@") ||
                lower.contains("$alias.")
            ) {
                return canonical
            }
        }
        return null
    }

    internal fun normalizeMerchant(raw: String): String {
        val cleaned = STAR_UNDERSCORE_REGEX.replace(stripMerchantPrefix(raw), " ")
            .let { MULTI_WHITESPACE_REGEX.replace(it, " ") }
            .trim()
        if (cleaned.isEmpty()) return raw
        findCanonicalMerchantAlias(cleaned)?.let { return it }
        return cleaned.split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                if (word.all { it.isUpperCase() } && word.length <= 4) {
                    word
                } else {
                    word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
                }
            }
    }

    private fun buildMetadata(
        cardLast4: String? = null,
        avlBalPaise: Long? = null,
        vpa: String? = null,
        dueDate: String? = null,
        failed: Boolean = false
    ): String? {
        val fields = mutableListOf<String>()
        if (cardLast4 != null) fields.add("\"cardLast4\":\"${escapeJson(cardLast4)}\"")
        if (avlBalPaise != null) fields.add("\"avlBalPaise\":$avlBalPaise")
        if (vpa != null) fields.add("\"vpa\":\"${escapeJson(vpa)}\"")
        if (dueDate != null) fields.add("\"dueDate\":\"${escapeJson(dueDate)}\"")
        if (failed) fields.add("\"failed\":true")
        return if (fields.isEmpty()) null else "{${fields.joinToString(",")}}"
    }

    private fun escapeJson(value: String): String {
        val sb = StringBuilder(value.length)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
