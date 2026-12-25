package app.clearsms.ui.finance

import app.clearsms.data.db.AccountEntity
import app.clearsms.data.db.TransactionEntity

/**
 * Exact account identity, independent of a database row ID: the same
 * (last-4, bank) pair the accounts table keys on. Both parts must be known.
 * An "Unknown bank" row is a placeholder that ingestion renames in place
 * once a message names its bank, so a key taken from it would go stale and
 * silently drop the group; such accounts cannot be grouped and count in
 * All accounts only.
 */
data class FinanceAccountKey(
    val bankName: String,
    val accountNumber: String,
) {
    companion object {
        fun from(account: AccountEntity): FinanceAccountKey? = from(account.bankName, account.accountNumber)

        fun from(
            bankName: String,
            accountNumber: String,
        ): FinanceAccountKey? = if (bankName.isBlank() || accountNumber.isBlank()) null else FinanceAccountKey(bankName, accountNumber)
    }
}

/** The group a user put an account in. An account in no group is absent from the map. */
enum class FinanceAccountGroup {
    PERSONAL,
    BUSINESS,
    OTHER,
}

/**
 * Which accounts the Finance "This month" figures count. [ALL] is the
 * default and what every user had before account groups existed.
 */
enum class FinanceAccountScope(
    val group: FinanceAccountGroup?,
) {
    ALL(null),
    PERSONAL(FinanceAccountGroup.PERSONAL),
    BUSINESS(FinanceAccountGroup.BUSINESS),
    OTHER(FinanceAccountGroup.OTHER),
}

/**
 * The user's account groups, account nicknames and the chosen scope. The
 * default value (ALL, nothing grouped) leaves Finance exactly as it was.
 */
data class FinanceAccountSelection(
    val scope: FinanceAccountScope = FinanceAccountScope.ALL,
    val groups: Map<FinanceAccountKey, FinanceAccountGroup> = emptyMap(),
    val accountLabels: Map<FinanceAccountKey, String> = emptyMap(),
) {
    fun accountLabel(account: AccountEntity): String? = FinanceAccountKey.from(account)?.let(accountLabels::get)?.takeIf { it.isNotBlank() }

    fun groupOf(key: FinanceAccountKey?): FinanceAccountGroup? = key?.let(groups::get)

    /**
     * [key] with its group set to [group], or removed from every group when
     * null. When that empties the group the stored scope points at, the
     * scope goes back to ALL, so grouping an account later never narrows
     * the figures again without the user choosing it.
     */
    fun withGroup(
        key: FinanceAccountKey,
        group: FinanceAccountGroup?,
    ): FinanceAccountSelection {
        val newGroups = if (group == null) groups - key else groups + (key to group)
        val scopeGroup = scope.group
        val newScope = if (scopeGroup != null && scopeGroup !in newGroups.values) FinanceAccountScope.ALL else scope
        return copy(scope = newScope, groups = newGroups)
    }

    /** [key] with its nickname set to [label] (trimmed), or cleared when blank. */
    fun withLabel(
        key: FinanceAccountKey,
        label: String,
    ): FinanceAccountSelection {
        val trimmed = label.trim().take(MAX_LABEL_LENGTH)
        return copy(accountLabels = if (trimmed.isEmpty()) accountLabels - key else accountLabels + (key to trimmed))
    }

    /** Groups that hold at least one of [accounts], in declaration order. */
    fun usedGroups(accounts: List<AccountEntity>): List<FinanceAccountGroup> {
        val used = accounts.mapNotNullTo(mutableSetOf()) { groupOf(FinanceAccountKey.from(it)) }
        return FinanceAccountGroup.entries.filter { it in used }
    }

    /**
     * The scope that actually applies over [accounts]: the stored scope while
     * at least one existing account is in its group, otherwise ALL. So a
     * user who ungroups every account (or whose grouped accounts were
     * removed) never sees a ₹0 card with no way back to the full figure.
     */
    fun effectiveScope(accounts: List<AccountEntity>): FinanceAccountScope {
        val group = scope.group ?: return FinanceAccountScope.ALL
        return if (group in usedGroups(accounts)) scope else FinanceAccountScope.ALL
    }

    companion object {
        /** Longest nickname kept; longer input is cut, not refused. */
        const val MAX_LABEL_LENGTH = 32
    }
}

/**
 * Picks the transactions owned by accounts in [group], without changing
 * stored accounts or transactions. A linked account ID is authoritative;
 * a legacy unlinked row resolves through its exact (bank, last-4) pair.
 * A row with no resolvable account belongs to no group, so it counts in
 * ALL only.
 */
object FinanceAccountFilter {
    fun transactionsIn(
        group: FinanceAccountGroup,
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        selection: FinanceAccountSelection,
    ): List<TransactionEntity> {
        val inGroup = accounts.filter { selection.groupOf(FinanceAccountKey.from(it)) == group }
        val ids = inGroup.mapTo(mutableSetOf()) { it.id }
        val keys = inGroup.mapNotNullTo(mutableSetOf()) { FinanceAccountKey.from(it) }
        return transactions.filter { tx ->
            val accountId = tx.accountId
            if (accountId != null) {
                accountId in ids
            } else {
                FinanceAccountKey.from(tx.bankName, tx.accountNumber) in keys
            }
        }
    }
}
