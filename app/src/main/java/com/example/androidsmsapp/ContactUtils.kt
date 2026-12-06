package com.example.androidsmsapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

private val contactCache = ConcurrentHashMap<String, String>()
private val suffixIndex = ConcurrentHashMap<String, CopyOnWriteArrayList<Pair<String, String>>>()
private val contactsPreloaded = AtomicBoolean(false)

/**
 * Normalizes a phone number into a canonical lookup/cache key so formatting
 * differences like "+1 (555) 123-4567" and "+15551234567" share one entry.
 */
internal fun normalizePhoneKey(phoneNumber: String): String {
    val normalized = PhoneNumberUtils.normalizeNumber(phoneNumber)
    return normalized.ifBlank { phoneNumber }
}

private fun suffixKey(phoneNumber: String): String? {
    val digits = buildString(phoneNumber.length) {
        for (ch in phoneNumber) {
            if (ch.isDigit()) append(ch)
        }
    }
    if (digits.length < 7) return null
    return if (digits.length > 10) digits.substring(digits.length - 10) else digits
}

/**
 * Clears the in-memory contact name cache so subsequent lookups reflect
 * newly added, edited, or deleted contacts.
 */
fun invalidateContactCache() {
    contactCache.clear()
    suffixIndex.clear()
    contactsPreloaded.set(false)
}

/**
 * Fast non-blocking cache lookup returning an already-known display name or null.
 */
fun getCachedContactName(phoneNumber: String): String? {
    val key = normalizePhoneKey(phoneNumber)
    contactCache[key]?.let { return it }

    val suffix = suffixKey(key) ?: return null
    val candidates = suffixIndex[suffix] ?: return null
    for ((storedNumber, name) in candidates) {
        if (PhoneNumberUtils.compare(storedNumber, phoneNumber)) {
            contactCache.putIfAbsent(key, name)
            return name
        }
    }
    return null
}

/**
 * Preloads all contacts with phone numbers in a single ContactsContract query,
 * avoiding N+1 PhoneLookup IPC calls (including for unknown/OTP/short-code senders).
 */
fun preloadContactNames(context: Context, phoneNumbers: Collection<String>): Map<String, String> {
    if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
        return phoneNumbers.associateWith { it }
    }

    if (contactsPreloaded.compareAndSet(false, true)) {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        )
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                if (numIdx != -1 && nameIdx != -1) {
                    while (cursor.moveToNext()) {
                        val number = cursor.getString(numIdx) ?: continue
                        val name = cursor.getString(nameIdx) ?: continue
                        val key = normalizePhoneKey(number)
                        contactCache.putIfAbsent(key, name)
                        suffixKey(key)?.let { suffix ->
                            suffixIndex.getOrPut(suffix) { CopyOnWriteArrayList() }
                                .add(number to name)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            contactsPreloaded.set(false)
            e.printStackTrace()
        }
    }

    val preloadedAllContacts = contactsPreloaded.get()
    val result = HashMap<String, String>(phoneNumbers.size)
    for (number in phoneNumbers) {
        val cached = getCachedContactName(number)
        if (cached != null) {
            result[number] = cached
        } else if (preloadedAllContacts) {
            // All phone contacts are already in memory; avoid expensive per-sender PhoneLookup IPC
            // for unknown/OTP/short-code senders.
            val key = normalizePhoneKey(number)
            contactCache.putIfAbsent(key, number)
            result[number] = number
        } else {
            result[number] = getContactName(context, number)
        }
    }
    return result
}

fun getContactName(context: Context, phoneNumber: String): String {
    if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
        return phoneNumber
    }

    getCachedContactName(phoneNumber)?.let { return it }

    val cacheKey = normalizePhoneKey(phoneNumber)
    val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phoneNumber))
    val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
    var contactName = phoneNumber

    try {
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                if (nameIndex != -1) {
                    contactName = cursor.getString(nameIndex) ?: phoneNumber
                }
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
    contactCache[cacheKey] = contactName
    return contactName
}

fun getPhoneNumberFromContactUri(context: Context, contactUri: Uri): String? {
    var phoneNumber: String? = null
    try {
        val cursor = context.contentResolver.query(contactUri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val hasPhoneIndex = it.getColumnIndex(ContactsContract.Contacts.HAS_PHONE_NUMBER)
                val idIndex = it.getColumnIndex(ContactsContract.Contacts._ID)
                if (hasPhoneIndex != -1 && idIndex != -1) {
                    val hasPhone = it.getString(hasPhoneIndex)
                    if (hasPhone.equals("1", ignoreCase = true)) {
                        val contactId = it.getString(idIndex)
                        val pCursor = context.contentResolver.query(
                            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                            null,
                            ContactsContract.CommonDataKinds.Phone.CONTACT_ID + " = ?",
                            arrayOf(contactId),
                            null
                        )
                        pCursor?.use { p ->
                            if (p.moveToFirst()) {
                                val numIndex = p.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                                if (numIndex != -1) {
                                    phoneNumber = p.getString(numIndex)
                                }
                            }
                        }
                    }
                }
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
    return phoneNumber
}
