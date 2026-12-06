package com.example.androidsmsapp

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Immutable
data class Conversation(
    val threadId: Long,
    val address: String,
    val snippet: String,
    val contactName: String,
    val timestamp: Long = 0L,
    val unreadCount: Int = 0
)

@Immutable
data class SmsSimInfo(
    val subscriptionId: Int,
    val slotIndex: Int,
    val displayName: String,
    val carrierName: String
)

@Immutable
data class ChatMessage(
    val id: Long,
    val body: String,
    val isMe: Boolean,
    val timestamp: Long,
    val formattedTime: String = ""
)

data class MessagePage(
    val messages: List<ChatMessage>,
    val hasMore: Boolean
)

data class InsertedSms(
    val messageId: Long?,
    val threadId: Long
)

/**
 * Tracks the currently visible chat thread so foreground notifications can be
 * suppressed when the user is already viewing that conversation.
 */
object ActiveChatTracker {
    private val _activeThreadId = MutableStateFlow<Long?>(null)
    val activeThreadId: StateFlow<Long?> = _activeThreadId.asStateFlow()

    fun setActiveThread(threadId: Long?) {
        _activeThreadId.value = threadId
    }
}

/**
 * Centralizes SMS, thread, and contact data access off the main thread.
 */
object SmsRepository {

    const val DEFAULT_MESSAGE_PAGE_SIZE = 50
    const val INITIAL_CONVERSATION_PAGE_SIZE = 30
    private const val SNAPSHOT_PREFS = "sms_cold_start_cache"
    private const val SNAPSHOT_KEY = "top_conversations"
    private const val SNAPSHOT_LIMIT = 25
    private const val TAG = "SmsPerf"

    private val SIMPLE_THREADS_URI: Uri = Telephony.Threads.CONTENT_URI
        .buildUpon()
        .appendQueryParameter("simple", "true")
        .build()

    private val CANONICAL_ADDRESSES_URI: Uri = Uri.parse("content://mms-sms/canonical-addresses")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val messageTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM dd, hh:mm a", Locale.getDefault())

    private val sameDayTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("hh:mm a", Locale.getDefault())

    private val sameYearDateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM dd", Locale.getDefault())

    private val fullDateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM/dd/yy", Locale.getDefault())

    internal fun formatTimestamp(timestamp: Long): String {
        return Instant.ofEpochMilli(timestamp)
            .atZone(ZoneId.systemDefault())
            .format(messageTimeFormatter)
    }

    internal fun formatConversationTime(timestamp: Long): String {
        if (timestamp <= 0L) return ""
        val zone = ZoneId.systemDefault()
        val zoned = Instant.ofEpochMilli(timestamp).atZone(zone)
        val msgDate = zoned.toLocalDate()
        val today = LocalDate.now(zone)
        return when {
            msgDate == today -> zoned.format(sameDayTimeFormatter)
            msgDate == today.minusDays(1) -> "Yesterday"
            msgDate.year == today.year -> zoned.format(sameYearDateFormatter)
            else -> zoned.format(fullDateFormatter)
        }
    }

