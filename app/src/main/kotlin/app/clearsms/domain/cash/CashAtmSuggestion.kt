package app.clearsms.domain.cash

import app.clearsms.data.db.TransactionEntity
import app.clearsms.domain.model.TransactionType

data class CashAtmSuggestion(
    val transaction: TransactionEntity,
    val body: String,
)

/** Reuses the existing ATM rule's signal without changing parser behavior. */
object CashAtmSignal {
    private val cashPattern = Regex("(?i)\\bcash\\s+(?:withdrawal|withdrawn|advance)\\b")
    private val atmPattern = Regex("(?i)\\batm\\b")
    private val withdrawalPattern = Regex("(?i)\\bwithdrawal\\b")

    fun matches(
        transaction: TransactionEntity,
        body: String,
    ): Boolean =
        transaction.type == TransactionType.DEBIT &&
            (
                transaction.merchantName?.contains("atm", ignoreCase = true) == true ||
                    withdrawalPattern.containsMatchIn(transaction.merchantName.orEmpty()) ||
                    atmPattern.containsMatchIn(body) ||
                    withdrawalPattern.containsMatchIn(body) ||
                    cashPattern.containsMatchIn(body)
            )
}

object CashAtmSuggestionFilter {
    fun filter(
        transactions: List<TransactionEntity>,
        bodies: Map<Long, String>,
        linkedTransactionIds: Set<Long>,
        dismissedTransactionIds: Set<Long>,
        nowMs: Long,
        windowMs: Long = 60L * 24 * 60 * 60 * 1000,
    ): List<CashAtmSuggestion> =
        transactions
            .asSequence()
            .filter { it.type == TransactionType.DEBIT && it.timestamp >= nowMs - windowMs && it.timestamp <= nowMs }
            .filter { it.id !in linkedTransactionIds && it.id !in dismissedTransactionIds }
            .mapNotNull { transaction ->
                val body = bodies[transaction.rawSmsId].orEmpty()
                transaction.takeIf { CashAtmSignal.matches(it, body) }?.let { CashAtmSuggestion(it, body) }
            }.sortedByDescending { it.transaction.timestamp }
            .toList()
}
