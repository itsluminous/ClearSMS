package app.clearsms.ui.finance

import app.clearsms.data.db.TransactionEntity
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.domain.model.TransactionType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Read-time pairing of a card-funded receipt with its card alert ([ReceiptEchoPairing]). */
class ReceiptEchoPairingTest {
    private val minute = 60_000L
    private val cardIds = setOf(10L, 20L)

    private fun alert(
        id: Long,
        amount: Double = 500.0,
        at: Long = 0,
        accountId: Long = 10,
        reference: String? = null,
        currency: String = "INR",
    ) = TransactionEntity(
        id = id,
        amount = amount,
        currency = currency,
        type = TransactionType.DEBIT,
        merchantName = "SAMPLEPAY",
        accountNumber = if (accountId == 10L) "1111" else "2222",
        bankName = "EXAMPLEBANK",
        accountId = accountId,
        timestamp = at,
        referenceNumber = reference,
        rawSmsId = id,
    )

    private fun receipt(
        id: Long,
        amount: Double = 500.0,
        at: Long = 2 * minute,
        cardPayment: Boolean = true,
        reference: String? = null,
        type: TransactionType = TransactionType.DEBIT,
    ) = TransactionEntity(
        id = id,
        amount = amount,
        type = type,
        merchantName = "Sample Biller",
        accountNumber = "",
        bankName = "",
        timestamp = at,
        referenceNumber = reference,
        rawSmsId = id,
        cardPayment = cardPayment,
    )

    private fun echoed(vararg rows: TransactionEntity) =
        ReceiptEchoPairing.echoedReceiptIds(rows.toList(), isCounted = { true }) { it.accountId in cardIds }

    private val cards = MonthSummary.CardIdentity(ids = cardIds, numberBankPairs = emptySet())

    @Test
    fun `a card-funded receipt pairs with the one card alert near it`() {
        assertThat(echoed(alert(1), receipt(2))).containsExactly(2L)
    }

    @Test
    fun `either arrival order pairs`() {
        assertThat(echoed(receipt(1, at = 0), alert(2, at = 14 * minute))).containsExactly(1L)
    }

    @Test
    fun `a receipt that does not name a funding card never pairs`() {
        assertThat(echoed(alert(1), receipt(2, cardPayment = false))).isEmpty()
    }

    @Test
    fun `an alert that is neither on a known card nor a card transaction never absorbs a receipt`() {
        assertThat(echoed(alert(1, accountId = 99), receipt(2))).isEmpty()
    }

    @Test
    fun `a card alert from an issuer with no account row still pairs by its own card evidence`() {
        val unknownIssuer = alert(1, accountId = 99).copy(accountId = null, bankName = "", cardPayment = true)
        assertThat(echoed(unknownIssuer, receipt(2))).containsExactly(2L)
    }

    @Test
    fun `a card-funded row that names a last-4 is an alert, never a receipt`() {
        val withTail = receipt(2).copy(accountNumber = "3333")
        assertThat(ReceiptEchoPairing.isCardFundedReceipt(withTail)).isFalse()
        assertThat(echoed(alert(1), withTail)).isEmpty()
    }

    @Test
    fun `outside the window, other amount, currency or direction never pair`() {
        assertThat(echoed(alert(1), receipt(2, at = 16 * minute))).isEmpty()
        assertThat(echoed(alert(1), receipt(2, amount = 501.0))).isEmpty()
        assertThat(echoed(alert(1, currency = "LKR"), receipt(2))).isEmpty()
        assertThat(echoed(alert(1), receipt(2, type = TransactionType.CREDIT))).isEmpty()
    }

    @Test
    fun `differing valid references are two payments, a shared one pairs`() {
        assertThat(echoed(alert(1, reference = "REF111111"), receipt(2, reference = "REF222222"))).isEmpty()
        assertThat(echoed(alert(1, reference = "REF111111"), receipt(2, reference = "ref111111"))).containsExactly(2L)
    }

