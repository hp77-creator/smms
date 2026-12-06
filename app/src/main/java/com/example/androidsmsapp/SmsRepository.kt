package com.example.androidsmsapp

import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.compose.runtime.Immutable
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
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Immutable
data class Conversation(
    val threadId: Long,
    val address: String,
    val snippet: String,
    val contactName: String,
    val timestamp: Long = 0L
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

    private val SIMPLE_THREADS_URI: Uri = Telephony.Threads.CONTENT_URI
        .buildUpon()
        .appendQueryParameter("simple", "true")
        .build()

    private val CANONICAL_ADDRESSES_URI: Uri = Uri.parse("content://mms-sms/canonical-addresses")

    private val messageTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM dd, hh:mm a", Locale.getDefault())

    internal fun formatTimestamp(timestamp: Long): String {
        return Instant.ofEpochMilli(timestamp)
            .atZone(ZoneId.systemDefault())
            .format(messageTimeFormatter)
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
     * Loads one summary entry per conversation thread using the lightweight
     * mms-sms/conversations?simple=true projection when available, falling back
     * to scanning Telephony.Sms only if the device blocks the threads URI.
     */
    suspend fun loadConversations(context: Context): List<Conversation> = withContext(Dispatchers.IO) {
        val rawThreads = querySimpleThreads(context) ?: queryThreadsFromSmsTable(context)
        if (rawThreads.isEmpty()) return@withContext emptyList()

        val contactNames = preloadContactNames(context, rawThreads.map { it.address })
        rawThreads
            .map { thread ->
                thread.copy(contactName = contactNames[thread.address] ?: thread.address)
            }
            .sortedByDescending { it.timestamp }
    }

    private fun querySimpleThreads(context: Context): List<Conversation>? {
        val canonicalMap = loadCanonicalAddresses(context) ?: return null
        val list = mutableListOf<Conversation>()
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
                    val threadId = it.getLong(idIdx)
                    val date = if (dateIdx != -1) it.getLong(dateIdx) else 0L
                    val recipientIds = it.getString(recipientIdx).orEmpty()
                    val address = resolveRecipientAddresses(recipientIds, canonicalMap)
                    val snippet = it.getString(snippetIdx) ?: ""
                    list.add(Conversation(threadId, address, snippet, address, date))
                }
            }
            list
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
        val tokens = recipientIds.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return "Unknown"
        val addresses = tokens.mapNotNull { token ->
            token.toLongOrNull()?.let { canonicalMap[it] }
        }
        return if (addresses.isEmpty()) "Unknown" else addresses.joinToString(", ")
    }

    private fun queryThreadsFromSmsTable(context: Context): List<Conversation> {
        val list = mutableListOf<Conversation>()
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
                    val address = it.getString(addressIndex) ?: "Unknown"
                    val body = it.getString(bodyIndex) ?: ""
                    val date = if (dateIndex != -1) it.getLong(dateIndex) else 0L
                    list.add(Conversation(threadId, address, body, address, date))
                }
            }
        }
        return list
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

    suspend fun sendSms(context: Context, address: String, body: String) = withContext(Dispatchers.IO) {
        val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        smsManager?.sendTextMessage(address, null, body, null, null)

        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
        }
        context.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
    }

    suspend fun insertIncomingSms(
        context: Context,
        address: String,
        body: String,
        timestamp: Long,
        read: Int
    ): Long = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, timestamp)
            put(Telephony.Sms.READ, read)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
        }
        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
        Telephony.Threads.getOrCreateThreadId(context, address)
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
        Telephony.Threads.getOrCreateThreadId(context, address)
    }

    suspend fun deleteConversation(context: Context, threadId: Long) = withContext(Dispatchers.IO) {
        context.contentResolver.delete(
            Telephony.Sms.CONTENT_URI,
            "${Telephony.Sms.THREAD_ID} = ?",
            arrayOf(threadId.toString())
        )
    }

    suspend fun deleteMessage(context: Context, messageId: Long) = withContext(Dispatchers.IO) {
        context.contentResolver.delete(
            Telephony.Sms.CONTENT_URI,
            "${Telephony.Sms._ID} = ?",
            arrayOf(messageId.toString())
        )
    }
}
