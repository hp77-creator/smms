package com.example.androidsmsapp

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.PhoneNumberUtils

data class StoredSms(
    val id: Long,
    val threadId: Long,
    val address: String?,
    val body: String?,
    val date: Long,
    val read: Int,
    val type: Int
)

/**
 * In-memory fake TelephonyProvider supporting sms, sms/inbox, sms/sent,
 * mms-sms/threadID, mms-sms/conversations, and mms-sms/canonical-addresses.
 */
class FakeSmsProvider : ContentProvider() {
    private val messages = mutableListOf<StoredSms>()
    private val threadByRecipient = mutableMapOf<String, Long>()
    private val recipientByThread = mutableMapOf<Long, String>()
    private var nextMessageId = 1L
    private var nextThreadId = 100L

    var queryCount: Int = 0
        private set

    fun resetQueryCount() {
        queryCount = 0
    }

    fun seedMessage(
        address: String?,
        body: String?,
        date: Long,
        type: Int,
        read: Int = 1,
        threadId: Long? = null
    ): StoredSms {
        val addr = address ?: "Unknown"
        val resolvedThreadId = if (threadId != null) {
            val normalized = PhoneNumberUtils.normalizeNumber(addr).ifBlank { addr }
            threadByRecipient.putIfAbsent(normalized, threadId)
            recipientByThread.putIfAbsent(threadId, addr)
            if (threadId >= nextThreadId) {
                nextThreadId = threadId + 1
            }
            threadId
        } else {
            getOrCreateThread(addr)
        }
        val sms = StoredSms(
            id = nextMessageId++,
            threadId = resolvedThreadId,
            address = address,
            body = body,
            date = date,
            read = read,
            type = type
        )
        messages.add(sms)
        return sms
    }

    fun allMessages(): List<StoredSms> = messages.toList()

