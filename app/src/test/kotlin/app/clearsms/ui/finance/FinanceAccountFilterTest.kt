package app.clearsms.ui.finance

import app.clearsms.data.db.AccountEntity
import app.clearsms.data.db.TransactionEntity
import app.clearsms.domain.model.AccountType
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.domain.model.TransactionType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FinanceAccountFilterTest {
    private val personal = account(1, "Bank A", "1234")
    private val office = account(2, "Bank A", "5678")
    private val otherBank = account(3, "Bank B", "1234")
    private val card = account(4, "Bank A", "9999", AccountType.CREDIT_CARD)
    private val accounts = listOf(personal, office, otherBank, card)
    private val personalKey = checkNotNull(FinanceAccountKey.from(personal))
    private val officeKey = checkNotNull(FinanceAccountKey.from(office))
    private val cardKey = checkNotNull(FinanceAccountKey.from(card))

    private val selection =
        FinanceAccountSelection(
            scope = FinanceAccountScope.PERSONAL,
            groups =
                mapOf(
                    personalKey to FinanceAccountGroup.PERSONAL,
                    officeKey to FinanceAccountGroup.BUSINESS,
                    cardKey to FinanceAccountGroup.PERSONAL,
                ),
        )

    private fun account(
        id: Long,
        bank: String,
        number: String,
        type: AccountType = AccountType.SAVINGS,
    ) = AccountEntity(id = id, accountNumber = number, bankName = bank, type = type, lastUpdated = 0L)

    private fun tx(
        id: Long,
        account: AccountEntity,
        linkedId: Long? = account.id,
        amount: Double = 100.0,
        type: TransactionType = TransactionType.DEBIT,
        category: MerchantCategory = MerchantCategory.OTHER,
    ) = TransactionEntity(
        id = id,
        amount = amount,
        type = type,
        merchantName = "Test merchant",
        accountNumber = account.accountNumber,
        bankName = account.bankName,
        accountId = linkedId,
        timestamp = 1_700_000_000_000L + id,
        category = category,
        rawSmsId = id,
    )

    @Test
    fun `all scope preserves every original row including unidentified rows`() {
        val rows = listOf(tx(1, personal), tx(2, office), tx(3, otherBank, linkedId = null), tx(4, personal, linkedId = 99))
        val result = FinanceAccountFilter.apply(accounts, rows, FinanceAccountSelection())
        assertThat(result.accounts).isEqualTo(accounts)
        assertThat(result.transactions).isEqualTo(rows)
    }

    @Test
    fun `personal scope excludes business and unclassified accounts`() {
        val rows = listOf(tx(1, personal), tx(2, office), tx(3, otherBank), tx(4, card))
        val result = FinanceAccountFilter.apply(accounts, rows, selection)
        assertThat(result.accounts).containsExactly(personal, card).inOrder()
        assertThat(result.transactions.map { it.id }).containsExactly(1L, 4L).inOrder()
    }

    @Test
    fun `legacy rows match exact bank and number and linked IDs take precedence`() {
        val rows =
            listOf(
                tx(1, personal, linkedId = null),
                tx(2, otherBank, linkedId = null),
                tx(3, personal, linkedId = 99),
                tx(4, personal, linkedId = office.id),
                tx(5, office, linkedId = personal.id),
                tx(6, personal, linkedId = null).copy(bankName = ""),
            )
        val result = FinanceAccountFilter.apply(accounts, rows, selection)
        assertThat(result.transactions.map { it.id }).containsExactly(1L, 5L).inOrder()
    }

    @Test
    fun `explicit empty custom selection never falls back to all`() {
        val result =
            FinanceAccountFilter.apply(
                accounts,
                listOf(tx(1, personal)),
                selection.copy(scope = FinanceAccountScope.CUSTOM),
            )
        assertThat(result.accounts).isEmpty()
        assertThat(result.transactions).isEmpty()
    }

    @Test
    fun `custom selection can combine personal and business without adding new accounts`() {
        val result =
            FinanceAccountFilter.apply(
                accounts,
                listOf(tx(1, personal), tx(2, office), tx(3, otherBank), tx(4, card)),
                selection.copy(scope = FinanceAccountScope.CUSTOM, customAccounts = setOf(personalKey, officeKey)),
            )
        assertThat(result.accounts).containsExactly(personal, office)
        assertThat(result.transactions.map { it.id }).containsExactly(1L, 2L)
    }

    @Test
    fun `account classification survives a changed database row ID`() {
        val rebuilt = personal.copy(id = 10)
        val result = FinanceAccountFilter.apply(listOf(rebuilt), listOf(tx(1, rebuilt)), selection)
        assertThat(result.accounts).containsExactly(rebuilt)
        assertThat(result.transactions.map { it.id }).containsExactly(1L)
    }

    @Test
    fun `ambiguous legacy owner stays outside selected scopes`() {
        val duplicate = personal.copy(id = 20)
        val result =
            FinanceAccountFilter.apply(
                accounts + duplicate,
                listOf(tx(1, personal, linkedId = null)),
                selection,
            )
        assertThat(result.accounts).doesNotContain(personal)
        assertThat(result.transactions).isEmpty()
    }

    @Test
    fun `scoped totals preserve existing card and transfer exclusions`() {
        val rows =
            listOf(
                tx(1, personal, amount = 5000.0, type = TransactionType.CREDIT),
                tx(2, personal, amount = 1000.0),
                tx(3, office, amount = 900000.0),
                tx(4, card, amount = 500.0),
                tx(5, card, amount = 500.0, type = TransactionType.CREDIT),
                tx(6, personal, amount = 800.0, category = MerchantCategory.TRANSFER),
            )
        val scoped = FinanceAccountFilter.apply(accounts, rows, selection)
        val totals = MonthSummary.compute(scoped.transactions, MonthSummary.cardIdentity(accounts))
        assertThat(totals.credits).isEqualTo(5000.0)
        assertThat(totals.debits).isEqualTo(1500.0)
        assertThat(totals.net).isEqualTo(3500.0)
        assertThat(totals.txCount).isEqualTo(3)
        assertThat(totals.excludedCount).isEqualTo(2)
    }
}
