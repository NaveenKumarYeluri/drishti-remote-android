package dev.drishti.remote.data

import java.util.Locale

/** Validation result for editing a saved address-book entry. */
data class SavedDeviceEdit(
    val name: String,
    val group: String,
    val relayUrl: String,
    val favorite: Boolean,
)

data class SavedDeviceEditResult(
    val edit: SavedDeviceEdit? = null,
    val error: String? = null,
) {
    val isValid: Boolean
        get() = error == null && edit != null
}

/**
 * Pure address-book rules mirroring the Windows Connect page: group filters, case-insensitive
 * search, favorites-first sorting and edit validation.
 */
object AddressBookRules {
    const val ALL = "All"
    const val FAVORITES = "Favorites"
    const val UNGROUPED = "Ungrouped"

    fun groupFilters(devices: List<SavedDevice>): List<String> {
        val groups = devices
            .map { it.groupLabel }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sortedBy { it.lowercase(Locale.ROOT) }
        val filters = mutableListOf(ALL, FAVORITES)
        filters += groups
        if (devices.any { it.groupLabel.isEmpty() }) {
            filters += UNGROUPED
        }
        return filters
    }

    fun selectedGroupFilter(filters: List<String>, selected: String): String =
        filters.firstOrNull { it.equals(selected, ignoreCase = true) } ?: ALL

    fun visible(
        devices: List<SavedDevice>,
        search: String = "",
        groupFilter: String = ALL,
    ): List<SavedDevice> {
        val term = search.trim()
        var filtered = devices.asSequence()
        if (term.isNotEmpty()) {
            filtered = filtered.filter { device ->
                contains(device.displayName, term) ||
                    contains(device.targetLabel, term) ||
                    contains(device.groupLabel, term) ||
                    contains(device.relayUrl, term)
            }
        }
        filtered = when {
            groupFilter.equals(FAVORITES, ignoreCase = true) ->
                filtered.filter { it.favorite }
            groupFilter.equals(UNGROUPED, ignoreCase = true) ->
                filtered.filter { it.groupLabel.isEmpty() }
            groupFilter.equals(ALL, ignoreCase = true) -> filtered
            else -> filtered.filter { it.groupLabel.equals(groupFilter, ignoreCase = true) }
        }
        return filtered
            .sortedWith(
                compareByDescending<SavedDevice> { it.favorite }
                    .thenBy { if (it.groupLabel.isEmpty()) 1 else 0 }
                    .thenBy { it.groupLabel.lowercase(Locale.ROOT) }
                    .thenByDescending { it.lastConnectedAt }
                    .thenBy { it.displayName.lowercase(Locale.ROOT) },
            )
            .toList()
    }

    /**
     * Validates inline edit fields. Relay URLs are only kept for relay devices and are normalized
     * to a `ws://`/`wss://` base URL; direct rows ignore the relay field.
     */
    fun validateEdit(
        route: ConnectionRoute,
        rawName: String,
        rawGroup: String,
        rawRelayUrl: String,
        favorite: Boolean,
    ): SavedDeviceEditResult {
        val name = rawName.trim()
        if (name.length > SavedDevice.MAX_NAME_LENGTH) {
            return SavedDeviceEditResult(
                error = "Name must be ${SavedDevice.MAX_NAME_LENGTH} characters or fewer.",
            )
        }
        val group = rawGroup.trim()
        if (group.length > SavedDevice.MAX_GROUP_LENGTH) {
            return SavedDeviceEditResult(
                error = "Group must be ${SavedDevice.MAX_GROUP_LENGTH} characters or fewer.",
            )
        }
        var relayUrl = ""
        if (route == ConnectionRoute.Relay) {
            val input = rawRelayUrl.trim()
            if (input.isNotEmpty()) {
                val normalized = ConnectRules.normalizeRelayBaseUrl(input)
                    ?: return SavedDeviceEditResult(
                        error = "Relay URL is not valid. Use a ws:// or wss:// address, for example ws://relay.example.com.",
                    )
                relayUrl = normalized
            }
        }
        return SavedDeviceEditResult(
            edit = SavedDeviceEdit(name = name, group = group, relayUrl = relayUrl, favorite = favorite),
        )
    }

    private fun contains(source: String, term: String): Boolean =
        source.isNotEmpty() && source.contains(term, ignoreCase = true)
}