    private fun getOrCreateThread(address: String): Long {
        val normalized = PhoneNumberUtils.normalizeNumber(address).ifBlank { address }
        return threadByRecipient.getOrPut(normalized) {
            val id = nextThreadId++
            recipientByThread[id] = address
            id
        }
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        queryCount++
        val authority = uri.authority
        val path = uri.path.orEmpty()

        if (authority == "mms-sms") {
            if (path.startsWith("/threadID")) {
                val recipient = uri.getQueryParameter("recipient") ?: "Unknown"
                val threadId = getOrCreateThread(recipient)
                return MatrixCursor(arrayOf("_id")).apply {
                    addRow(arrayOf<Any>(threadId))
                }
            }
            if (path.startsWith("/canonical-addresses")) {
                val cols = projection ?: arrayOf("_id", "address")
                val cursor = MatrixCursor(cols)
                recipientByThread.forEach { (threadId, address) ->
                    val row = cols.map { col ->
                        when (col) {
                            "_id" -> threadId
                            "address" -> address
                            else -> null
                        }
                    }.toTypedArray()
                    cursor.addRow(row)
                }
                return cursor
            }
            if (path.startsWith("/conversations")) {
                val simple = uri.getQueryParameter("simple") == "true"
                val latestPerThread = messages
                    .sortedWith(compareByDescending<StoredSms> { it.date }.thenByDescending { it.id })
                    .groupBy { it.threadId }
                val cols = projection ?: if (simple) {
                    arrayOf("_id", "date", "message_count", "recipient_ids", "snippet")
                } else {
                    arrayOf("thread_id", "address", "body", "date")
                }
                val cursor = MatrixCursor(cols)
                latestPerThread.forEach { (threadId, threadMsgs) ->
                    val latest = threadMsgs.first()
                    val row = cols.map { col ->
                        when (col) {
                            "_id", "thread_id" -> threadId
                            "date" -> latest.date
                            "message_count" -> threadMsgs.size
                            "recipient_ids" -> threadId.toString()
                            "snippet", "body" -> latest.body
                            "address" -> latest.address
                            else -> null
                        }
                    }.toTypedArray()
                    cursor.addRow(row)
                }
                return cursor
            }
        }

        if (authority == "sms" && path == "/conversations") {
            val latestPerThread = messages
                .sortedWith(compareByDescending<StoredSms> { it.date }.thenByDescending { it.id })
                .groupBy { it.threadId }
            val cols = projection ?: arrayOf("thread_id", "snippet", "msg_count")
            val cursor = MatrixCursor(cols)
            latestPerThread.forEach { (threadId, threadMsgs) ->
                val latest = threadMsgs.first()
                val row = cols.map { col ->
                    when (col) {
                        "thread_id" -> threadId
                        "snippet" -> latest.body
                        "msg_count" -> threadMsgs.size
                        else -> null
                    }
                }.toTypedArray()
                cursor.addRow(row)
            }
            return cursor
        }

        // Standard sms table query
        var filtered = messages.toList()
        if (!selection.isNullOrBlank()) {
            if (selection.contains(Telephony.Sms.THREAD_ID) && selectionArgs != null && selectionArgs.isNotEmpty()) {
                val targetThread = selectionArgs[0].toLongOrNull()
                filtered = filtered.filter { it.threadId == targetThread }
            } else if (selection.contains(Telephony.Sms._ID) && selectionArgs != null && selectionArgs.isNotEmpty()) {
                val targetId = selectionArgs[0].toLongOrNull()
                filtered = filtered.filter { it.id == targetId }
            }
            if (selection.contains("${Telephony.Sms.READ} = 0")) {
                filtered = filtered.filter { it.read == 0 }
            }
        }
        if (uri.path?.contains("inbox") == true) {
            filtered = filtered.filter { it.type == Telephony.Sms.MESSAGE_TYPE_INBOX }
        } else if (uri.path?.contains("sent") == true) {
            filtered = filtered.filter { it.type == Telephony.Sms.MESSAGE_TYPE_SENT }
        }

        filtered = if (sortOrder?.contains("ASC", ignoreCase = true) == true) {
            filtered.sortedWith(compareBy<StoredSms> { it.date }.thenBy { it.id })
        } else {
            filtered.sortedWith(compareByDescending<StoredSms> { it.date }.thenByDescending { it.id })
        }

        val cols = projection ?: arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.READ,
            Telephony.Sms.TYPE
        )
        val cursor = MatrixCursor(cols)
        for (sms in filtered) {
            val row = cols.map { col ->
                when (col) {
                    Telephony.Sms._ID -> sms.id
                    Telephony.Sms.THREAD_ID -> sms.threadId
                    Telephony.Sms.ADDRESS -> sms.address
                    Telephony.Sms.BODY -> sms.body
                    Telephony.Sms.DATE -> sms.date
                    Telephony.Sms.READ -> sms.read
                    Telephony.Sms.TYPE -> sms.type
                    else -> null
                }
            }.toTypedArray()
            cursor.addRow(row)
        }
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        if (values == null) return null
        val address = values.getAsString(Telephony.Sms.ADDRESS)
        val body = values.getAsString(Telephony.Sms.BODY)
        val date = values.getAsLong(Telephony.Sms.DATE) ?: System.currentTimeMillis()
        val read = values.getAsInteger(Telephony.Sms.READ) ?: 0
        val defaultType = when {
            uri.path?.contains("sent") == true -> Telephony.Sms.MESSAGE_TYPE_SENT
            else -> Telephony.Sms.MESSAGE_TYPE_INBOX
        }
        val type = values.getAsInteger(Telephony.Sms.TYPE) ?: defaultType
        val threadId = values.getAsLong(Telephony.Sms.THREAD_ID)
            ?: getOrCreateThread(address ?: "Unknown")

        val sms = StoredSms(
            id = nextMessageId++,
            threadId = threadId,
            address = address,
            body = body,
            date = date,
            read = read,
            type = type
        )
        messages.add(sms)
        context?.contentResolver?.notifyChange(Telephony.Sms.CONTENT_URI, null)
        return ContentUris.withAppendedId(uri, sms.id)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val before = messages.size
        if (selection == null) {
            messages.clear()
        } else if (selectionArgs != null && selectionArgs.isNotEmpty()) {
            when {
                selection.contains(Telephony.Sms.THREAD_ID) -> {
                    val targetThread = selectionArgs[0].toLongOrNull()
                    messages.removeAll { it.threadId == targetThread }
                }
                selection.contains(Telephony.Sms._ID) -> {
                    val targetId = selectionArgs[0].toLongOrNull()
                    messages.removeAll { it.id == targetId }
                }
            }
        }
        val deleted = before - messages.size
        if (deleted > 0) {
            context?.contentResolver?.notifyChange(Telephony.Sms.CONTENT_URI, null)
        }
        return deleted
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        if (values == null) return 0
        var updated = 0
        val newRead = values.getAsInteger(Telephony.Sms.READ)
        for (i in messages.indices) {
            val sms = messages[i]
            val matches = when {
                selection == null -> true
                selectionArgs != null && selectionArgs.isNotEmpty() && selection.contains(Telephony.Sms.THREAD_ID) ->
                    sms.threadId == selectionArgs[0].toLongOrNull()
                selectionArgs != null && selectionArgs.isNotEmpty() && selection.contains(Telephony.Sms._ID) ->
                    sms.id == selectionArgs[0].toLongOrNull()
                else -> false
            }
            if (matches && newRead != null && sms.read != newRead) {
                messages[i] = sms.copy(read = newRead)
                updated++
            }
        }
        if (updated > 0) {
            context?.contentResolver?.notifyChange(Telephony.Sms.CONTENT_URI, null)
        }
        return updated
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.dir/sms"
}

