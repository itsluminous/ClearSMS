package app.clearsms.ui.finance

import app.clearsms.data.db.AccountEntity
import app.clearsms.domain.model.AccountType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Duration

class BankBalanceSummaryTest {
    private val now = 1_800_000_000_000L

    private fun account(
        id: Long,
        balance: Double?,
        currency: String = "INR",
        type: AccountType = AccountType.SAVINGS,
        lastUpdated: Long = now,
    ) = AccountEntity(
        id = id,
        accountNumber = id.toString(),
        bankName = "Test bank",
        type = type,
        currency = currency,
        lastKnownBalance = balance,
        lastUpdated = lastUpdated,
    )

    @Test
    fun `adds reported balances and excludes card and wallet accounts`() {
        val rows =
            listOf(
                account(1, 85000.0),
                account(2, 125000.0),
                account(3, 50000.0, type = AccountType.CREDIT_CARD),
                account(4, 100.0, type = AccountType.WALLET),
            )
        val result = BankBalanceSummary.compute(rows, now).single()
        assertThat(result.amount).isEqualTo(210000.0)
        assertThat(result.accountCount).isEqualTo(2)
        assertThat(result.reportedCount).isEqualTo(2)
    }

    @Test
    fun `missing balances are not treated as zero and older accounts are identified`() {
        val rows =
            listOf(
                account(1, 1000.0, lastUpdated = now - Duration.ofDays(366).toMillis()),
                account(2, null),
                account(3, Double.NaN),
            )
        val result = BankBalanceSummary.compute(rows, now).single()
        assertThat(result.amount).isEqualTo(1000.0)
        assertThat(result.reportedCount).isEqualTo(1)
        assertThat(result.accountCount).isEqualTo(3)
        assertThat(result.olderAccountCount).isEqualTo(1)
    }

    @Test
    fun `no reported balance is unavailable rather than a fabricated zero`() {
        assertThat(BankBalanceSummary.compute(listOf(account(1, null)), now).single().amount).isNull()
        assertThat(BankBalanceSummary.compute(listOf(account(1, 0.0)), now).single().amount).isEqualTo(0.0)
    }

    @Test
    fun `currencies stay separate and negative balances are preserved`() {
        val rows = listOf(account(1, 1000.0), account(2, -150.0), account(3, 500.0, currency = "USD"))
        val result = BankBalanceSummary.compute(rows, now).associateBy { it.currency }
        assertThat(result.getValue("INR").amount).isEqualTo(850.0)
        assertThat(result.getValue("USD").amount).isEqualTo(500.0)
    }

    @Test
    fun `empty bank scope has no balance summary`() {
        assertThat(BankBalanceSummary.compute(emptyList(), now)).isEmpty()
    }
}
