package app.clearsms.domain.cash

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.domain.model.MerchantCategory
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class CashBalanceMathTest {
    private val zone = ZoneId.of("Asia/Colombo")
    private val currency = "INR"

    @Test
    fun `balance includes adjustments, month totals leave them out and other currencies are only counted`() {
        val now = Instant.parse("2026-11-15T10:00:00Z")
        val entries =
            listOf(
                entry(100.0, CashEntryKind.IN, "2026-11-01T00:00:00Z"),
                entry(25.0, CashEntryKind.OUT, "2026-11-02T00:00:00Z"),
                entry(10.0, CashEntryKind.ADJUSTMENT_OUT, "2026-11-03T00:00:00Z"),
                entry(5.0, CashEntryKind.IN, "2026-10-31T23:59:00Z"),
                entry(200.0, CashEntryKind.IN, "2026-11-04T00:00:00Z", "USD"),
            )

        val result = CashBalanceMath.summary(entries, currency, now, zone)

        assertThat(result.balance).isEqualTo(70.0)
        assertThat(result.monthIn).isEqualTo(105.0)
        assertThat(result.monthOut).isEqualTo(25.0)
        assertThat(result.otherCurrencyCount).isEqualTo(1)
    }

    @Test
    fun `the wallet currency is the newest entry's, else the home currency`() {
        assertThat(CashBalanceMath.walletCurrency(emptyList(), "EUR")).isEqualTo("EUR")
        val entries =
            listOf(
                entry(1.0, CashEntryKind.IN, "2026-11-01T00:00:00Z", "INR"),
                entry(1.0, CashEntryKind.IN, "2026-11-02T00:00:00Z", "EUR"),
            )
        assertThat(CashBalanceMath.walletCurrency(entries, "USD")).isEqualTo("EUR")
    }

    @Test
    fun `adjustment points in the direction needed to reach the count`() {
        assertThat(CashBalanceMath.adjustmentKind(100.0, 125.0, "INR")).isEqualTo(CashEntryKind.ADJUSTMENT_IN)
        assertThat(CashBalanceMath.adjustmentKind(100.0, 75.0, "INR")).isEqualTo(CashEntryKind.ADJUSTMENT_OUT)
        assertThat(CashBalanceMath.adjustmentKind(100.0, 100.0, "INR")).isNull()
    }

    @Test
    fun `typed amounts read a single separator as the decimal mark`() {
        assertThat(CashAmountInput.parse("12.5", "EUR")).isEqualTo(12.5)
        assertThat(CashAmountInput.parse("12,50", "EUR")).isEqualTo(12.5)
        assertThat(CashAmountInput.parse("12,5", "INR")).isEqualTo(12.5)
        assertThat(CashAmountInput.parse("12.50", "INR")).isEqualTo(12.5)
        assertThat(CashAmountInput.parse("1.250", "KWD")).isEqualTo(1.25)
    }

    @Test
    fun `typed amounts read grouping that can only be grouping`() {
        assertThat(CashAmountInput.parse("1,500", "INR")).isEqualTo(1500.0)
        assertThat(CashAmountInput.parse("1.500", "EUR")).isEqualTo(1500.0)
        assertThat(CashAmountInput.parse("1.500", "JPY")).isEqualTo(1500.0)
        assertThat(CashAmountInput.parse("1,00,000", "INR")).isEqualTo(100000.0)
        assertThat(CashAmountInput.parse("1,500.50", "INR")).isEqualTo(1500.5)
        assertThat(CashAmountInput.parse("1.500,50", "EUR")).isEqualTo(1500.5)
        assertThat(CashAmountInput.parse(" 2 500 ", "PLN")).isEqualTo(2500.0)
    }

    @Test
    fun `typed amounts reject junk, zero, negatives and fractions the currency cannot hold`() {
        assertThat(CashAmountInput.parse("", "INR")).isNull()
        assertThat(CashAmountInput.parse("0", "INR")).isNull()
        assertThat(CashAmountInput.parse("-1", "INR")).isNull()
        assertThat(CashAmountInput.parse("cash", "INR")).isNull()
        assertThat(CashAmountInput.parse("12.", "INR")).isNull()
        assertThat(CashAmountInput.parse("12,5555", "EUR")).isNull()
        assertThat(CashAmountInput.parse("1500.5", "JPY")).isNull()
        assertThat(CashAmountInput.parseNonNegative("0", "INR")).isEqualTo(0.0)
    }

    @Test
    fun `malformed grouping and doubled keys are refused, never read as a bigger amount`() {
        for (text in listOf("12..50", "12,,50", "1.5.0", "1,2,3", "1,5.5", "1,50,0")) {
            assertThat(CashAmountInput.parse(text, "INR")).isNull()
        }
        assertThat(CashAmountInput.problem("12..50", "INR")).isEqualTo(CashAmountProblem.NOT_A_NUMBER)
        assertThat(CashAmountInput.problem("12,5555", "EUR")).isEqualTo(CashAmountProblem.TOO_MANY_DECIMALS)
        assertThat(CashAmountInput.problem("0", "INR")).isEqualTo(CashAmountProblem.ZERO)
        assertThat(CashAmountInput.problem("0", "INR", allowZero = true)).isNull()
    }

    @Test
    fun `three decimal currencies take their own mark as decimal and refuse the other`() {
        assertThat(CashAmountInput.parse("1.500", "KWD")).isEqualTo(1.5)
        assertThat(CashAmountInput.parse("1,234.567", "KWD")).isEqualTo(1234.567)
        assertThat(CashAmountInput.parse("1,25", "KWD")).isEqualTo(1.25)
        assertThat(CashAmountInput.parse("1500", "KWD")).isEqualTo(1500.0)
        assertThat(CashAmountInput.parse("1,500", "KWD")).isNull()
        assertThat(CashAmountInput.problem("1,500", "KWD")).isEqualTo(CashAmountProblem.AMBIGUOUS)
    }

    @Test
    fun `a zero led group is never read as thousands`() {
        for (currency in listOf("INR", "EUR", "JPY", "KWD")) {
            for (text in listOf("0.500", "0,500", "00.500", "012.500")) {
                assertThat(CashAmountInput.parse(text, currency)).isNotEqualTo(500.0)
                assertThat(CashAmountInput.parse(text, currency)).isNotEqualTo(12500.0)
            }
        }
        assertThat(CashAmountInput.problem("0.500", "INR")).isEqualTo(CashAmountProblem.TOO_MANY_DECIMALS)
        assertThat(CashAmountInput.problem("1234.500", "INR")).isEqualTo(CashAmountProblem.TOO_MANY_DECIMALS)
        assertThat(CashAmountInput.parse("1.500", "INR")).isEqualTo(1500.0)
    }

    @Test
    fun `huge amounts are refused instead of becoming Infinity`() {
        assertThat(CashAmountInput.parse("9".repeat(400), "INR")).isNull()
        assertThat(CashAmountInput.problem("9".repeat(400), "INR")).isEqualTo(CashAmountProblem.TOO_LARGE)
        assertThat(CashAmountInput.problem("1000000000001", "INR")).isEqualTo(CashAmountProblem.TOO_LARGE)
        assertThat(CashAmountInput.parse("1000000000000", "INR")).isEqualTo(1e12)
    }

    @Test
    fun `arabic indic digits and the arabic decimal mark are read`() {
        assertThat(CashAmountInput.parse("\u0661\u0662\u066b\u0665", "AED")).isEqualTo(12.5)
        // The Arabic decimal mark is always decimal, the grouping mark never.
        assertThat(CashAmountInput.problem("\u0661\u066b\u0665\u0660\u0660", "AED")).isEqualTo(CashAmountProblem.TOO_MANY_DECIMALS)
        assertThat(CashAmountInput.parse("\u0661\u066c\u0665\u0660\u0660", "AED")).isEqualTo(1500.0)
        assertThat(CashAmountInput.parse("12\u066c50", "AED")).isNull()
    }

    @Test
    fun `an edited adjustment stays an adjustment in either direction`() {
        assertThat(CashBalanceMath.editedKind(CashEntryKind.ADJUSTMENT_OUT, isIn = true)).isEqualTo(CashEntryKind.ADJUSTMENT_IN)
        assertThat(CashBalanceMath.editedKind(CashEntryKind.ADJUSTMENT_IN, isIn = true)).isEqualTo(CashEntryKind.ADJUSTMENT_IN)
        assertThat(CashBalanceMath.editedKind(CashEntryKind.OUT, isIn = true)).isEqualTo(CashEntryKind.IN)
        assertThat(CashBalanceMath.editedKind(null, isIn = false)).isEqualTo(CashEntryKind.OUT)
    }

    @Test
    fun `a count difference under half the smallest unit writes nothing`() {
        assertThat(CashBalanceMath.adjustmentKind(1.000, 1.004, "KWD")).isEqualTo(CashEntryKind.ADJUSTMENT_IN)
        assertThat(CashBalanceMath.adjustmentKind(1.000, 1.0004, "KWD")).isNull()
        assertThat(CashBalanceMath.adjustmentKind(100.0, 100.4, "JPY")).isNull()
    }

    @Test
    fun `the edit prefill reads back as the same amount in every currency`() {
        for ((amount, code) in listOf(
            12.5 to "INR",
            12.5 to "EUR",
            12.5 to "PLN",
            12.5 to "RUB",
            1500.0 to "JPY",
            1.25 to "KWD",
            1500.0 to "EUR",
            1500.0 to "KWD",
        )) {
            for (separator in listOf('.', ',')) {
                val text = CashAmountInput.format(amount, code, separator)
                assertThat(CashAmountInput.parse(text, code)).isEqualTo(amount)
            }
        }
        assertThat(CashAmountInput.format(12.5, "EUR", ',')).isEqualTo("12,50")
        assertThat(CashAmountInput.format(1500.0, "JPY", '.')).isEqualTo("1500")
        assertThat(CashAmountInput.format(12.5, "AED", '\u066b')).isEqualTo("12.50")
    }

    private fun entry(
        amount: Double,
        kind: CashEntryKind,
        timestamp: String,
        currency: String = "INR",
    ) = CashEntryEntity(
        amount = amount,
        kind = kind,
        currency = currency,
        category = MerchantCategory.OTHER,
        timestamp = Instant.parse(timestamp).toEpochMilli(),
    )
}