data class StoredContact(
    val contactId: String,
    val displayName: String,
    val phoneNumber: String?
)

/**
 * In-memory fake ContactsProvider supporting PhoneLookup, Contacts, and CommonDataKinds.Phone.
 */
class FakeContactsProvider : ContentProvider() {
    private val contacts = mutableListOf<StoredContact>()
    var phoneLookupQueryCount: Int = 0
        private set

    fun addContact(contactId: String, displayName: String, phoneNumber: String?) {
        contacts.add(StoredContact(contactId, displayName, phoneNumber))
    }

    fun clearAndNotify() {
        contacts.clear()
        context?.contentResolver?.notifyChange(ContactsContract.Contacts.CONTENT_URI, null)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val path = uri.path.orEmpty()
        if (path.startsWith("/phone_lookup")) {
            phoneLookupQueryCount++
            val lookupNumber = uri.lastPathSegment.orEmpty()
            val normalizedLookup = PhoneNumberUtils.normalizeNumber(lookupNumber)
            val match = contacts.firstOrNull { contact ->
                val num = contact.phoneNumber ?: return@firstOrNull false
                num == lookupNumber ||
                    (normalizedLookup.isNotEmpty() && PhoneNumberUtils.normalizeNumber(num) == normalizedLookup)
            }
            val cols = projection ?: arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
            val cursor = MatrixCursor(cols)
            if (match != null) {
                val row = cols.map { col ->
                    when (col) {
                        ContactsContract.PhoneLookup.DISPLAY_NAME -> match.displayName
                        else -> null
                    }
                }.toTypedArray()
                cursor.addRow(row)
            }
            return cursor
        }

        if (path.startsWith("/data/phones")) {
            val targetContactId = if (selection?.contains(ContactsContract.CommonDataKinds.Phone.CONTACT_ID) == true) {
                selectionArgs?.firstOrNull()
            } else {
                null
            }
            val matched = contacts.filter {
                it.phoneNumber != null && (targetContactId == null || it.contactId == targetContactId)
            }
            val cols = projection ?: arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
            )
            val cursor = MatrixCursor(cols)
            for (c in matched) {
                val row = cols.map { col ->
                    when (col) {
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID -> c.contactId
                        ContactsContract.CommonDataKinds.Phone.NUMBER -> c.phoneNumber
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME -> c.displayName
                        else -> null
                    }
                }.toTypedArray()
                cursor.addRow(row)
            }
            return cursor
        }

        if (path.startsWith("/contacts")) {
            val targetId = uri.lastPathSegment
            val match = contacts.firstOrNull { it.contactId == targetId }
            val cols = projection ?: arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.HAS_PHONE_NUMBER,
                ContactsContract.Contacts.DISPLAY_NAME
            )
            val cursor = MatrixCursor(cols)
            if (match != null) {
                val row = cols.map { col ->
                    when (col) {
                        ContactsContract.Contacts._ID -> match.contactId
                        ContactsContract.Contacts.HAS_PHONE_NUMBER -> if (match.phoneNumber != null) "1" else "0"
                        ContactsContract.Contacts.DISPLAY_NAME -> match.displayName
                        else -> null
                    }
                }.toTypedArray()
                cursor.addRow(row)
            }
            return cursor
        }

        return MatrixCursor(projection ?: emptyArray())
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun getType(uri: Uri): String? = null
}
