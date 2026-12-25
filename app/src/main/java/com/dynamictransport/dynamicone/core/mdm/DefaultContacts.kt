package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.provider.ContactsContract
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.domain.model.DeviceContact
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The phone's contact list, as far as docs/29 §13.6 needs it. Every call may throw when the permission is missing. */
interface PhoneContactBook {
    /** @return the new contact's row id, or null when the phone refused. */
    fun add(name: String, phone: String): Long?

    /** False when the driver removed the contact meanwhile. */
    fun exists(rawContactId: Long): Boolean

    fun remove(rawContactId: Long)
}

/** A contact this app wrote: the server's id, the row on the phone and a fingerprint of what was written. */
data class ManagedContact(val id: String, val rawContactId: Long, val fingerprint: Int)

/**
 * Keeps the office's default contacts on the phone (docs/29 §13.6). Device owner only: that is what gives the app the
 * contacts permission without a prompt. The app only ever touches the rows it wrote itself, which it remembers by
 * their row id; the driver's own contacts are never read, changed or removed. Names and numbers are never logged.
 */
@Singleton
class DefaultContactsSync @Inject constructor(
    private val controller: DevicePolicyController,
    private val book: PhoneContactBook,
    private val state: DeviceManagementStateStore,
    private val logger: AppLogger,
) {
    /** [contacts] null: the office does not manage contacts, what is on the phone stays. */
    suspend fun apply(contacts: List<DeviceContact>?) {
        if (contacts == null || !controller.isDeviceOwner) return
        val held = state.managedContacts()
        if (contacts.isEmpty() && held.isEmpty()) return
        try {
            if (!PERMISSIONS.all(controller::grantOwnPermission)) {
                logger.warn("default contacts: permission refused")
                return
            }
            val wanted = contacts.associateBy { it.id }
            val kept = mutableListOf<ManagedContact>()
            for (contact in held) {
                val now = wanted[contact.id]
                when {
                    // Removed by the driver: put back below, like a new one.
                    !book.exists(contact.rawContactId) -> Unit
                    now != null && fingerprint(now) == contact.fingerprint -> kept += contact
                    else -> book.remove(contact.rawContactId)
                }
            }
            val present = kept.mapTo(mutableSetOf()) { it.id }
            for (contact in contacts) {
                if (!present.add(contact.id)) continue
                book.add(contact.name, contact.phone)?.let { kept += ManagedContact(contact.id, it, fingerprint(contact)) }
            }
            state.setManagedContacts(kept)
            if (kept.size != contacts.size) logger.warn("default contacts: ${kept.size} of ${contacts.size} written")
        } catch (e: RuntimeException) {
            // SecurityException (role lost meanwhile) or a vendor's contacts app refusing: tried again at the next check-in.
            logger.warn("default contacts", e)
        }
    }

    /** The device was retired: the contacts the app wrote go, the driver's stay. */
    suspend fun clear() {
        val held = state.managedContacts()
        if (held.isEmpty()) return
        try {
            held.forEach { if (book.exists(it.rawContactId)) book.remove(it.rawContactId) }
        } catch (e: RuntimeException) {
            logger.warn("default contacts clear", e)
        }
        state.setManagedContacts(emptyList())
    }

    companion object {
        val PERMISSIONS = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

        fun fingerprint(contact: DeviceContact): Int = "${contact.name}\n${contact.phone}".hashCode()
    }
}

/**
 * Writes to the phone's own contact storage (no account), so the contacts are there whether or not a Google account
 * was added, and are not uploaded to one.
 */
@Singleton
class AndroidPhoneContactBook @Inject constructor(
    @ApplicationContext private val context: Context,
) : PhoneContactBook {
    override fun add(name: String, phone: String): Long? {
        val operations = arrayListOf(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                .build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_WORK)
                .build(),
        )
        val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
        return results.firstOrNull()?.uri?.let(ContentUris::parseId)
    }

    override fun exists(rawContactId: Long): Boolean = context.contentResolver.query(
        ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawContactId),
        arrayOf(ContactsContract.RawContacts._ID),
        "${ContactsContract.RawContacts.DELETED} = 0",
        null,
        null,
    )?.use { it.moveToFirst() } ?: false

    override fun remove(rawContactId: Long) {
        context.contentResolver.delete(ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawContactId), null, null)
    }
}
