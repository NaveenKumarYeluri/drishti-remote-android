package dev.drishti.remote.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryAddressBookDataStore(
    initial: Preferences = emptyPreferences(),
) : DataStore<Preferences> {
    private val state = MutableStateFlow(initial)
    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = transform(state.value)
        state.value = updated
        return updated
    }
}

class AddressBookRulesTests {
    private fun relay(
        id: String,
        name: String,
        deviceId: String,
        group: String = "",
        favorite: Boolean = false,
        lastConnectedAt: Long = 0L,
        relayUrl: String = "",
    ) = SavedDevice(
        id = id,
        name = name,
        route = ConnectionRoute.Relay,
        deviceId = deviceId,
        relayUrl = relayUrl,
        group = group,
        favorite = favorite,
        lastConnectedAt = lastConnectedAt,
    )

    private fun direct(
        id: String,
        name: String,
        address: String,
        group: String = "",
        favorite: Boolean = false,
        lastConnectedAt: Long = 0L,
    ) = SavedDevice(
        id = id,
        name = name,
        route = ConnectionRoute.Direct,
        address = address,
        group = group,
        favorite = favorite,
        lastConnectedAt = lastConnectedAt,
    )

    @Test
    fun groupFiltersIncludeAllFavoritesGroupsAndUngrouped() {
        val devices = listOf(
            relay("1", "Office", "123456789", group = "Work"),
            direct("2", "Desk", "192.168.1.2:47821", group = "Home"),
            direct("3", "Laptop", "192.168.1.3:47821"),
        )
        assertEquals(
            listOf(AddressBookRules.ALL, AddressBookRules.FAVORITES, "Home", "Work", AddressBookRules.UNGROUPED),
            AddressBookRules.groupFilters(devices),
        )
        assertEquals(AddressBookRules.ALL, AddressBookRules.selectedGroupFilter(
            listOf(AddressBookRules.ALL, "Work"),
            "Missing",
        ))
        assertEquals("Work", AddressBookRules.selectedGroupFilter(listOf(AddressBookRules.ALL, "Work"), "work"))
    }

    @Test
    fun visibleFiltersBySearchAndGroupAndSortsFavoritesThenGroups() {
        val devices = listOf(
            relay("1", "Office", "123456789", group = "Work", lastConnectedAt = 10L),
            direct("2", "Desk", "192.168.1.2:47821", group = "Home", favorite = true, lastConnectedAt = 5L),
            direct("3", "Laptop", "192.168.1.3:47821", lastConnectedAt = 20L),
            relay("4", "Lab", "987654321", group = "Work", favorite = true, lastConnectedAt = 30L),
        )
        val sorted = AddressBookRules.visible(devices)
        assertEquals(listOf("2", "4", "1", "3"), sorted.map { it.id })

        assertEquals(listOf("2", "4"), AddressBookRules.visible(devices, groupFilter = AddressBookRules.FAVORITES).map { it.id })
        assertEquals(listOf("4", "1"), AddressBookRules.visible(devices, groupFilter = "work").map { it.id })
        assertEquals(listOf("3"), AddressBookRules.visible(devices, groupFilter = AddressBookRules.UNGROUPED).map { it.id })
        assertEquals(listOf("2"), AddressBookRules.visible(devices, search = "192.168.1.2").map { it.id })
        assertEquals(listOf("4", "1"), AddressBookRules.visible(devices, search = "work").map { it.id })
        assertTrue(AddressBookRules.visible(devices, search = "missing").isEmpty())
    }

    @Test
    fun validateEditTrimsAndNormalizesRelayUrlOnlyForRelayRows() {
        val relayResult = AddressBookRules.validateEdit(
            route = ConnectionRoute.Relay,
            rawName = "  Office PC  ",
            rawGroup = "  Work  ",
            rawRelayUrl = "  wss://relay.example.com  ",
            favorite = true,
        )
        assertTrue(relayResult.isValid)
        val relayEdit = relayResult.edit ?: error("missing edit")
        assertEquals("Office PC", relayEdit.name)
        assertEquals("Work", relayEdit.group)
        assertEquals("wss://relay.example.com", relayEdit.relayUrl)
        assertTrue(relayEdit.favorite)

        val directResult = AddressBookRules.validateEdit(
            route = ConnectionRoute.Direct,
            rawName = "Desk",
            rawGroup = "",
            rawRelayUrl = "not a url",
            favorite = false,
        )
        assertTrue(directResult.isValid)
        assertEquals("", directResult.edit?.relayUrl)

        val blankRelay = AddressBookRules.validateEdit(
            route = ConnectionRoute.Relay,
            rawName = "Office",
            rawGroup = "",
            rawRelayUrl = "   ",
            favorite = false,
        )
        assertTrue(blankRelay.isValid)
        assertEquals("", blankRelay.edit?.relayUrl)

        val tooLongName = AddressBookRules.validateEdit(
            route = ConnectionRoute.Direct,
            rawName = "a".repeat(SavedDevice.MAX_NAME_LENGTH + 1),
            rawGroup = "",
            rawRelayUrl = "",
            favorite = false,
        )
        assertFalse(tooLongName.isValid)
        assertTrue(tooLongName.error.orEmpty().contains("64"))

        val tooLongGroup = AddressBookRules.validateEdit(
            route = ConnectionRoute.Direct,
            rawName = "Desk",
            rawGroup = "g".repeat(SavedDevice.MAX_GROUP_LENGTH + 1),
            rawRelayUrl = "",
            favorite = false,
        )
        assertFalse(tooLongGroup.isValid)
        assertTrue(tooLongGroup.error.orEmpty().contains("32"))

        val badRelay = AddressBookRules.validateEdit(
            route = ConnectionRoute.Relay,
            rawName = "Office",
            rawGroup = "",
            rawRelayUrl = "ftp://relay.example.com",
            favorite = false,
        )
        assertFalse(badRelay.isValid)
        assertNotNull(badRelay.error)
        assertNull(badRelay.edit)
    }

