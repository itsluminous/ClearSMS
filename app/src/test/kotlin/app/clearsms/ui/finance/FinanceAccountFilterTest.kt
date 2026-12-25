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
    private val unknownBank = account(5, "", "4444")
    private val accounts = listOf(personal, office, otherBank, card, unknownBank)

    private fun key(account: AccountEntity) = checkNotNull(FinanceAccountKey.from(account))

    private val selection =
        FinanceAccountSelection(
            scope = FinanceAccountScope.PERSONAL,
            groups =
                mapOf(
                    key(personal) to FinanceAccountGroup.PERSONAL,
                    key(office) to FinanceAccountGroup.BUSINESS,
                    key(card) to FinanceAccountGroup.PERSONAL,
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

    private fun inGroup(
        group: FinanceAccountGroup,
        rows: List<TransactionEntity>,
        value: FinanceAccountSelection = selection,
    ) = FinanceAccountFilter.transactionsIn(group, accounts, rows, value).map { it.id }

    @Test
    fun `a group keeps only its own accounts' transactions`() {
        val rows = listOf(tx(1, personal), tx(2, office), tx(3, otherBank), tx(4, card))
        assertThat(inGroup(FinanceAccountGroup.PERSONAL, rows)).containsExactly(1L, 4L).inOrder()
        assertThat(inGroup(FinanceAccountGroup.BUSINESS, rows)).containsExactly(2L)
        assertThat(inGroup(FinanceAccountGroup.OTHER, rows)).isEmpty()
    }

    @Test
    fun `legacy unlinked rows match the exact bank and number, and a linked id wins`() {
        val rows =
            listOf(
                tx(1, personal, linkedId = null),
                tx(2, otherBank, linkedId = null),
                tx(3, personal, linkedId = 99),
                tx(4, personal, linkedId = office.id),
                tx(5, office, linkedId = personal.id),
            )
        assertThat(inGroup(FinanceAccountGroup.PERSONAL, rows)).containsExactly(1L, 5L).inOrder()
    }

    @Test
    fun `the same last four digits at another bank stay separate`() {
        val rows = listOf(tx(1, personal, linkedId = null), tx(2, otherBank, linkedId = null))
        assertThat(inGroup(FinanceAccountGroup.PERSONAL, rows)).containsExactly(1L)
    }

    @Test
    fun `an account with an unknown bank has no key, so it counts in all accounts only`() {
        // Ingestion renames an "Unknown bank" row in place once its bank is
        // known; a key taken before that would go stale and lose the group.
        assertThat(FinanceAccountKey.from(unknownBank)).isNull()
        assertThat(selection.usedGroups(listOf(unknownBank))).isEmpty()
        val rows = listOf(tx(1, unknownBank), tx(2, unknownBank, linkedId = null))
        for (group in FinanceAccountGroup.entries) assertThat(inGroup(group, rows)).isEmpty()
    }

    @Test
    fun `a transaction with no account number belongs to no group`() {
        val orphan = tx(1, personal, linkedId = null).copy(accountNumber = "")
        assertThat(inGroup(FinanceAccountGroup.PERSONAL, listOf(orphan))).isEmpty()
    }

    @Test
    fun `a group survives a changed database row id`() {
        val rebuilt = personal.copy(id = 10)
        val result = FinanceAccountFilter.transactionsIn(FinanceAccountGroup.PERSONAL, listOf(rebuilt), listOf(tx(1, rebuilt)), selection)
        assertThat(result.map { it.id }).containsExactly(1L)
    }

    @Test
    fun `scoped totals keep the card and transfer exclusions`() {
        val rows =
            listOf(
                tx(1, personal, amount = 5000.0, type = TransactionType.CREDIT),
                tx(2, personal, amount = 1000.0),
                tx(3, office, amount = 900000.0),
                tx(4, card, amount = 500.0),
                tx(5, card, amount = 500.0, type = TransactionType.CREDIT),
                tx(6, personal, amount = 800.0, category = MerchantCategory.TRANSFER),
            )
        val scoped = FinanceAccountFilter.transactionsIn(FinanceAccountGroup.PERSONAL, accounts, rows, selection)
        val totals = MonthSummary.compute(scoped, MonthSummary.cardIdentity(accounts))
        assertThat(totals.credits).isEqualTo(5000.0)
        assertThat(totals.debits).isEqualTo(1500.0)
        assertThat(totals.excludedCount).isEqualTo(2)
    }

    @Test
    fun `the default selection is all accounts with no selector`() {
        val none = FinanceAccountSelection()
        assertThat(none.effectiveScope(accounts)).isEqualTo(FinanceAccountScope.ALL)
        assertThat(none.usedGroups(accounts)).isEmpty()
    }

    @Test
    fun `a scope whose group holds no existing account falls back to all`() {
        assertThat(selection.copy(scope = FinanceAccountScope.OTHER).effectiveScope(accounts)).isEqualTo(FinanceAccountScope.ALL)
        assertThat(selection.effectiveScope(accounts)).isEqualTo(FinanceAccountScope.PERSONAL)
        // The grouped accounts are gone: back to all, not an empty card.
        assertThat(selection.effectiveScope(listOf(otherBank))).isEqualTo(FinanceAccountScope.ALL)
    }

    @Test
    fun `used groups list only groups that hold an account, in a fixed order`() {
        assertThat(selection.usedGroups(accounts))
            .containsExactly(FinanceAccountGroup.PERSONAL, FinanceAccountGroup.BUSINESS)
            .inOrder()
    }

    @Test
    fun `nicknames are trimmed, cut to length and cleared when blank`() {
        val k = key(personal)
        val long = "x".repeat(FinanceAccountSelection.MAX_LABEL_LENGTH + 10)
        assertThat(selection.withLabel(k, "  Self  ").accountLabels[k]).isEqualTo("Self")
        assertThat(selection.withLabel(k, long).accountLabels[k]).hasLength(FinanceAccountSelection.MAX_LABEL_LENGTH)
        assertThat(selection.withLabel(k, "Self").withLabel(k, "   ").accountLabels).doesNotContainKey(k)
    }

    @Test
    fun `emptying the stored scope's group resets the scope to all`() {
        val business = selection.copy(scope = FinanceAccountScope.BUSINESS)
        val emptied = business.withGroup(key(office), null)
        assertThat(emptied.scope).isEqualTo(FinanceAccountScope.ALL)
        // Grouping an account as Business again does not re-narrow the figures.
        assertThat(emptied.withGroup(key(otherBank), FinanceAccountGroup.BUSINESS).scope).isEqualTo(FinanceAccountScope.ALL)
        // Moving the last Business account to another group also empties it.
        assertThat(business.withGroup(key(office), FinanceAccountGroup.OTHER).scope).isEqualTo(FinanceAccountScope.ALL)
        // Emptying a different group keeps the chosen scope.
        assertThat(business.withGroup(key(personal), null).withGroup(key(card), null).scope).isEqualTo(FinanceAccountScope.BUSINESS)
    }

    @Test
    fun `a key cannot be built with a blank part`() {
        assertThat(runCatching { FinanceAccountKey("", "1234") }.isFailure).isTrue()
        assertThat(FinanceAccountKey.from("Bank A", " ")).isNull()
    }

    @Test
    fun `removing a group leaves the other groups alone`() {
        val value = selection.withGroup(key(personal), null)
        assertThat(value.groups).doesNotContainKey(key(personal))
        assertThat(value.groups).containsEntry(key(office), FinanceAccountGroup.BUSINESS)
    }
}
