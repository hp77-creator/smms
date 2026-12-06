package com.example.androidsmsapp

import android.Manifest
import android.app.Application
import android.net.Uri
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ContactUtilsTest {

    private lateinit var app: Application
    private lateinit var contactsProvider: FakeContactsProvider

    @Before
    fun setUp() {
        invalidateContactCache()
        app = ApplicationProvider.getApplicationContext()
        contactsProvider = FakeContactsProvider()
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, contactsProvider)
    }

    @Test
    fun getContactName_returnsPhoneNumber_whenReadContactsPermissionDenied() {
        contactsProvider.addContact("1", "Alice", "+15551234567")
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)

        val result = getContactName(app, "+15551234567")

        assertEquals("+15551234567", result)
        assertEquals(0, contactsProvider.phoneLookupQueryCount)
    }

    @Test
    fun getContactName_returnsDisplayName_whenPermissionGrantedAndContactExists() {
        contactsProvider.addContact("1", "Alice", "+15551234567")
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        val result = getContactName(app, "+15551234567")

        assertEquals("Alice", result)
    }

    @Test
    fun getContactName_returnsPhoneNumber_whenContactNotFound() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        val result = getContactName(app, "+15550000000")

        assertEquals("+15550000000", result)
    }

    @Test
    fun getPhoneNumberFromContactUri_returnsNumber_whenContactHasPhone() {
        contactsProvider.addContact("42", "Bob", "+1-555-222-3333")
        val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "42")

        val phone = getPhoneNumberFromContactUri(app, uri)

        assertEquals("+1-555-222-3333", phone)
    }

    @Test
    fun getPhoneNumberFromContactUri_returnsNull_whenContactHasNoPhone() {
        contactsProvider.addContact("43", "NoPhone", null)
        val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "43")

        val phone = getPhoneNumberFromContactUri(app, uri)

        assertNull(phone)
    }

    @Test
    fun getPhoneNumberFromContactUri_returnsNull_whenContactDoesNotExist() {
        val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "999")

        val phone = getPhoneNumberFromContactUri(app, uri)

        assertNull(phone)
    }

    @Test
    fun preloadContactNames_resolvesBatchWithoutPerContactPhoneLookup() {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        contactsProvider.addContact("2", "Bob", "+15553334444")
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        val names = preloadContactNames(app, listOf("+15551112222", "+15553334444"))

        assertEquals("Alice", names["+15551112222"])
        assertEquals("Bob", names["+15553334444"])
        assertEquals(0, contactsProvider.phoneLookupQueryCount)
    }

    @Test
    fun getContactName_sharesCacheAcrossFormattingVariantsAndInvalidates() {
        contactsProvider.addContact("1", "Alice", "+15551234567")
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        assertEquals("Alice", getContactName(app, "+15551234567"))
        val queriesAfterFirst = contactsProvider.phoneLookupQueryCount
        assertEquals("Alice", getContactName(app, "+1 (555) 123-4567"))
        assertEquals(queriesAfterFirst, contactsProvider.phoneLookupQueryCount)

        // Updating contacts + invalidating cache picks up new contact name
        contactsProvider.clearAndNotify()
        contactsProvider.addContact("1", "Alice Updated", "+15551234567")
        invalidateContactCache()
        assertEquals("Alice Updated", getContactName(app, "+15551234567"))
    }

    @Test
    fun preloadContactNames_skipsPhoneLookupForUnknownAndShortCodeSenders() {
        contactsProvider.addContact("1", "Alice", "+15551112222")
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        val names = preloadContactNames(
            app,
            listOf("+15551112222", "AX-HDFCBK", "+15559990000", "56767")
        )

        assertEquals("Alice", names["+15551112222"])
        assertEquals("AX-HDFCBK", names["AX-HDFCBK"])
        assertEquals("+15559990000", names["+15559990000"])
        assertEquals("56767", names["56767"])
        assertEquals(0, contactsProvider.phoneLookupQueryCount)
    }

    @Test
    fun preloadContactNames_matchesLocalContactAgainstInternationalNumberWithoutPhoneLookup() {
        contactsProvider.addContact("1", "Alice", "9876543210")
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)

        val names = preloadContactNames(app, listOf("+919876543210"))

        assertEquals("Alice", names["+919876543210"])
        assertEquals(0, contactsProvider.phoneLookupQueryCount)
    }
}
