package app.clearsms.ui.finance

import app.clearsms.data.db.AccountEntity
import app.clearsms.domain.model.AccountType

/** SMS-reported balances, not live bank balances or monthly cash movement. */
data class BankBalanceCurrency(
    val currency: String,
    val amount: Double?,
    val reportedCount: Int,
    val accountCount: Int,
    val olderAccountCount: Int,
)

object BankBalanceSummary {
    fun compute(
        accounts: List<AccountEntity>,
        nowMs: Long,
    ): List<BankBalanceCurrency> =
        accounts
            .filter { it.type == AccountType.SAVINGS }
            .groupBy { it.currency }
            .toSortedMap()
            .map { (currency, rows) ->
                val reported = rows.mapNotNull { it.lastKnownBalance?.takeIf(Double::isFinite) }
                BankBalanceCurrency(
                    currency = currency,
                    amount = reported.takeIf { it.isNotEmpty() }?.sum()?.takeIf(Double::isFinite),
                    reportedCount = reported.size,
                    accountCount = rows.size,
                    olderAccountCount = rows.count { StaleAccounts.isStale(it.lastUpdated, nowMs) },
                )
            }
}
