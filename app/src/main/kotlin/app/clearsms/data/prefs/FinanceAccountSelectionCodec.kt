package app.clearsms.data.prefs

import app.clearsms.ui.finance.FinanceAccountGroup
import app.clearsms.ui.finance.FinanceAccountKey
import app.clearsms.ui.finance.FinanceAccountScope
import app.clearsms.ui.finance.FinanceAccountSelection
import app.clearsms.ui.finance.FinanceScopeLabel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Stores the whole selection atomically, without relying on database row IDs.
 * An absent preference preserves the upstream ALL view. Corrupt or unsupported
 * stored data fails closed to an empty custom view, never silently to ALL.
 */
internal object FinanceAccountSelectionCodec {
    @Serializable
    private data class StoredAccount(
        val bankName: String,
        val accountNumber: String,
    ) {
        fun key(): FinanceAccountKey = checkNotNull(FinanceAccountKey.from(bankName, accountNumber))
    }

    @Serializable
    private data class StoredGroup(
        val account: StoredAccount,
        val group: String,
    )

    @Serializable
    private data class StoredLabel(
        val scope: String,
        val title: String = "",
        val subtitle: String = "",
    )

    @Serializable
    private data class StoredAccountLabel(
        val account: StoredAccount,
        val subtitle: String,
    )

    @Serializable
    private data class StoredSelection(
        val version: Int,
        val scope: String,
        val groups: List<StoredGroup>,
        val customAccounts: List<StoredAccount>,
        val labels: List<StoredLabel> = emptyList(),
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
                customAccounts = selection.customAccounts.sortedWith(keyOrder).map(::stored),
                labels =
                    selection.labels.entries.sortedBy { it.key.name }.map { (scope, label) ->
                        StoredLabel(scope.name, label.title, label.subtitle)
                    },
                accountLabels =
                    selection.accountLabels.keys.sortedWith(keyOrder).map { key ->
                        StoredAccountLabel(stored(key), selection.accountLabels.getValue(key))
                    },
            ),
        )

    fun decode(value: String?): FinanceAccountSelection {
        if (value == null) return FinanceAccountSelection()
        return runCatching {
            val decoded = json.decodeFromString(StoredSelection.serializer(), value)
            require(decoded.version == 1)
            val groups = decoded.groups.associate { it.account.key() to FinanceAccountGroup.valueOf(it.group) }
            require(groups.size == decoded.groups.size)
            FinanceAccountSelection(
                scope = FinanceAccountScope.valueOf(decoded.scope),
                groups = groups,
                customAccounts = decoded.customAccounts.map { it.key() }.toSet(),
                labels =
                    decoded.labels.associate {
                        FinanceAccountScope.valueOf(it.scope) to FinanceScopeLabel(it.title, it.subtitle)
                    },
                accountLabels = decoded.accountLabels.associate { it.account.key() to it.subtitle },
            )
        }.getOrElse { FinanceAccountSelection(scope = FinanceAccountScope.CUSTOM) }
    }
}
