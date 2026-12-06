package com.example.androidsmsapp

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.provider.Telephony
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class MessageCategoryFilter(val label: String) {
    ALL("All"),
    UNREAD("Unread"),
    TRANSACTIONS("Transactions"),
    OTPS("OTPs"),
    PROMOS("Promos")
}

enum class InsightsTimeframe(val label: String) {
    THIS_MONTH("This Month"),
    LAST_3_MONTHS("Last 3 Months"),
    ALL_TIME("All Time")
}

data class SyncProgress(
    val scanned: Int,
    val total: Int
)

data class IndexedSearchHit(
    val id: Long,
    val threadId: Long,
    val sender: String,
    val body: String,
    val snippet: String,
    val timestamp: Long,
    val traiCategory: String?,
    val isOtp: Boolean,
    val txnType: String?,
    val amountPaise: Long?,
    val paymentRail: String?,
    val merchant: String?
)

data class RailSpend(
    val paymentRail: String,
    val totalPaise: Long,
    val count: Int
)

data class MerchantSpend(
    val merchant: String,
    val totalPaise: Long,
    val count: Int
)

data class SpendOverview(
    val totalDebitPaise: Long,
    val totalCreditPaise: Long,
    val byRail: List<RailSpend>,
    val topMerchants: List<MerchantSpend>,
    val previousPeriodDebitPaise: Long? = null
)

data class HygieneCleanupSummary(
    val expiredOtpCount: Int = 0,
    val mutedPromoCount: Int = 0,
    val expiredOtpPreviews: List<String> = emptyList()
)

data class SpammerSummary(
    val sender: String,
    val messageCount: Int,
    val isMuted: Boolean
)

data class InboxHygiene(
    val promoCount: Int,
    val transactionalCount: Int,
    val serviceCount: Int,
    val govtCount: Int,
    val topSpammers: List<SpammerSummary>
)

data class RecurringBillItem(
    val title: String,
    val amountPaise: Long?,
    val count: Int,
    val lastTimestamp: Long,
    val isBillReminder: Boolean,
    val dueDate: String?
)

/**
 * Parse-on-write sync pipeline and SQLite query engine for FTS4 search,
 * category filters, and on-device Insights aggregations (API 26+ compatible).
 */
object SmsIndexRepository {

