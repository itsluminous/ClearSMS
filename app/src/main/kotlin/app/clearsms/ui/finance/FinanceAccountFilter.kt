package app.clearsms.ui.finance

import app.clearsms.data.db.AccountEntity
import app.clearsms.data.db.TransactionEntity

/** Exact account identity, independent of a database row ID. */
data class FinanceAccountKey(
    val bankName: String,
    val accountNumber: String,
) {
    companion object {
        fun from(account: AccountEntity): FinanceAccountKey? = from(account.bankName, account.accountNumber)

        fun from(
            bankName: String,
            accountNumber: String,
        ): FinanceAccountKey? =
            if (bankName.isBlank() || accountNumber.isBlank()) {
                null
            } else {
                FinanceAccountKey(bankName, accountNumber)
            }
    }
}

enum class FinanceAccountGroup {
    PERSONAL,
    BUSINESS,
    OTHER,
}

enum class FinanceAccountScope {
    ALL,
    PERSONAL,
    BUSINESS,
    OTHER,
    CUSTOM,
}

/** Display-only labels; account classification always uses the original group identity. */
data class FinanceScopeLabel(
    val title: String = "",
    val subtitle: String = "",
)

/** Unclassified accounts are absent from groups. An empty CUSTOM selection is not ALL. */
data class FinanceAccountSelection(
    val scope: FinanceAccountScope = FinanceAccountScope.ALL,
    val groups: Map<FinanceAccountKey, FinanceAccountGroup> = emptyMap(),
    val customAccounts: Set<FinanceAccountKey> = emptySet(),
    val labels: Map<FinanceAccountScope, FinanceScopeLabel> = emptyMap(),
    val accountLabels: Map<FinanceAccountKey, String> = emptyMap(),
) {
    fun accountLabel(account: AccountEntity): String? = FinanceAccountKey.from(account)?.let(accountLabels::get)

    fun includes(key: FinanceAccountKey?): Boolean {
        if (scope == FinanceAccountScope.ALL) return true
        if (key == null) return false
        return when (scope) {
            FinanceAccountScope.ALL -> true
            FinanceAccountScope.PERSONAL -> groups[key] == FinanceAccountGroup.PERSONAL
            FinanceAccountScope.BUSINESS -> groups[key] == FinanceAccountGroup.BUSINESS
            FinanceAccountScope.OTHER -> groups[key] == FinanceAccountGroup.OTHER
            FinanceAccountScope.CUSTOM -> key in customAccounts
        }
    }
}

data class ScopedFinanceRows(
    val accounts: List<AccountEntity>,
    val transactions: List<TransactionEntity>,
)

/**
 * Applies reporting scope without changing stored accounts or transactions.
 * A linked account ID is authoritative. Legacy unlinked rows can resolve only
 * through an exact, unique bank/account pair. Unknown rows remain visible in ALL.
 */
object FinanceAccountFilter {
    fun apply(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        selection: FinanceAccountSelection,
    ): ScopedFinanceRows {
        if (selection.scope == FinanceAccountScope.ALL) return ScopedFinanceRows(accounts, transactions)

        val byId = accounts.groupBy { it.id }
        val byKey =
            accounts
                .mapNotNull { account -> FinanceAccountKey.from(account)?.let { it to account } }
                .groupBy({ it.first }, { it.second })

        val selectedAccounts =
            accounts.filter { account ->
                val key = FinanceAccountKey.from(account)
                key != null && byKey[key]?.size == 1 && selection.includes(key)
            }
        val selectedKeys = selectedAccounts.mapNotNull { FinanceAccountKey.from(it) }.toSet()

        val selectedTransactions =
            transactions.filter { tx ->
                val owner =
                    if (tx.accountId != null) {
                        byId[tx.accountId]?.singleOrNull()
                    } else {
                        val key = FinanceAccountKey.from(tx.bankName, tx.accountNumber)
                        key?.let { byKey[it]?.singleOrNull() }
                    }
                val key = owner?.let { FinanceAccountKey.from(it) }
                key != null && key in selectedKeys
            }
        return ScopedFinanceRows(selectedAccounts, selectedTransactions)
    }
}
