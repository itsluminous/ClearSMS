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
    fun `balance and month totals include adjustments and ignore other currencies`() {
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
        assertThat(result.monthOut).isEqualTo(35.0)
        assertThat(result.otherCurrencyCount).isEqualTo(1)
    }

    @Test
    fun `month bounds use the device zone at local midnight`() {
        val bounds = CashBalanceMath.monthBounds(Instant.parse("2026-11-15T23:30:00Z"), zone)

        assertThat(bounds.first).isEqualTo(Instant.parse("2026-10-31T18:30:00Z").toEpochMilli())
        assertThat(bounds.last + 1).isEqualTo(Instant.parse("2026-11-30T18:30:00Z").toEpochMilli())
    }

    @Test
    fun `adjustment points in the direction needed to reach the count`() {
        assertThat(CashBalanceMath.adjustmentKind(100.0, 125.0)).isEqualTo(CashEntryKind.ADJUSTMENT_IN)
        assertThat(CashBalanceMath.adjustmentKind(100.0, 75.0)).isEqualTo(CashEntryKind.ADJUSTMENT_OUT)
        assertThat(CashBalanceMath.adjustmentKind(100.0, 100.0)).isNull()
    }

    @Test
    fun `amount parser accepts grouped positive amounts only`() {
        assertThat(CashAmountParser.parse("1,500.50")).isEqualTo(1500.50)
        assertThat(CashAmountParser.parse("12,50", "EUR")).isEqualTo(12.50)
        assertThat(CashAmountParser.parseCount("12,50", "EUR")).isEqualTo(12.50)
        assertThat(CashAmountParser.parse("0")).isNull()
        assertThat(CashAmountParser.parse("-1")).isNull()
        assertThat(CashAmountParser.parse("cash")).isNull()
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
