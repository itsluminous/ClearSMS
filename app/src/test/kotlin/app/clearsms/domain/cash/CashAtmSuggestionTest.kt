package app.clearsms.domain.cash

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.TransactionEntity
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.domain.model.TransactionType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CashAtmSuggestionTest {
    @Test
    fun `only recent unlinked non-dismissed debits with ATM evidence are suggested once`() {
        val now = 1_000_000_000L
        val atm = transaction(1, now - 1_000)
        val old = transaction(2, now - 61L * 24 * 60 * 60 * 1000)
        val credit = transaction(3, now - 1_000, type = TransactionType.CREDIT)
        val generic = transaction(4, now - 1_000)
        val result =
            CashAtmSuggestionFilter.filter(
                transactions = listOf(atm, old, credit, generic),
                bodies =
                    mapOf(
                        1L to "Rs 500 withdrawn from account at ATM",
                        2L to "ATM cash withdrawal",
                        3L to "ATM",
                        4L to "Paid at shop",
                    ),
                linkedMessageIds = setOf(5L),
                dismissedMessageIds = emptySet(),
                nowMs = now,
            )

        assertThat(result.map { it.transaction.id }).containsExactly(1L)
    }

    @Test
    fun `linked and dismissed withdrawals are excluded`() {
        val now = 1_000_000_000L
        val linked = transaction(1, now - 1_000)
        val dismissed = transaction(2, now - 1_000)

        val result =
            CashAtmSuggestionFilter.filter(
                transactions = listOf(linked, dismissed),
                bodies = mapOf(1L to "ATM cash withdrawal", 2L to "ATM cash withdrawal"),
                linkedMessageIds = setOf(1L),
                dismissedMessageIds = setOf(2L),
                nowMs = now,
            )

        assertThat(result).isEmpty()
    }

    @Test
    fun `ATM and withdrawal alert wording is recognized from the message body or merchant`() {
        val now = 1_000_000_000L
        val cardAlert = transaction(1, now - 1_000)
        val accountAlert = transaction(2, now - 2_000)
        val merchantOnly = transaction(3, now - 3_000, merchant = "Withdrawal at CITY ATM")

        val result =
            CashAtmSuggestionFilter.filter(
                transactions = listOf(cardAlert, accountAlert, merchantOnly),
                bodies =
                    mapOf(
                        1L to "Withdrawal at CITY ATM LK for LKR 20,000.00 on 06/10/23 03:24 PM from card ending #6323.",
                        2L to "POS/ATM Transaction Rs 3053.27 From A/C No XXXXXXXXXX368",
                    ),
                linkedMessageIds = emptySet(),
                dismissedMessageIds = emptySet(),
                nowMs = now,
            )

        assertThat(result.map { it.transaction.id }).containsExactly(1L, 2L, 3L).inOrder()
    }

    @Test
    fun `stable message key keeps linked and dismissed suggestions hidden after resort`() {
        val now = 1_000_000_000L
        val replacedLinked = transaction(id = 101L, rawSmsId = 11L, timestamp = now - 1_000)
        val replacedDismissed = transaction(id = 102L, rawSmsId = 12L, timestamp = now - 2_000)

        val linkedResult =
            CashAtmSuggestionFilter.filter(
                transactions = listOf(replacedLinked),
                bodies = mapOf(11L to "ATM cash withdrawal"),
                linkedMessageIds = setOf(11L),
                dismissedMessageIds = emptySet(),
                nowMs = now,
            )
        val dismissedResult =
            CashAtmSuggestionFilter.filter(
                transactions = listOf(replacedDismissed),
                bodies = mapOf(12L to "ATM cash withdrawal"),
                linkedMessageIds = emptySet(),
                dismissedMessageIds = setOf(12L),
                nowMs = now,
            )

        assertThat(linkedResult).isEmpty()
        assertThat(dismissedResult).isEmpty()
    }

    @Test
    fun `bare ATM or withdrawal wording is not suggested`() {
        val now = 1_000_000_000L
        val result =
            CashAtmSuggestionFilter.filter(
                transactions = listOf(transaction(1, now - 1_000), transaction(2, now - 2_000)),
                bodies =
                    mapOf(
                        1L to "Withdrawal of your application is being processed",
                        2L to "ATM card will be replaced next month",
                    ),
                linkedMessageIds = emptySet(),
                dismissedMessageIds = emptySet(),
                nowMs = now,
            )

        assertThat(result).isEmpty()
    }

    private fun transaction(
        id: Long,
        timestamp: Long,
        type: TransactionType = TransactionType.DEBIT,
        merchant: String? = null,
        rawSmsId: Long = id,
    ) = TransactionEntity(
        id = id,
        amount = 500.0,
        type = type,
        merchantName = merchant,
        accountNumber = "1234",
        bankName = "Test Bank",
        timestamp = timestamp,
        category = MerchantCategory.OTHER,
        rawSmsId = rawSmsId,
    )
}
