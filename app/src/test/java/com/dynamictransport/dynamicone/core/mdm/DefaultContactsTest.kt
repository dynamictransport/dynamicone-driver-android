package com.dynamictransport.dynamicone.core.mdm

import android.Manifest
import com.dynamictransport.dynamicone.domain.model.DeviceContact
import com.dynamictransport.dynamicone.testing.FakeDevicePolicyController
import com.dynamictransport.dynamicone.testing.FakePhoneContactBook
import com.dynamictransport.dynamicone.testing.InMemoryPreferencesDataStore
import com.dynamictransport.dynamicone.testing.NoOpLogger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/29 §13.6: the office's default contacts on a managed phone. */
class DefaultContactsTest {

    private val controller = FakeDevicePolicyController()
    private val book = FakePhoneContactBook()
    private val dataStore = InMemoryPreferencesDataStore()
    private val state = DeviceManagementStateStore(dataStore)
    private val sync = DefaultContactsSync(controller, book, state, NoOpLogger)

    private val office = DeviceContact("c1", "Office", "+48 600 100 200")
    private val planner = DeviceContact("c2", "Planner", "+48600100300")

    @Test
    fun `the contacts of the policy are written once and the permission is granted without a prompt`() = runBlocking {
        sync.apply(listOf(office, planner))
        sync.apply(listOf(office, planner))

        assertEquals(listOf("Office" to "+48 600 100 200", "Planner" to "+48600100300"), book.rows.values.toList())
        assertTrue(controller.grantedPermissions.containsAll(listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)))
        assertEquals(listOf("c1", "c2"), state.managedContacts().map { it.id })
    }

    @Test
    fun `a changed contact is rewritten and one taken off the list is removed`() = runBlocking {
        sync.apply(listOf(office, planner))

        sync.apply(listOf(office.copy(phone = "+48600999000")))

        assertEquals(listOf("Office" to "+48600999000"), book.rows.values.toList())
        assertEquals(listOf("c1"), state.managedContacts().map { it.id })
    }

    @Test
    fun `the driver's own contacts are never touched`() = runBlocking {
        book.rows[7L] = "Home" to "+905000000000"
        sync.apply(listOf(office))

        sync.apply(emptyList())
        sync.clear()

        assertEquals(mapOf(7L to ("Home" to "+905000000000")), book.rows)
        assertTrue(state.managedContacts().isEmpty())
    }

    @Test
    fun `a contact the driver removed comes back at the next check-in`() = runBlocking {
        sync.apply(listOf(office))
        book.rows.clear()

        sync.apply(listOf(office))

        assertEquals(listOf("Office" to "+48 600 100 200"), book.rows.values.toList())
        assertEquals(1, state.managedContacts().size)
    }

    @Test
    fun `no list leaves the phone alone and a phone without the owner role writes nothing`() = runBlocking {
        sync.apply(listOf(office))
        sync.apply(null)
        assertEquals(1, book.rows.size)

        val plain = DefaultContactsSync(FakeDevicePolicyController(isDeviceOwner = false), book, DeviceManagementStateStore(InMemoryPreferencesDataStore()), NoOpLogger)
        plain.apply(listOf(planner))
        assertEquals(1, book.rows.size)
    }

    @Test
    fun `a phone that refuses is tried again and a failure never escapes`() = runBlocking {
        book.refuse = true
        sync.apply(listOf(office))
        assertTrue(state.managedContacts().isEmpty())

        book.refuse = false
        book.failure = SecurityException("no permission")
        sync.apply(listOf(office))
        assertFalse(book.rows.isNotEmpty())

        book.failure = null
        sync.apply(listOf(office))
        assertEquals(1, book.rows.size)
    }

    @Test
    fun `retiring removes what the app wrote`() = runBlocking {
        sync.apply(listOf(office, planner))

        sync.clear()

        assertTrue(book.rows.isEmpty())
        assertTrue(state.managedContacts().isEmpty())
    }

    @Test
    fun `a contact never shows its name or number as text`() {
        assertEquals("DeviceContact(id=c1)", office.toString())
    }
}