    @Test
    fun `two receipts for one alert are ambiguous and neither pairs`() {
        assertThat(echoed(alert(1), receipt(2, at = 2 * minute), receipt(3, at = 6 * minute))).isEmpty()
    }

    @Test
    fun `one receipt near two alerts is ambiguous and does not pair`() {
        assertThat(echoed(alert(1, at = 0), alert(2, at = 10 * minute, accountId = 20), receipt(3, at = 11 * minute))).isEmpty()
    }

    @Test
    fun `independent pairs pair independently`() {
        val rows =
            arrayOf(
                alert(1, amount = 100.0, at = 0),
                receipt(2, amount = 100.0, at = minute),
                alert(3, amount = 200.0, at = 2 * minute),
                receipt(4, amount = 200.0, at = 3 * minute),
            )
        assertThat(echoed(*rows)).containsExactly(2L, 4L)
    }

    @Test
    fun `a receipt whose own alert is excluded never falls through to another same-amount alert`() {
        // Payment 1: a TRANSFER-categorised card alert (excluded) and its receipt.
        // Payment 2: an unrelated same-amount card spend 8 minutes later.
        val excludedAlert = alert(1, at = 0).copy(category = MerchantCategory.TRANSFER)
        val rows = listOf(excludedAlert, receipt(2, at = 2 * minute), alert(3, at = 8 * minute, accountId = 20))
        assertThat(MonthSummary.compute(rows, cards).debits).isEqualTo(1000.0)
    }

    @Test
    fun `an excluded receipt is never the one paired away`() {
        val excludedReceipt = receipt(2).copy(category = MerchantCategory.TRANSFER)
        val totals = MonthSummary.compute(listOf(alert(1), excludedReceipt), cards)
        assertThat(totals.debits).isEqualTo(500.0)
        assertThat(totals.excludedCount).isEqualTo(1)
    }

    @Test
    fun `a competing alert just before the month still makes the pairing ambiguous`() {
        // The month starts at t = 0. An excluded alert (its receipt's own
        // payment) sits 5 minutes before it; an unrelated same-amount card
        // spend sits inside the month.
        val excludedAlert = alert(1, at = -5 * minute).copy(category = MerchantCategory.TRANSFER)
        val inMonth = listOf(receipt(2, at = minute), alert(3, at = 5 * minute, accountId = 20))
        val totals = MonthSummary.compute(inMonth, cards, pairingRows = inMonth + excludedAlert)
        assertThat(totals.debits).isEqualTo(1000.0)
    }

    @Test
    fun `a receipt just after the month starts pairs with its alert just before, counted once overall`() {
        val lastMonthAlert = alert(1, at = -3 * minute)
        val thisMonthReceipt = receipt(2, at = 2 * minute)
        val all = listOf(lastMonthAlert, thisMonthReceipt)
        // This month: only the receipt is in it, and it is the echo.
        assertThat(MonthSummary.compute(listOf(thisMonthReceipt), cards, pairingRows = all).debits).isEqualTo(0.0)
        // Last month: the alert carries the payment.
        assertThat(MonthSummary.compute(listOf(lastMonthAlert), cards, pairingRows = all).debits).isEqualTo(500.0)
    }

    @Test
    fun `month total counts a paired payment once and keeps an excluded alert's receipt`() {
        val paired = MonthSummary.compute(listOf(alert(1), receipt(2)), cards)
        assertThat(paired.debits).isEqualTo(500.0)
        assertThat(paired.excludedCount).isEqualTo(1)

        // A merchant-less card line is excluded, so its receipt must stay counted.
        val merchantless = alert(1).copy(merchantName = null)
        assertThat(MonthSummary.compute(listOf(merchantless, receipt(2)), cards).debits).isEqualTo(500.0)

        // A TRANSFER alert is excluded too: the receipt carries the spend.
        val transfer = alert(1).copy(category = MerchantCategory.TRANSFER)
        assertThat(MonthSummary.compute(listOf(transfer, receipt(2)), cards).debits).isEqualTo(500.0)
    }
}