    /**
     * Emits a tick whenever Telephony.Sms or ContactsContract changes, coalescing
     * rapid burst updates via conflate + debounce.
     */
    @OptIn(FlowPreview::class)
    fun observeSmsAndContactChanges(context: Context, debounceMs: Long = 100L): Flow<Unit> {
        val appContext = context.applicationContext
        return callbackFlow {
            val handler = Handler(Looper.getMainLooper())
            val smsObserver = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    trySend(Unit)
                }
            }
            val contactsObserver = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    invalidateContactCache()
                    trySend(Unit)
                }
            }
            val resolver = appContext.contentResolver
            resolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, smsObserver)
            resolver.registerContentObserver(ContactsContract.Contacts.CONTENT_URI, true, contactsObserver)
            awaitClose {
                resolver.unregisterContentObserver(smsObserver)
                resolver.unregisterContentObserver(contactsObserver)
            }
        }
            .conflate()
            .debounce(debounceMs)
    }

    /**
     * Progressive cold-start conversation loader:
     * 1) Emits cached top snapshot immediately if present.
     * 2) Queries up to [INITIAL_CONVERSATION_PAGE_SIZE] threads and emits right away
     *    with cached/phone names, then resolves contact names for those visible rows.
     * 3) If more threads exist, loads the remainder and refreshes the cold-start snapshot.
     */
    fun loadConversationsProgressive(
        context: Context,
        includeCachedSnapshot: Boolean = true,
        initialPageSize: Int = INITIAL_CONVERSATION_PAGE_SIZE
    ): Flow<List<Conversation>> = flow {
        val startMs = SystemClock.elapsedRealtime()
        if (includeCachedSnapshot) {
            val snapshot = readSnapshot(context)
            if (snapshot.isNotEmpty()) {
                emit(snapshot)
            }
        }

        val initialBatch = queryThreads(context, limit = initialPageSize)
        val threadsMs = SystemClock.elapsedRealtime() - startMs

        if (initialBatch.threads.isEmpty()) {
            saveSnapshot(context, emptyList())
            emit(emptyList())
            return@flow
        }

        // Emit first-page threads immediately using already-cached names or phone numbers
        val quickList = initialBatch.threads.map { thread ->
            val cachedName = getCachedContactName(thread.address)
            if (cachedName != null && cachedName != thread.contactName) {
                thread.copy(contactName = cachedName)
            } else {
                thread
            }
        }
        emit(quickList)

        // Resolve contact names and unread counts for the first page in bulk
        val contactsStartMs = SystemClock.elapsedRealtime()
        val initialNames = preloadContactNames(context, quickList.map { it.address })
        val unreadCounts = queryUnreadCountsByThread(context)
        val contactsMs = SystemClock.elapsedRealtime() - contactsStartMs
        val resolvedInitial = quickList.map { thread ->
            thread.copy(
                contactName = initialNames[thread.address] ?: thread.address,
                unreadCount = unreadCounts[thread.threadId] ?: 0
            )
        }
        emit(resolvedInitial)

        val finalConversations = if (initialBatch.hasMore) {
            val fullBatch = queryThreads(context, limit = Int.MAX_VALUE)
            val allNames = preloadContactNames(context, fullBatch.threads.map { it.address })
            fullBatch.threads.map { thread ->
                thread.copy(
                    contactName = allNames[thread.address] ?: thread.address,
                    unreadCount = unreadCounts[thread.threadId] ?: 0
                )
            }
        } else {
            resolvedInitial
        }

        if (initialBatch.hasMore) {
            emit(finalConversations)
        }
        saveSnapshot(context, finalConversations)
        val totalMs = SystemClock.elapsedRealtime() - startMs
        Log.d(TAG, "loadConversationsProgressive: threads=${threadsMs}ms contacts=${contactsMs}ms total=${totalMs}ms count=${finalConversations.size}")
    }.flowOn(Dispatchers.IO)

    /**
     * Loads all conversation summaries in one shot (retained for direct suspend callers).
     */
    suspend fun loadConversations(context: Context): List<Conversation> = withContext(Dispatchers.IO) {
        val startMs = SystemClock.elapsedRealtime()
        val batch = queryThreads(context, limit = Int.MAX_VALUE)
        if (batch.threads.isEmpty()) {
            saveSnapshot(context, emptyList())
            return@withContext emptyList()
        }

        val contactNames = preloadContactNames(context, batch.threads.map { it.address })
        val unreadCounts = queryUnreadCountsByThread(context)
        val result = batch.threads.map { thread ->
            thread.copy(
                contactName = contactNames[thread.address] ?: thread.address,
                unreadCount = unreadCounts[thread.threadId] ?: 0
            )
        }
        saveSnapshot(context, result)
        Log.d(TAG, "loadConversations: ${SystemClock.elapsedRealtime() - startMs}ms count=${result.size}")
        result
    }

    private fun queryUnreadCountsByThread(context: Context): Map<Long, Int> {
        val counts = HashMap<Long, Int>()
        try {
            val cursor = context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID),
                "${Telephony.Sms.READ} = 0",
                null,
                null
            ) ?: return counts

            cursor.use {
                val threadIdx = it.getColumnIndex(Telephony.Sms.THREAD_ID)
                if (threadIdx == -1) return counts
                while (it.moveToNext()) {
                    val threadId = it.getLong(threadIdx)
                    counts[threadId] = (counts[threadId] ?: 0) + 1
                }
            }
        } catch (e: Exception) {
            // Best-effort unread badge counts
        }
        return counts
    }

    private data class ThreadBatch(
        val threads: List<Conversation>,
        val hasMore: Boolean
    )

    private fun queryThreads(context: Context, limit: Int): ThreadBatch {
        val simpleResult = querySimpleThreads(context, limit)
        if (simpleResult != null) {
            return ThreadBatch(
                threads = simpleResult.threads.sortedByDescending { it.timestamp },
                hasMore = simpleResult.hasMore
            )
        }
        val fallbackResult = queryThreadsFromSmsTable(context, limit)
        return ThreadBatch(
            threads = fallbackResult.threads.sortedByDescending { it.timestamp },
            hasMore = fallbackResult.hasMore
        )
    }

    private fun querySimpleThreads(context: Context, limit: Int): ThreadBatch? {
        val canonicalMap = loadCanonicalAddresses(context) ?: return null
        val list = mutableListOf<Conversation>()
        var hasMore = false
        return try {
            val cursor = context.contentResolver.query(
                SIMPLE_THREADS_URI,
                arrayOf("_id", "date", "recipient_ids", "snippet"),
                null,
                null,
                "date DESC"
            ) ?: return null

            cursor.use {
                val idIdx = it.getColumnIndex("_id")
                val dateIdx = it.getColumnIndex("date")
                val recipientIdx = it.getColumnIndex("recipient_ids")
                val snippetIdx = it.getColumnIndex("snippet")
                if (idIdx == -1 || recipientIdx == -1 || snippetIdx == -1) return null

                while (it.moveToNext()) {
                    if (list.size >= limit) {
                        hasMore = true
                        break
                    }
                    val threadId = it.getLong(idIdx)
                    val date = if (dateIdx != -1) it.getLong(dateIdx) else 0L
                    val recipientIds = it.getString(recipientIdx).orEmpty()
                    val address = resolveRecipientAddresses(recipientIds, canonicalMap)
                    val snippet = it.getString(snippetIdx) ?: ""
                    list.add(Conversation(threadId, address, snippet, address, date))
                }
            }
            ThreadBatch(list, hasMore)
        } catch (e: Exception) {
            null
        }
    }

    private fun loadCanonicalAddresses(context: Context): Map<Long, String>? {
        return try {
            val cursor = context.contentResolver.query(
                CANONICAL_ADDRESSES_URI,
                arrayOf("_id", "address"),
                null,
                null,
                null
            ) ?: return null

            val map = HashMap<Long, String>()
            cursor.use {
                val idIdx = it.getColumnIndex("_id")
                val addrIdx = it.getColumnIndex("address")
                if (idIdx == -1 || addrIdx == -1) return null
                while (it.moveToNext()) {
                    val id = it.getLong(idIdx)
                    val addr = it.getString(addrIdx) ?: "Unknown"
                    map[id] = addr
                }
            }
            map
        } catch (e: Exception) {
            null
        }
    }

    private fun resolveRecipientAddresses(
        recipientIds: String,
        canonicalMap: Map<Long, String>
    ): String {
        val trimmed = recipientIds.trim()
        if (trimmed.isEmpty()) return "Unknown"
        if (!trimmed.contains(' ')) {
            return trimmed.toLongOrNull()?.let { canonicalMap[it] } ?: "Unknown"
        }
        val addresses = trimmed.split(WHITESPACE_REGEX)
            .mapNotNull { token -> token.toLongOrNull()?.let { canonicalMap[it] } }
        return if (addresses.isEmpty()) "Unknown" else addresses.joinToString(", ")
    }

    private fun queryThreadsFromSmsTable(context: Context, limit: Int): ThreadBatch {
        val list = mutableListOf<Conversation>()
        var hasMore = false
        val cursor = context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            null,
            null,
            Telephony.Sms.DEFAULT_SORT_ORDER
        )

        cursor?.use {
            val threadIdIndex = it.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID)
            val addressIndex = it.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val bodyIndex = it.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIndex = it.getColumnIndex(Telephony.Sms.DATE)
            val seenThreads = HashSet<Long>()

            while (it.moveToNext()) {
                val threadId = it.getLong(threadIdIndex)
                if (seenThreads.add(threadId)) {
                    if (list.size >= limit) {
                        hasMore = true
                        break
                    }
                    val address = it.getString(addressIndex) ?: "Unknown"
                    val body = it.getString(bodyIndex) ?: ""
                    val date = if (dateIndex != -1) it.getLong(dateIndex) else 0L
                    list.add(Conversation(threadId, address, body, address, date))
                }
            }
        }
        return ThreadBatch(list, hasMore)
    }

    internal fun readSnapshot(context: Context): List<Conversation> {
        return try {
            val raw = context.applicationContext
                .getSharedPreferences(SNAPSHOT_PREFS, Context.MODE_PRIVATE)
                .getString(SNAPSHOT_KEY, null)
                ?: return emptyList()
            val array = JSONArray(raw)
            val result = ArrayList<Conversation>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                result.add(
                    Conversation(
                        threadId = obj.getLong("t"),
                        address = obj.getString("a"),
                        snippet = obj.getString("s"),
                        contactName = obj.getString("c"),
                        timestamp = obj.optLong("d", 0L),
                        unreadCount = obj.optInt("u", 0)
                    )
                )
            }
            result
        } catch (e: Exception) {
            emptyList()
        }
    }

    internal fun saveSnapshot(context: Context, conversations: List<Conversation>) {
        try {
            val array = JSONArray()
            val count = minOf(conversations.size, SNAPSHOT_LIMIT)
            for (i in 0 until count) {
                val c = conversations[i]
                array.put(
                    JSONObject().apply {
                        put("t", c.threadId)
                        put("a", c.address)
                        put("s", c.snippet)
                        put("c", c.contactName)
                        put("d", c.timestamp)
                        put("u", c.unreadCount)
                    }
                )
            }
            context.applicationContext
                .getSharedPreferences(SNAPSHOT_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(SNAPSHOT_KEY, array.toString())
                .apply()
        } catch (e: Exception) {
            // Snapshot caching is best-effort
        }
    }

    internal fun clearSnapshot(context: Context) {
        context.applicationContext
            .getSharedPreferences(SNAPSHOT_PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(SNAPSHOT_KEY)
            .apply()
    }

    /**
     * Loads up to [limit] messages for [threadId] ordered newest-first,
     * pre-formatting timestamps off the main thread.
     */
    suspend fun loadMessagesPage(
        context: Context,
        threadId: Long,
        limit: Int = DEFAULT_MESSAGE_PAGE_SIZE
    ): MessagePage = withContext(Dispatchers.IO) {
        val list = mutableListOf<ChatMessage>()
        val cursor = context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.TYPE, Telephony.Sms.DATE),
            "${Telephony.Sms.THREAD_ID} = ?",
            arrayOf(threadId.toString()),
            "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC"
        )

        var hasMore = false
        cursor?.use {
            val idIndex = it.getColumnIndexOrThrow(Telephony.Sms._ID)
            val bodyIndex = it.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val typeIndex = it.getColumnIndexOrThrow(Telephony.Sms.TYPE)
            val dateIndex = it.getColumnIndexOrThrow(Telephony.Sms.DATE)

            while (it.moveToNext()) {
                if (list.size >= limit) {
                    hasMore = true
                    break
                }
                val id = it.getLong(idIndex)
                val body = it.getString(bodyIndex) ?: ""
                val type = it.getInt(typeIndex)
                val date = it.getLong(dateIndex)
                val isMe = type == Telephony.Sms.MESSAGE_TYPE_SENT
                list.add(ChatMessage(id, body, isMe, date, formatTimestamp(date)))
            }
        }
        MessagePage(list, hasMore)
    }

    @SuppressLint("MissingPermission")
    fun getAvailableSims(context: Context): List<SmsSimInfo> {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return emptyList()
        return try {
            val subManager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
            val list = subManager.activeSubscriptionInfoList.orEmpty()
            list.sortedBy { it.simSlotIndex }.map { info ->
                val slotNum = info.simSlotIndex + 1
                val carrier = info.carrierName?.toString()?.takeIf { it.isNotBlank() }
                    ?: info.displayName?.toString()?.takeIf { it.isNotBlank() }
                    ?: "SIM $slotNum"
                SmsSimInfo(
                    subscriptionId = info.subscriptionId,
                    slotIndex = info.simSlotIndex,
                    displayName = "SIM $slotNum",
                    carrierName = carrier
                )
            }
        } catch (e: SecurityException) {
            emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun sendSms(
        context: Context,
        address: String,
        body: String,
        subscriptionId: Int? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val smsManager = resolveSmsManager(context, subscriptionId) ?: return@withContext false
        val targets = parseRecipients(address).ifEmpty { listOf(address.trim()).filter { it.isNotEmpty() } }
        if (targets.isEmpty() || body.isBlank()) return@withContext false

        var anySent = false
        for (recipient in targets) {
            val dispatched = try {
                val parts = if (body.length > 70) {
                    runCatching { smsManager.divideMessage(body) }.getOrNull()
                        ?: if (body.length > 160) ArrayList(body.chunked(153)) else null
                } else {
                    null
                }
                if (parts != null && parts.size > 1) {
                    smsManager.sendMultipartTextMessage(recipient, null, parts, null, null)
                } else {
                    smsManager.sendTextMessage(recipient, null, body, null, null)
                }
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send SMS to $recipient", e)
                false
            }
            if (!dispatched) continue
            anySent = true

            val timestamp = System.currentTimeMillis()
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, recipient)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, timestamp)
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
            }
            val insertedUri = context.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
            if (SmsIndexRepository.isInitialSyncDone(context)) {
                val messageId = insertedUri?.let { runCatching { ContentUris.parseId(it) }.getOrNull() }
                if (messageId != null && messageId > 0L) {
                    val threadId = safeGetOrCreateThreadId(context, recipient)
                    if (threadId != -1L) {
                        SmsIndexRepository.indexMessage(
                            context = context,
                            id = messageId,
                            threadId = threadId,
                            sender = recipient,
                            body = body,
                            timestamp = timestamp,
                            isIncoming = false
                        )
                    }
                }
            }
        }
        anySent
    }

    private fun resolveSmsManager(context: Context, subscriptionId: Int?): SmsManager? {
        return if (subscriptionId != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)?.createForSubscriptionId(subscriptionId)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
        }
    }

    suspend fun insertIncomingSms(
        context: Context,
        address: String,
        body: String,
        timestamp: Long,
        read: Int
    ): InsertedSms = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, timestamp)
            put(Telephony.Sms.READ, read)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
        }
        val insertedUri = context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
        val messageId = insertedUri?.let { runCatching { ContentUris.parseId(it) }.getOrNull() }
        val threadId = safeGetOrCreateThreadId(context, address)
        InsertedSms(messageId = messageId, threadId = threadId)
    }

    suspend fun markThreadAsRead(context: Context, threadId: Long): Int = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(Telephony.Sms.READ, 1)
        }
        context.contentResolver.update(
            Telephony.Sms.Inbox.CONTENT_URI,
            values,
            "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.READ} = 0",
            arrayOf(threadId.toString())
        )
    }

    suspend fun getUnreadInboxMessages(
        context: Context,
        threadId: Long,
        limit: Int = 5
    ): List<ChatMessage> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ChatMessage>()
        val cursor = context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.READ} = 0",
            arrayOf(threadId.toString()),
            "${Telephony.Sms.DATE} ASC, ${Telephony.Sms._ID} ASC"
        )

        cursor?.use {
            val idIdx = it.getColumnIndexOrThrow(Telephony.Sms._ID)
            val bodyIdx = it.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateIdx = it.getColumnIndexOrThrow(Telephony.Sms.DATE)
            while (it.moveToNext()) {
                val id = it.getLong(idIdx)
                val body = it.getString(bodyIdx) ?: ""
                val date = it.getLong(dateIdx)
                list.add(ChatMessage(id, body, isMe = false, timestamp = date, formattedTime = formatTimestamp(date)))
            }
        }
        if (list.size > limit) list.takeLast(limit) else list
    }

    suspend fun getOrCreateThreadId(context: Context, address: String): Long = withContext(Dispatchers.IO) {
        safeGetOrCreateThreadId(context, address)
    }

    private fun safeGetOrCreateThreadId(context: Context, address: String): Long {
        val safeAddr = address.trim().ifEmpty { "Unknown" }
        return try {
            Telephony.Threads.getOrCreateThreadId(context, safeAddr)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to resolve threadId for $safeAddr", e)
            -1L
        }
    }

    suspend fun deleteConversation(context: Context, threadId: Long) = withContext(Dispatchers.IO) {
        context.contentResolver.delete(
            Telephony.Sms.CONTENT_URI,
            "${Telephony.Sms.THREAD_ID} = ?",
            arrayOf(threadId.toString())
        )
        SmsIndexRepository.deleteThreadFromIndexIfPresent(context, threadId)
    }

    suspend fun deleteMessage(context: Context, messageId: Long) = withContext(Dispatchers.IO) {
        context.contentResolver.delete(
            Telephony.Sms.CONTENT_URI,
            "${Telephony.Sms._ID} = ?",
            arrayOf(messageId.toString())
        )
        SmsIndexRepository.deleteMessageFromIndexIfPresent(context, messageId)
    }
}