    @Test
    fun normalizeSavedDevicesTrimsCapsAndDropsInvalidOrDuplicateRows() {
        val devices = listOf(
            SavedDevice(
                id = "relay:123456789@wss://relay.example",
                name = "  " + "A".repeat(70) + "  ",
                route = ConnectionRoute.Relay,
                deviceId = " 123456789 ",
                relayUrl = "  wss://relay.example.com  ",
                group = "  " + "G".repeat(40) + "  ",
                favorite = true,
            ),
            SavedDevice(
                id = "relay:123456789@wss://relay.example",
                name = "Duplicate",
                route = ConnectionRoute.Relay,
                deviceId = "123456789",
            ),
            SavedDevice(
                id = "direct:pc:47821",
                name = "Direct PC",
                route = ConnectionRoute.Direct,
                address = " 192.168.1.50:47821 ",
                relayUrl = "ws://ignored.example.com",
                group = " Home ",
            ),
            SavedDevice(id = "blank", name = "No address", route = ConnectionRoute.Direct, address = "   "),
        )
        val normalized = normalizeSavedDevices(devices)
        assertEquals(2, normalized.size)
        assertEquals("relay:123456789", normalized[0].id)
        assertEquals("A".repeat(SavedDevice.MAX_NAME_LENGTH), normalized[0].name)
        assertEquals("G".repeat(SavedDevice.MAX_GROUP_LENGTH), normalized[0].group)
        assertEquals("wss://relay.example.com", normalized[0].relayUrl)
        assertTrue(normalized[0].favorite)
        assertEquals("192.168.1.50:47821", normalized[1].address)
        assertEquals("", normalized[1].relayUrl)
        assertEquals("Home", normalized[1].group)
    }

    @Test
    fun savedDeviceIdMigrationMergesLegacyRelayRowsAndKeepsNewestMetadata() {
        val devices = listOf(
            SavedDevice(
                id = "relay:123456789@wss://old-relay.example",
                name = "Old Office",
                route = ConnectionRoute.Relay,
                deviceId = "123456789",
                relayUrl = "wss://old-relay.example",
                group = "Work",
                favorite = true,
                lastConnectedAt = 100L,
            ),
            SavedDevice(
                id = "relay:123456789@wss://new-relay.example",
                name = "New Office",
                route = ConnectionRoute.Relay,
                deviceId = "123456789",
                relayUrl = "wss://new-relay.example",
                lastConnectedAt = 200L,
            ),
        )

        val normalized = normalizeSavedDevices(devices)

        val single = normalized.single()
        assertEquals("relay:123456789", single.id)
        assertEquals("New Office", single.name)
        assertEquals("wss://new-relay.example", single.relayUrl)
        assertEquals("Work", single.group)
        assertTrue(single.favorite)
        assertEquals(200L, single.lastConnectedAt)
    }

    @Test
    fun savedDeviceIdMigrationCanonicalizesDirectAndLanRows() {
        val devices = listOf(
            SavedDevice(
                id = "legacy-direct",
                name = "Desk",
                route = ConnectionRoute.Direct,
                address = "PC.LAN",
            ),
            SavedDevice(
                id = "legacy-lan",
                name = "Desk duplicate",
                route = ConnectionRoute.Lan,
                address = "pc.lan:47821",
                lastConnectedAt = 50L,
            ),
        )

        val normalized = normalizeSavedDevices(devices)

        val single = normalized.single()
        assertEquals("direct:pc.lan:47821", single.id)
        assertEquals(ConnectionRoute.Lan, single.route)
    }

    @Test
    fun settingsStorePersistsGroupAndUpdatesDeviceInPlace(): Unit = runTest {
        val device = SavedDevice(
            id = "relay:123456789",
            name = "Office",
            route = ConnectionRoute.Relay,
            deviceId = "123456789",
            relayUrl = "wss://relay.example",
        )
        val store = SettingsStore(InMemoryAddressBookDataStore())
        store.saveDevice(device)
        store.updateDevice(device.copy(name = "Office Workstation", group = "Work", favorite = true))
        val saved = store.settings.first().savedDevices.single()
        assertEquals("Office Workstation", saved.displayName)
        assertEquals("Work", saved.groupLabel)
        assertTrue(saved.favorite)
    }

    @Test
    fun settingsStoreMigratesLegacyRelayIdWhenEditingRelayUrl(): Unit = runTest {
        val store = SettingsStore(InMemoryAddressBookDataStore())
        store.saveDevice(
            SavedDevice(
                id = "relay:123456789@wss://old.example",
                name = "Office",
                route = ConnectionRoute.Relay,
                deviceId = "123456789",
                relayUrl = "wss://old.example",
            ),
        )
        val saved = store.settings.first().savedDevices.single()
        assertEquals("relay:123456789", saved.id)
        store.updateDevice(saved.copy(relayUrl = "wss://new.example"))
        val updated = store.settings.first().savedDevices.single()
        assertEquals("relay:123456789", updated.id)
        assertEquals("wss://new.example", updated.relayUrl)
        assertEquals("Office", updated.name)
    }
}
