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
    private val withdrawalAtPattern = Regex("(?i)\\bwithdrawal\\s+at\\b")
    private val withdrawnFromAtmPattern = Regex("(?i)\\bwithdrawn\\s+from\\b[\\s\\S]{0,80}\\batm\\b")
    private val posAtmPattern = Regex("(?i)\\bPOS/ATM\\b")
    private val atmActionPattern = Regex("(?i)\\bATM\\s+(?:withdrawal|transaction|cash)\\b")

    fun matches(
        transaction: TransactionEntity,
        body: String,
    ): Boolean =
        transaction.type == TransactionType.DEBIT &&
            (
                transaction.merchantName?.contains("atm", ignoreCase = true) == true ||
                    withdrawalAtPattern.containsMatchIn(transaction.merchantName.orEmpty()) ||
                    withdrawalAtPattern.containsMatchIn(body) ||
                    withdrawnFromAtmPattern.containsMatchIn(body) ||
                    posAtmPattern.containsMatchIn(body) ||
                    atmActionPattern.containsMatchIn(body) ||
                    cashPattern.containsMatchIn(body)
            )
}

object CashAtmSuggestionFilter {
    fun filter(
        transactions: List<TransactionEntity>,
        bodies: Map<Long, String>,
        linkedMessageIds: Set<Long>,
        dismissedMessageIds: Set<Long>,
        nowMs: Long,
        windowMs: Long = 60L * 24 * 60 * 60 * 1000,
    ): List<CashAtmSuggestion> =
        transactions
            .asSequence()
            .filter { it.type == TransactionType.DEBIT && it.timestamp >= nowMs - windowMs && it.timestamp <= nowMs }
            .filter { it.rawSmsId !in linkedMessageIds && it.rawSmsId !in dismissedMessageIds }
            .mapNotNull { transaction ->
                val body = bodies[transaction.rawSmsId].orEmpty()
                transaction.takeIf { CashAtmSignal.matches(it, body) }?.let { CashAtmSuggestion(it, body) }
            }.sortedByDescending { it.transaction.timestamp }
            .toList()
}
