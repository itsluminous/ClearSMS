package app.clearsms.data.prefs

import app.clearsms.ui.finance.FinanceAccountGroup
import app.clearsms.ui.finance.FinanceAccountKey
import app.clearsms.ui.finance.FinanceAccountScope
import app.clearsms.ui.finance.FinanceAccountSelection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Stores account groups, nicknames and the scope as one JSON value, keyed
 * by (bank, last-4) and never by database row IDs.
 *
 * The reader is lenient, like the settings-backup reader: an entry it does
 * not understand (a group or scope from a newer app version, a blank
 * account) is skipped and the rest is kept. Anything unreadable as a whole
 * falls back to the default - ALL, nothing grouped - which is exactly the
 * Finance screen of a user who never used groups. It never falls back to
 * an empty view that would show ₹0.
 */
internal object FinanceAccountSelectionCodec {
    @Serializable
    private data class StoredAccount(
        val bankName: String,
        val accountNumber: String,
    ) {
        fun key(): FinanceAccountKey? = FinanceAccountKey.from(bankName, accountNumber)
    }

    @Serializable
    private data class StoredGroup(
        val account: StoredAccount,
        val group: String,
    )

    @Serializable
    private data class StoredAccountLabel(
        val account: StoredAccount,
        val subtitle: String,
    )

    @Serializable
    private data class StoredSelection(
        val version: Int = 1,
        val scope: String = FinanceAccountScope.ALL.name,
        val groups: List<StoredGroup> = emptyList(),
        val accountLabels: List<StoredAccountLabel> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val keyOrder = compareBy<FinanceAccountKey> { it.bankName }.thenBy { it.accountNumber }

    private fun stored(key: FinanceAccountKey) = StoredAccount(key.bankName, key.accountNumber)

    fun encode(selection: FinanceAccountSelection): String =
        json.encodeToString(
            StoredSelection.serializer(),
            StoredSelection(
                version = 1,
                scope = selection.scope.name,
                groups =
                    selection.groups.keys.sortedWith(keyOrder).map { key ->
                        StoredGroup(stored(key), selection.groups.getValue(key).name)
                    },
                accountLabels =
                    selection.accountLabels.keys.sortedWith(keyOrder).map { key ->
                        StoredAccountLabel(stored(key), selection.accountLabels.getValue(key))
                    },
            ),
        )

    fun decode(value: String?): FinanceAccountSelection {
        if (value.isNullOrBlank()) return FinanceAccountSelection()
        val decoded =
            runCatching { json.decodeFromString(StoredSelection.serializer(), value) }
                .getOrElse { return FinanceAccountSelection() }
        val groups = mutableMapOf<FinanceAccountKey, FinanceAccountGroup>()
        for (entry in decoded.groups) {
            val key = entry.account.key() ?: continue
            val group = FinanceAccountGroup.entries.firstOrNull { it.name == entry.group } ?: continue
            groups[key] = group
        }
        val labels = mutableMapOf<FinanceAccountKey, String>()
        for (entry in decoded.accountLabels) {
            val key = entry.account.key() ?: continue
            val label = entry.subtitle.trim().take(FinanceAccountSelection.MAX_LABEL_LENGTH)
            if (label.isNotEmpty()) labels[key] = label
        }
        return FinanceAccountSelection(
            scope = FinanceAccountScope.entries.firstOrNull { it.name == decoded.scope } ?: FinanceAccountScope.ALL,
            groups = groups,
            accountLabels = labels,
        )
    }
}
