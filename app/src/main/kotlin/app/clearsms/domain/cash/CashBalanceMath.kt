package app.clearsms.domain.cash

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.parser.AmountParser
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

data class CashSummary(
    val balance: Double,
    val monthIn: Double,
    val monthOut: Double,
    val otherCurrencyCount: Int,
)

/** Pure cash arithmetic; no Android or Room dependencies. */
object CashBalanceMath {
    fun signedAmount(entry: CashEntryEntity): Double =
        if (entry.kind == CashEntryKind.IN || entry.kind == CashEntryKind.ADJUSTMENT_IN) entry.amount else -entry.amount

    fun summary(
        entries: List<CashEntryEntity>,
        currency: String,
        now: Instant,
        zone: ZoneId,
    ): CashSummary {
        val inCurrency = entries.filter { it.currency == currency }
        val month = YearMonth.from(now.atZone(zone))
        val thisMonth = inCurrency.filter { YearMonth.from(Instant.ofEpochMilli(it.timestamp).atZone(zone)) == month }
        return CashSummary(
            balance = inCurrency.sumOf(::signedAmount),
            monthIn = thisMonth.filter { it.kind == CashEntryKind.IN || it.kind == CashEntryKind.ADJUSTMENT_IN }.sumOf { it.amount },
            monthOut = thisMonth.filter { it.kind == CashEntryKind.OUT || it.kind == CashEntryKind.ADJUSTMENT_OUT }.sumOf { it.amount },
            otherCurrencyCount = entries.count { it.currency != currency },
        )
    }

    fun monthBounds(
        now: Instant,
        zone: ZoneId,
    ): LongRange {
        val month = YearMonth.from(now.atZone(zone))
        val start =
            month
                .atDay(1)
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()
        val end =
            month
                .plusMonths(1)
                .atDay(1)
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()
        return start until end
    }

    fun adjustmentKind(
        current: Double,
        counted: Double,
    ): CashEntryKind? {
        val difference = counted - current
        if (kotlin.math.abs(difference) < 0.005) return null
        return if (difference > 0) CashEntryKind.ADJUSTMENT_IN else CashEntryKind.ADJUSTMENT_OUT
    }

    fun adjustmentAmount(
        current: Double,
        counted: Double,
    ): Double = kotlin.math.abs(counted - current)
}

object CashAmountParser {
    fun parse(
        text: String,
        currency: String = CurrencyCatalog.INR_CODE,
    ): Double? = AmountParser.parse(text, currency)?.takeIf { it.isFinite() && it > 0.0 }

    fun parseCount(
        text: String,
        currency: String = CurrencyCatalog.INR_CODE,
    ): Double? = AmountParser.parse(text, currency)?.takeIf { it.isFinite() && it >= 0.0 }
}