    private const val SYNC_BATCH_SIZE = 500
    private const val KEY_INITIAL_SYNC_DONE = "initial_sync_done"
    private const val KEY_PARSER_VERSION = "parser_version"
    private const val CURRENT_PARSER_VERSION = "3"
    const val SNIPPET_HIGHLIGHT_START = "\u0001"
    const val SNIPPET_HIGHLIGHT_END = "\u0002"
    private val FTS_TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{Nd}_]+")
    private val syncMutex = Mutex()

    suspend fun isInitialSyncDone(context: Context): Boolean = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext false
        val db = SmsIndexDatabase.getInstance(context).readableDatabase
        val synced = db.rawQuery(
            "SELECT value FROM sync_state WHERE key = ?",
            arrayOf(KEY_INITIAL_SYNC_DONE)
        ).use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == "1"
        }
        if (!synced) return@withContext false
        db.rawQuery(
            "SELECT value FROM sync_state WHERE key = ?",
            arrayOf(KEY_PARSER_VERSION)
        ).use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == CURRENT_PARSER_VERSION
        }
    }

    /**
     * Scans Android's Telephony.Sms provider in batches inside explicit SQLite
     * transactions, parses each row once, and reconciles deleted IDs.
     */
    suspend fun syncFromSystemSms(
        context: Context,
        onProgress: (SyncProgress) -> Unit = {}
    ): SyncProgress = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val db = SmsIndexDatabase.getInstance(context).writableDatabase
        val cursor = context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.TYPE
            ),
            null,
            null,
            "${Telephony.Sms._ID} ASC"
        )

        val liveIds = HashSet<Long>()
        var total = 0
        var scanned = 0

        cursor?.use { c ->
            total = c.count
            onProgress(SyncProgress(0, total))

            val idIdx = c.getColumnIndexOrThrow(Telephony.Sms._ID)
            val threadIdx = c.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID)
            val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val typeIdx = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)

            val insertStmt = db.compileStatement(
                """
                INSERT OR REPLACE INTO messages (
                    id, thread_id, sender, body, timestamp, is_incoming,
                    trai_category, is_otp, txn_type, amount_paise, payment_rail,
                    merchant, is_bill_reminder, is_recurring, metadata
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            )

            while (!c.isAfterLast) {
                db.beginTransactionNonExclusive()
                try {
                    var batchCount = 0
                    while (batchCount < SYNC_BATCH_SIZE && c.moveToNext()) {
                        val id = c.getLong(idIdx)
                        val threadId = c.getLong(threadIdx)
                        val sender = c.getString(addrIdx) ?: "Unknown"
                        val body = c.getString(bodyIdx) ?: ""
                        val timestamp = c.getLong(dateIdx)
                        val type = c.getInt(typeIdx)
                        val isIncoming = type != Telephony.Sms.MESSAGE_TYPE_SENT

                        liveIds.add(id)
                        val parsed = SmsParser.parse(sender, body, isIncoming)

                        insertStmt.clearBindings()
                        insertStmt.bindLong(1, id)
                        insertStmt.bindLong(2, threadId)
                        insertStmt.bindString(3, sender)
                        insertStmt.bindString(4, body)
                        insertStmt.bindLong(5, timestamp)
                        insertStmt.bindLong(6, if (isIncoming) 1L else 0L)
                        bindNullableString(insertStmt, 7, parsed.traiCategory)
                        insertStmt.bindLong(8, if (parsed.isOtp) 1L else 0L)
                        bindNullableString(insertStmt, 9, parsed.txnType)
                        if (parsed.amountPaise != null) {
                            insertStmt.bindLong(10, parsed.amountPaise)
                        } else {
                            insertStmt.bindNull(10)
                        }
                        bindNullableString(insertStmt, 11, parsed.paymentRail)
                        bindNullableString(insertStmt, 12, parsed.merchant)
                        insertStmt.bindLong(13, if (parsed.isBillReminder) 1L else 0L)
                        insertStmt.bindLong(14, if (parsed.isRecurring) 1L else 0L)
                        bindNullableString(insertStmt, 15, parsed.metadataJson)
                        insertStmt.executeInsert()

                        scanned++
                        batchCount++
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                onProgress(SyncProgress(scanned, total))
                if (c.isLast || total == 0) break
            }
        }

        // Reconcile messages deleted from Telephony.Sms outside the index
        reconcileDeletedIds(db, liveIds)

        val syncValues = ContentValues().apply {
            put("key", KEY_INITIAL_SYNC_DONE)
            put("value", "1")
        }
        db.insertWithOnConflict("sync_state", null, syncValues, SQLiteDatabase.CONFLICT_REPLACE)

        val versionValues = ContentValues().apply {
            put("key", KEY_PARSER_VERSION)
            put("value", CURRENT_PARSER_VERSION)
        }
        db.insertWithOnConflict("sync_state", null, versionValues, SQLiteDatabase.CONFLICT_REPLACE)

        SyncProgress(scanned, total)
        }
    }

    private fun reconcileDeletedIds(db: SQLiteDatabase, liveIds: Set<Long>) {
        val staleIds = mutableListOf<Long>()
        db.rawQuery("SELECT id FROM messages", null).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                if (!liveIds.contains(id)) {
                    staleIds.add(id)
                }
            }
        }
        if (staleIds.isEmpty()) return

        db.beginTransactionNonExclusive()
        try {
            val deleteStmt = db.compileStatement("DELETE FROM messages WHERE id = ?")
            for (id in staleIds) {
                deleteStmt.bindLong(1, id)
                deleteStmt.executeUpdateDelete()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    suspend fun indexMessage(
        context: Context,
        id: Long,
        threadId: Long,
        sender: String,
        body: String,
        timestamp: Long,
        isIncoming: Boolean
    ) = withContext(Dispatchers.IO) {
        val parsed = SmsParser.parse(sender, body, isIncoming)
        val db = SmsIndexDatabase.getInstance(context).writableDatabase
        val values = ContentValues().apply {
            put("id", id)
            put("thread_id", threadId)
            put("sender", sender)
            put("body", body)
            put("timestamp", timestamp)
            put("is_incoming", if (isIncoming) 1 else 0)
            put("trai_category", parsed.traiCategory)
            put("is_otp", if (parsed.isOtp) 1 else 0)
            put("txn_type", parsed.txnType)
            if (parsed.amountPaise != null) put("amount_paise", parsed.amountPaise) else putNull("amount_paise")
            put("payment_rail", parsed.paymentRail)
            put("merchant", parsed.merchant)
            put("is_bill_reminder", if (parsed.isBillReminder) 1 else 0)
            put("is_recurring", if (parsed.isRecurring) 1 else 0)
            put("metadata", parsed.metadataJson)
        }
        db.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun deleteMessageFromIndexIfPresent(context: Context, messageId: Long) = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext
        val db = SmsIndexDatabase.getInstance(context).writableDatabase
        db.delete("messages", "id = ?", arrayOf(messageId.toString()))
    }

    suspend fun deleteThreadFromIndexIfPresent(context: Context, threadId: Long) = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext
        val db = SmsIndexDatabase.getInstance(context).writableDatabase
        db.delete("messages", "thread_id = ?", arrayOf(threadId.toString()))
    }

    /**
     * Full-text search across sender, resolved contact names, & body using FTS4 MATCH + snippet(),
     * optionally scoped by category filter chip.
     */
    suspend fun searchMessages(
        context: Context,
        rawQuery: String,
        filter: MessageCategoryFilter = MessageCategoryFilter.ALL,
        limit: Int = 50
    ): List<IndexedSearchHit> = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext emptyList()
        val ftsQuery = buildFtsQuery(rawQuery) ?: return@withContext emptyList()
        val db = SmsIndexDatabase.getInstance(context).readableDatabase

        val filterClause = when (filter) {
            MessageCategoryFilter.ALL, MessageCategoryFilter.UNREAD -> ""
            MessageCategoryFilter.TRANSACTIONS -> "AND m.txn_type IS NOT NULL"
            MessageCategoryFilter.OTPS -> "AND m.is_otp = 1"
            MessageCategoryFilter.PROMOS -> "AND m.trai_category = 'P'"
        }

        val hitsById = LinkedHashMap<Long, IndexedSearchHit>()
        val sql = """
            SELECT
                m.id,
                m.thread_id,
                m.sender,
                m.body,
                snippet(messages_fts, '$SNIPPET_HIGHLIGHT_START', '$SNIPPET_HIGHLIGHT_END', '…', -1, 14) AS match_snippet,
                m.timestamp,
                m.trai_category,
                m.is_otp,
                m.txn_type,
                m.amount_paise,
                m.payment_rail,
                m.merchant
            FROM messages_fts
            JOIN messages m ON messages_fts.docid = m.id
            WHERE messages_fts MATCH ?
            $filterClause
            ORDER BY m.timestamp DESC
            LIMIT ?
        """.trimIndent()

        db.rawQuery(sql, arrayOf(ftsQuery, limit.toString())).use { c ->
            while (c.moveToNext()) {
                val hit = readSearchHit(c)
                hitsById[hit.id] = hit
            }
        }

        val matchingContactNumbers = findNumbersMatchingContactName(context, rawQuery)
        if (matchingContactNumbers.isNotEmpty()) {
            val matchingSenders = mutableListOf<String>()
            db.rawQuery("SELECT DISTINCT sender FROM messages", null).use { c ->
                while (c.moveToNext()) {
                    val sender = c.getString(0) ?: continue
                    if (matchingContactNumbers.any { num ->
                            sender.equals(num, ignoreCase = true) || areEquivalentPhoneNumbers(sender, num)
                        }
                    ) {
                        matchingSenders.add(sender)
                    }
                }
            }
            if (matchingSenders.isNotEmpty()) {
                val placeholders = matchingSenders.joinToString(",") { "?" }
                val contactSql = """
                    SELECT
                        m.id, m.thread_id, m.sender, m.body, m.body AS match_snippet, m.timestamp,
                        m.trai_category, m.is_otp, m.txn_type, m.amount_paise, m.payment_rail, m.merchant
                    FROM messages m
                    WHERE m.sender IN ($placeholders)
                    $filterClause
                    ORDER BY m.timestamp DESC
                    LIMIT ?
                """.trimIndent()
                val args = (matchingSenders + limit.toString()).toTypedArray()
                db.rawQuery(contactSql, args).use { c ->
                    while (c.moveToNext()) {
                        val hit = readSearchHit(c)
                        hitsById.putIfAbsent(hit.id, hit)
                    }
                }
            }
        }

        hitsById.values
            .sortedByDescending { it.timestamp }
            .take(limit)
    }

    suspend fun getThreadIdsForFilter(
        context: Context,
        filter: MessageCategoryFilter
    ): Set<Long>? = withContext(Dispatchers.IO) {
        if (filter == MessageCategoryFilter.ALL || filter == MessageCategoryFilter.UNREAD) return@withContext null
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext emptySet()
        val db = SmsIndexDatabase.getInstance(context).readableDatabase
        val whereClause = when (filter) {
            MessageCategoryFilter.ALL, MessageCategoryFilter.UNREAD -> return@withContext null
            MessageCategoryFilter.TRANSACTIONS -> "txn_type IS NOT NULL"
            MessageCategoryFilter.OTPS -> "is_otp = 1"
            MessageCategoryFilter.PROMOS -> "trai_category = 'P'"
        }
        val ids = HashSet<Long>()
        db.rawQuery("SELECT DISTINCT thread_id FROM messages WHERE $whereClause", null).use { c ->
            while (c.moveToNext()) {
                ids.add(c.getLong(0))
            }
        }
        ids
    }

    suspend fun getSpendOverview(
        context: Context,
        sinceTimestampMs: Long,
        previousSinceTimestampMs: Long? = null,
        previousEndTimestampMs: Long = sinceTimestampMs
    ): SpendOverview = withContext(Dispatchers.IO) {
        val db = SmsIndexDatabase.getInstance(context).readableDatabase

        var totalDebit = 0L
        var totalCredit = 0L
        db.rawQuery(
            """
            SELECT
                COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' THEN amount_paise ELSE 0 END), 0),
                COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount_paise ELSE 0 END), 0)
            FROM messages
            WHERE txn_type IS NOT NULL AND timestamp >= ?
            """.trimIndent(),
            arrayOf(sinceTimestampMs.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                totalDebit = c.getLong(0)
                totalCredit = c.getLong(1)
            }
        }

        val previousDebit = if (previousSinceTimestampMs != null) {
            db.rawQuery(
                """
                SELECT COALESCE(SUM(amount_paise), 0)
                FROM messages
                WHERE txn_type = 'DEBIT' AND timestamp >= ? AND timestamp < ?
                """.trimIndent(),
                arrayOf(previousSinceTimestampMs.toString(), previousEndTimestampMs.toString())
            ).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
        } else {
            null
        }

        val byRail = mutableListOf<RailSpend>()
        db.rawQuery(
            """
            SELECT
                COALESCE(payment_rail, 'OTHER') AS rail,
                COALESCE(SUM(amount_paise), 0) AS total_paise,
                COUNT(*) AS cnt
            FROM messages
            WHERE txn_type = 'DEBIT' AND timestamp >= ?
            GROUP BY rail
            ORDER BY total_paise DESC
            """.trimIndent(),
            arrayOf(sinceTimestampMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                byRail.add(RailSpend(c.getString(0), c.getLong(1), c.getInt(2)))
            }
        }

        val topMerchants = mutableListOf<MerchantSpend>()
        db.rawQuery(
            """
            SELECT
                merchant,
                COALESCE(SUM(amount_paise), 0) AS total_paise,
                COUNT(*) AS cnt
            FROM messages
            WHERE txn_type = 'DEBIT' AND merchant IS NOT NULL AND timestamp >= ?
            GROUP BY merchant
            ORDER BY total_paise DESC
            LIMIT 3
            """.trimIndent(),
            arrayOf(sinceTimestampMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                topMerchants.add(MerchantSpend(c.getString(0), c.getLong(1), c.getInt(2)))
            }
        }

        SpendOverview(totalDebit, totalCredit, byRail, topMerchants, previousDebit)
    }

    suspend fun getCleanupSummary(
        context: Context,
        otpCutoffMs: Long
    ): HygieneCleanupSummary = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext HygieneCleanupSummary()
        val db = SmsIndexDatabase.getInstance(context).readableDatabase

        val expiredOtps = db.rawQuery(
            "SELECT COUNT(*) FROM messages WHERE is_otp = 1 AND timestamp < ?",
            arrayOf(otpCutoffMs.toString())
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

        val otpPreviews = mutableListOf<String>()
        if (expiredOtps > 0) {
            db.rawQuery(
                """
                SELECT sender, body FROM messages
                WHERE is_otp = 1 AND timestamp < ?
                ORDER BY timestamp DESC
                LIMIT 3
                """.trimIndent(),
                arrayOf(otpCutoffMs.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val sender = c.getString(0)
                    val body = c.getString(1).replace('\n', ' ').trim()
                    val shortBody = if (body.length > 48) "${body.take(48)}…" else body
                    otpPreviews.add("$sender: $shortBody")
                }
            }
        }

        val mutedPromos = db.rawQuery(
            """
            SELECT COUNT(*) FROM messages
            WHERE trai_category = 'P'
              AND UPPER(TRIM(sender)) IN (SELECT sender_key FROM muted_senders)
            """.trimIndent(),
            null
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

        HygieneCleanupSummary(
            expiredOtpCount = expiredOtps,
            mutedPromoCount = mutedPromos,
            expiredOtpPreviews = otpPreviews
        )
    }

    suspend fun deleteExpiredOtps(
        context: Context,
        otpCutoffMs: Long
    ): Int = deleteIndexedMessagesByQuery(
        context = context,
        selectSql = "SELECT id FROM messages WHERE is_otp = 1 AND timestamp < ?",
        args = arrayOf(otpCutoffMs.toString())
    )

    suspend fun deleteMutedSenderPromos(context: Context): Int = deleteIndexedMessagesByQuery(
        context = context,
        selectSql = """
            SELECT id FROM messages
            WHERE trai_category = 'P'
              AND UPPER(TRIM(sender)) IN (SELECT sender_key FROM muted_senders)
        """.trimIndent(),
        args = null
    )

    private suspend fun deleteIndexedMessagesByQuery(
        context: Context,
        selectSql: String,
        args: Array<String>?
    ): Int = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext 0
        val db = SmsIndexDatabase.getInstance(context).writableDatabase
        val targetIds = mutableListOf<Long>()
        db.rawQuery(selectSql, args).use { c ->
            while (c.moveToNext()) {
                targetIds.add(c.getLong(0))
            }
        }
        if (targetIds.isEmpty()) return@withContext 0

        val deletedIds = ArrayList<Long>(targetIds.size)
        for (id in targetIds) {
            val rowsDeleted = try {
                context.contentResolver.delete(
                    Telephony.Sms.CONTENT_URI,
                    "${Telephony.Sms._ID} = ?",
                    arrayOf(id.toString())
                )
            } catch (e: Exception) {
                0
            }
            if (rowsDeleted > 0) {
                deletedIds.add(id)
            }
        }
        if (deletedIds.isEmpty()) return@withContext 0

        db.beginTransactionNonExclusive()
        try {
            val deleteStmt = db.compileStatement("DELETE FROM messages WHERE id = ?")
            for (id in deletedIds) {
                deleteStmt.bindLong(1, id)
                deleteStmt.executeUpdateDelete()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        deletedIds.size
    }

    suspend fun exportTransactionsCsv(
        context: Context,
        sinceTimestampMs: Long
    ): File = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        val rows = mutableListOf<IndexedSearchHit>()
        if (dbFile.exists()) {
            val db = SmsIndexDatabase.getInstance(context).readableDatabase
            val sql = """
                SELECT
                    id, thread_id, sender, body, body AS match_snippet, timestamp,
                    trai_category, is_otp, txn_type, amount_paise, payment_rail, merchant
                FROM messages
                WHERE txn_type IS NOT NULL AND timestamp >= ?
                ORDER BY timestamp DESC
            """.trimIndent()
            db.rawQuery(sql, arrayOf(sinceTimestampMs.toString())).use { c ->
                while (c.moveToNext()) {
                    rows.add(readSearchHit(c))
                }
            }
        }
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(exportDir, "siftms_transactions.csv")
        file.writeText(buildTransactionsCsv(rows))
        file
    }

    internal fun buildTransactionsCsv(rows: List<IndexedSearchHit>): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("Date,Sender,Type,Amount_INR,Rail,Merchant,Message")
        for (hit in rows) {
            val dateStr = dateFormat.format(Date(hit.timestamp))
            val amountStr = hit.amountPaise?.let { paise ->
                val abs = kotlin.math.abs(paise)
                val rupees = abs / 100L
                val rem = (abs % 100L).toInt()
                "${if (paise < 0) "-" else ""}$rupees.${rem.toString().padStart(2, '0')}"
            } ?: ""
            sb.append(csvCell(dateStr)).append(',')
                .append(csvCell(hit.sender)).append(',')
                .append(csvCell(hit.txnType.orEmpty())).append(',')
                .append(csvCell(amountStr)).append(',')
                .append(csvCell(hit.paymentRail.orEmpty())).append(',')
                .append(csvCell(hit.merchant.orEmpty())).append(',')
                .append(csvCell(hit.body))
                .append('\n')
        }
        return sb.toString()
    }

    private fun csvCell(raw: String): String {
        val normalized = raw.replace('\n', ' ').replace('\r', ' ')
        val safe = if (normalized.isNotEmpty() && normalized[0] in charArrayOf('=', '+', '-', '@')) {
            "'$normalized"
        } else {
            normalized
        }
        return "\"${safe.replace("\"", "\"\"")}\""
    }

    suspend fun getInboxHygiene(
        context: Context,
        sinceTimestampMs: Long
    ): InboxHygiene = withContext(Dispatchers.IO) {
        val db = SmsIndexDatabase.getInstance(context).readableDatabase

        var promo = 0
        var txn = 0
        var service = 0
        var govt = 0
        db.rawQuery(
            """
            SELECT
                COALESCE(SUM(CASE WHEN trai_category = 'P' THEN 1 ELSE 0 END), 0),
                COALESCE(SUM(CASE WHEN trai_category = 'T' THEN 1 ELSE 0 END), 0),
                COALESCE(SUM(CASE WHEN trai_category = 'S' THEN 1 ELSE 0 END), 0),
                COALESCE(SUM(CASE WHEN trai_category = 'G' THEN 1 ELSE 0 END), 0)
            FROM messages
            WHERE trai_category IS NOT NULL AND timestamp >= ?
            """.trimIndent(),
            arrayOf(sinceTimestampMs.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                promo = c.getInt(0)
                txn = c.getInt(1)
                service = c.getInt(2)
                govt = c.getInt(3)
            }
        }

        val mutedKeys = HashSet<String>()
        db.rawQuery("SELECT sender_key FROM muted_senders", null).use { c ->
            while (c.moveToNext()) mutedKeys.add(c.getString(0))
        }

        val topSpammers = mutableListOf<SpammerSummary>()
        db.rawQuery(
            """
            SELECT sender, COUNT(*) AS cnt
            FROM messages
            WHERE trai_category = 'P' AND timestamp >= ?
            GROUP BY sender
            ORDER BY cnt DESC
            LIMIT 5
            """.trimIndent(),
            arrayOf(sinceTimestampMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val sender = c.getString(0)
                topSpammers.add(
                    SpammerSummary(
                        sender = sender,
                        messageCount = c.getInt(1),
                        isMuted = mutedKeys.contains(normalizeSenderKey(sender))
                    )
                )
            }
        }

        InboxHygiene(promo, txn, service, govt, topSpammers)
    }

    suspend fun getRecurringAndBills(
        context: Context,
        sinceTimestampMs: Long
    ): List<RecurringBillItem> = withContext(Dispatchers.IO) {
        val db = SmsIndexDatabase.getInstance(context).readableDatabase
        val items = mutableListOf<RecurringBillItem>()

        // 1. Explicit bill reminders and recurring mandate/EMI executions (using latest row values)
        val grouped = LinkedHashMap<String, RecurringBillAccumulator>()
        db.rawQuery(
            """
            SELECT
                COALESCE(merchant, sender) AS title,
                amount_paise,
                timestamp,
                is_bill_reminder,
                metadata
            FROM messages
            WHERE (is_bill_reminder = 1 OR is_recurring = 1) AND timestamp >= ?
            ORDER BY timestamp DESC, id DESC
            """.trimIndent(),
            arrayOf(sinceTimestampMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val title = c.getString(0)
                val amount = if (c.isNull(1)) null else c.getLong(1)
                val ts = c.getLong(2)
                val isBill = c.getInt(3) == 1
                val dueDate = extractDueDate(c.getString(4))

                val acc = grouped[title]
                if (acc == null) {
                    grouped[title] = RecurringBillAccumulator(
                        title = title,
                        latestAmountPaise = amount,
                        count = 1,
                        lastTimestamp = ts,
                        hasBillReminder = isBill,
                        latestDueDate = dueDate
                    )
                } else {
                    acc.count++
                    if (acc.latestAmountPaise == null && amount != null) acc.latestAmountPaise = amount
                    if (isBill) acc.hasBillReminder = true
                    if (acc.latestDueDate == null && dueDate != null) acc.latestDueDate = dueDate
                }
            }
        }

        val seenTitles = HashSet<String>()
        grouped.values.take(10).forEach { acc ->
            seenTitles.add(acc.title)
            items.add(
                RecurringBillItem(
                    title = acc.title,
                    amountPaise = acc.latestAmountPaise,
                    count = acc.count,
                    lastTimestamp = acc.lastTimestamp,
                    isBillReminder = acc.hasBillReminder,
                    dueDate = acc.latestDueDate
                )
            )
        }

        // 2. Repeated identical-amount debits across >= 2 occurrences (apply limit after seenTitles filter)
        var addedRepeated = 0
        db.rawQuery(
            """
            SELECT
                COALESCE(merchant, sender) AS title,
                amount_paise,
                COUNT(*) AS cnt,
                MAX(timestamp) AS last_ts
            FROM messages
            WHERE txn_type = 'DEBIT' AND amount_paise IS NOT NULL AND timestamp >= ?
            GROUP BY title, amount_paise
            HAVING cnt >= 2
            ORDER BY last_ts DESC
            LIMIT 25
            """.trimIndent(),
            arrayOf(sinceTimestampMs.toString())
        ).use { repeatedCursor ->
            while (repeatedCursor.moveToNext() && addedRepeated < 10) {
                val title = repeatedCursor.getString(0)
                if (seenTitles.contains(title)) continue
                seenTitles.add(title)
                addedRepeated++
                items.add(
                    RecurringBillItem(
                        title = title,
                        amountPaise = repeatedCursor.getLong(1),
                        count = repeatedCursor.getInt(2),
                        lastTimestamp = repeatedCursor.getLong(3),
                        isBillReminder = false,
                        dueDate = null
                    )
                )
            }
        }
        items
    }

    private data class RecurringBillAccumulator(
        val title: String,
        var latestAmountPaise: Long?,
        var count: Int,
        val lastTimestamp: Long,
        var hasBillReminder: Boolean,
        var latestDueDate: String?
    )

    suspend fun getMessagesByMerchant(
        context: Context,
        merchant: String,
        sinceTimestampMs: Long = 0L
    ): List<IndexedSearchHit> = queryDrillDown(
        context,
        "merchant = ? AND txn_type = 'DEBIT' AND timestamp >= ?",
        arrayOf(merchant, sinceTimestampMs.toString())
    )

    suspend fun getMessagesByRail(
        context: Context,
        rail: String,
        sinceTimestampMs: Long = 0L
    ): List<IndexedSearchHit> = if (rail == "OTHER") {
        queryDrillDown(
            context,
            "payment_rail IS NULL AND txn_type = 'DEBIT' AND timestamp >= ?",
            arrayOf(sinceTimestampMs.toString())
        )
    } else {
        queryDrillDown(
            context,
            "payment_rail = ? AND txn_type = 'DEBIT' AND timestamp >= ?",
            arrayOf(rail, sinceTimestampMs.toString())
        )
    }

    suspend fun getMessagesBySender(
        context: Context,
        sender: String,
        sinceTimestampMs: Long = 0L
    ): List<IndexedSearchHit> = queryDrillDown(
        context,
        "sender = ? AND timestamp >= ?",
        arrayOf(sender, sinceTimestampMs.toString())
    )

    suspend fun getMessagesByTraiCategory(
        context: Context,
        traiCategory: String,
        sinceTimestampMs: Long = 0L
    ): List<IndexedSearchHit> = queryDrillDown(
        context,
        "trai_category = ? AND timestamp >= ?",
        arrayOf(traiCategory, sinceTimestampMs.toString())
    )

    suspend fun getMessagesByTxnType(
        context: Context,
        txnType: String,
        sinceTimestampMs: Long = 0L
    ): List<IndexedSearchHit> = queryDrillDown(
        context,
        "txn_type = ? AND timestamp >= ?",
        arrayOf(txnType, sinceTimestampMs.toString())
    )

    suspend fun getMessagesByRecurringTitle(
        context: Context,
        title: String,
        sinceTimestampMs: Long = 0L
    ): List<IndexedSearchHit> = queryDrillDown(
        context,
        "(merchant = ? OR sender = ?) AND timestamp >= ?",
        arrayOf(title, title, sinceTimestampMs.toString())
    )

    fun computeSinceTimestampMs(
        timeframe: InsightsTimeframe,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        if (timeframe == InsightsTimeframe.ALL_TIME) return 0L
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeframe == InsightsTimeframe.LAST_3_MONTHS) {
                add(Calendar.MONTH, -2)
            }
        }
        return cal.timeInMillis
    }

    fun computePreviousPeriodWindowMs(
        timeframe: InsightsTimeframe,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Long, Long>? {
        val currentStart = computeSinceTimestampMs(timeframe, nowMs)
        val elapsedMs = (nowMs - currentStart).coerceAtLeast(0L)
        val cal = Calendar.getInstance().apply {
            timeInMillis = currentStart
        }
        return when (timeframe) {
            InsightsTimeframe.THIS_MONTH -> {
                cal.add(Calendar.MONTH, -1)
                val prevStart = cal.timeInMillis
                val prevEnd = minOf(currentStart, prevStart + elapsedMs)
                prevStart to prevEnd
            }
            InsightsTimeframe.LAST_3_MONTHS -> {
                cal.add(Calendar.MONTH, -3)
                val prevStart = cal.timeInMillis
                val prevEnd = minOf(currentStart, prevStart + elapsedMs)
                prevStart to prevEnd
            }
            InsightsTimeframe.ALL_TIME -> null
        }
    }

    fun formatPaiseToInr(amountPaise: Long): String {
        val absPaise = kotlin.math.abs(amountPaise)
        val rupees = absPaise / 100L
        val remPaise = (absPaise % 100L).toInt()
        val formattedRupees = formatIndianGrouping(rupees)
        val sign = if (amountPaise < 0) "-" else ""
        return if (remPaise == 0) {
            "${sign}₹$formattedRupees"
        } else {
            "${sign}₹$formattedRupees.${remPaise.toString().padStart(2, '0')}"
        }
    }

    private fun formatIndianGrouping(number: Long): String {
        val str = number.toString()
        if (str.length <= 3) return str
        val lastThree = str.takeLast(3)
        val rest = str.dropLast(3)
        val groupedRest = StringBuilder()
        var count = 0
        for (i in rest.length - 1 downTo 0) {
            groupedRest.append(rest[i])
            count++
            if (count % 2 == 0 && i > 0) {
                groupedRest.append(',')
            }
        }
        return "${groupedRest.reverse()},$lastThree"
    }

    private suspend fun queryDrillDown(
        context: Context,
        whereClause: String,
        args: Array<String>
    ): List<IndexedSearchHit> = withContext(Dispatchers.IO) {
        val db = SmsIndexDatabase.getInstance(context).readableDatabase
        val sql = """
            SELECT
                id, thread_id, sender, body, body AS match_snippet, timestamp,
                trai_category, is_otp, txn_type, amount_paise, payment_rail, merchant
            FROM messages
            WHERE $whereClause
            ORDER BY timestamp DESC
            LIMIT 200
        """.trimIndent()
        val list = mutableListOf<IndexedSearchHit>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                list.add(readSearchHit(c))
            }
        }
        list
    }

    suspend fun muteSender(context: Context, sender: String) = withContext(Dispatchers.IO) {
        val db = SmsIndexDatabase.getInstance(context).writableDatabase
        val values = ContentValues().apply {
            put("sender_key", normalizeSenderKey(sender))
            put("display_sender", sender)
            put("muted_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("muted_senders", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun unmuteSender(context: Context, sender: String) = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext
        val db = SmsIndexDatabase.getInstance(context).writableDatabase
        db.delete("muted_senders", "sender_key = ?", arrayOf(normalizeSenderKey(sender)))
    }

    suspend fun isSenderMuted(context: Context, sender: String): Boolean = withContext(Dispatchers.IO) {
        val dbFile = context.applicationContext.getDatabasePath(SmsIndexDatabase.DATABASE_NAME)
        if (!dbFile.exists()) return@withContext false
        val db = SmsIndexDatabase.getInstance(context).readableDatabase
        db.rawQuery(
            "SELECT 1 FROM muted_senders WHERE sender_key = ? LIMIT 1",
            arrayOf(normalizeSenderKey(sender))
        ).use { it.moveToFirst() }
    }

    internal fun buildFtsQuery(rawQuery: String): String? {
        val tokens = rawQuery.trim()
            .split(FTS_TOKEN_SPLIT_REGEX)
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null
        // Lowercase tokens + prefix wildcard prevents FTS4 from interpreting AND/OR/NOT/NEAR as operators
        return tokens.joinToString(" ") { "${it.lowercase(Locale.ROOT)}*" }
    }

    private fun normalizeSenderKey(sender: String): String =
        sender.trim().uppercase(Locale.ROOT)

    private fun extractDueDate(metadataJson: String?): String? {
        if (metadataJson.isNullOrBlank()) return null
        return try {
            val obj = JSONObject(metadataJson)
            if (obj.has("dueDate")) obj.getString("dueDate") else null
        } catch (e: Exception) {
            null
        }
    }

    private fun readSearchHit(c: android.database.Cursor): IndexedSearchHit {
        return IndexedSearchHit(
            id = c.getLong(0),
            threadId = c.getLong(1),
            sender = c.getString(2),
            body = c.getString(3),
            snippet = c.getString(4),
            timestamp = c.getLong(5),
            traiCategory = if (c.isNull(6)) null else c.getString(6),
            isOtp = c.getInt(7) == 1,
            txnType = if (c.isNull(8)) null else c.getString(8),
            amountPaise = if (c.isNull(9)) null else c.getLong(9),
            paymentRail = if (c.isNull(10)) null else c.getString(10),
            merchant = if (c.isNull(11)) null else c.getString(11)
        )
    }

    private fun bindNullableString(
        stmt: android.database.sqlite.SQLiteStatement,
        index: Int,
        value: String?
    ) {
        if (value != null) stmt.bindString(index, value) else stmt.bindNull(index)
    }
}
