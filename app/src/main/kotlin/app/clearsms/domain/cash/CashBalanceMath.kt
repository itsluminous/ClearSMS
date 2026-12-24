package app.clearsms.domain.cash

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.domain.model.CurrencyCatalog
import java.math.BigDecimal
import java.math.RoundingMode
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
    fun signedAmount(entry: CashEntryEntity): Double = if (entry.kind.isIn) entry.amount else -entry.amount

    /**
     * The wallet's figures in [currency]. Entries in any other currency are
     * counted, never added (the app never sums across currencies). Count
     * cash adjustments move the balance but are corrections, so they stay
     * out of the month's cash in and cash out.
     */
    fun summary(
        entries: List<CashEntryEntity>,
        currency: String,
        now: Instant,
        zone: ZoneId,
    ): CashSummary {
        val inCurrency = entries.filter { it.currency == currency }
        val month = YearMonth.from(now.atZone(zone))
        val thisMonth =
            inCurrency.filter {
                !it.kind.isAdjustment && YearMonth.from(Instant.ofEpochMilli(it.timestamp).atZone(zone)) == month
            }
        return CashSummary(
            balance = inCurrency.sumOf(::signedAmount),
            monthIn = thisMonth.filter { it.kind == CashEntryKind.IN }.sumOf { it.amount },
            monthOut = thisMonth.filter { it.kind == CashEntryKind.OUT }.sumOf { it.amount },
            otherCurrencyCount = entries.count { it.currency != currency },
        )
    }

    /**
     * The wallet's currency: the one the newest entry was recorded in, else
     * [homeCurrency] for an empty wallet. Pinning it to the entries means a
     * later change of the Settings currency never hides cash already
     * recorded; new entries keep using the wallet's currency.
     */
    fun walletCurrency(
        entries: List<CashEntryEntity>,
        homeCurrency: String,
    ): String = entries.maxWithOrNull(compareBy<CashEntryEntity> { it.timestamp }.thenBy { it.id })?.currency ?: homeCurrency

    /**
     * The kind a count adjustment needs, or null when [counted] already
     * matches [current] to within half of [currency]'s smallest unit.
     */
    fun adjustmentKind(
        current: Double,
        counted: Double,
        currency: String,
    ): CashEntryKind? {
        val difference = counted - current
        val halfUnit = 0.5 / Math.pow(10.0, CurrencyCatalog.of(currency).minorUnits.toDouble())
        if (kotlin.math.abs(difference) < halfUnit) return null
        return if (difference > 0) CashEntryKind.ADJUSTMENT_IN else CashEntryKind.ADJUSTMENT_OUT
    }

    /**
     * The kind an edited entry is saved as. A Count cash adjustment stays an
     * adjustment whichever direction the user picks, so a correction never
     * turns into income or spending.
     */
    fun editedKind(
        original: CashEntryKind?,
        isIn: Boolean,
    ): CashEntryKind =
        when {
            original?.isAdjustment == true -> if (isIn) CashEntryKind.ADJUSTMENT_IN else CashEntryKind.ADJUSTMENT_OUT
            isIn -> CashEntryKind.IN
            else -> CashEntryKind.OUT
        }

    fun adjustmentAmount(
        current: Double,
        counted: Double,
    ): Double = kotlin.math.abs(counted - current)
}

/** Why a typed amount was refused, so the sheet can say what to fix. */
enum class CashAmountProblem {
    NOT_A_NUMBER,
    ZERO,
    TOO_MANY_DECIMALS,
    TOO_LARGE,

    /** One comma or point before three digits in a three-decimal currency, where either reading is plausible. */
    AMBIGUOUS,
}

/**
 * Amounts a person TYPES into the cash sheet. Not [app.clearsms.domain.parser.AmountParser]:
 * that one guesses bank-SMS conventions, where an unexpected separator is a
 * grouping mark, so "12.5" in euros would become 125. Here a single `.` or
 * `,` followed by at most the currency's minor-unit digits is the decimal
 * mark, whichever key the keyboard offered. Grouping is accepted only when
 * it is well formed (3-digit groups, or the Indian 2-2-3, never led by a
 * zero), so a doubled key ("12..50") or "0.500" is refused instead of read
 * as a bigger amount. When either reading is plausible the amount is
 * refused, never guessed.
 */
object CashAmountInput {
    /** Largest amount accepted; a backup restore uses the same limit. */
    const val MAX_AMOUNT = 1e12

    /** More digits than this cannot be under [MAX_AMOUNT] with three decimals. */
    private const val MAX_DIGITS = 16

    private const val ARABIC_DECIMAL = '\u066b'
    private const val ARABIC_GROUPING = '\u066c'

    private val SHAPE = Regex("\\d[\\d.,]*")
    private val WESTERN_GROUPS = Regex("[1-9]\\d{0,2}(?:[.,]\\d{3})+")
    private val INDIAN_GROUPS = Regex("[1-9]\\d?(?:,\\d{2})*,\\d{3}")

    /** A positive amount, or null for blank, zero, junk, ambiguous or too large. */
    fun parse(
        text: String,
        currency: String,
    ): Double? = parseNonNegative(text, currency)?.takeIf { it > 0.0 }

    /** Zero or more: Count cash accepts an empty wallet. */
    fun parseNonNegative(
        text: String,
        currency: String,
    ): Double? = (read(text, currency) as? Reading.Amount)?.value

    /** Why [text] is refused, or null when [parse] accepts it. */
    fun problem(
        text: String,
        currency: String,
        allowZero: Boolean = false,
    ): CashAmountProblem? =
        when (val reading = read(text, currency)) {
            is Reading.Refused -> reading.problem
            is Reading.Amount -> if (reading.value == 0.0 && !allowZero) CashAmountProblem.ZERO else null
        }

    /** An example amount the sheet's error text can show, written the way [parse] reads it. */
    fun example(
        currency: String,
        decimalSeparator: Char,
    ): String {
        val minorUnits = CurrencyCatalog.of(currency).minorUnits
        return format(if (minorUnits == 0) 1250.0 else 12.5, currency, decimalSeparator)
    }

    private sealed interface Reading {
        data class Amount(
            val value: Double,
        ) : Reading

        data class Refused(
            val problem: CashAmountProblem,
        ) : Reading
    }

    private fun read(
        text: String,
        currency: String,
    ): Reading {
        val compact = text.filterNot { it.isWhitespace() || it == '\u00a0' || it == '\u202f' }
        // The Arabic marks are unambiguous: the decimal one always marks
        // decimals and the grouping one never does.
        val definiteDecimal = ARABIC_DECIMAL in compact
        val definiteGrouping = ARABIC_GROUPING in compact
        if (definiteDecimal && (compact.count { it == ARABIC_DECIMAL } > 1 || compact.any { it == '.' || it == ',' })) {
            return Reading.Refused(CashAmountProblem.NOT_A_NUMBER)
        }
        if (definiteGrouping && compact.any { it == ',' }) return Reading.Refused(CashAmountProblem.NOT_A_NUMBER)
        val raw = asciiDigits(compact).replace(ARABIC_DECIMAL, '.').replace(ARABIC_GROUPING, ',')
        if (raw.isEmpty() || !SHAPE.matches(raw) || raw.last() == '.' || raw.last() == ',') {
            return Reading.Refused(CashAmountProblem.NOT_A_NUMBER)
        }
        if (raw.count(Char::isDigit) > MAX_DIGITS) return Reading.Refused(CashAmountProblem.TOO_LARGE)
        val info = CurrencyCatalog.of(currency)
        val lastSeparator = raw.indexOfLast { it == '.' || it == ',' }
        val digits: String =
            if (lastSeparator < 0) {
                raw
            } else {
                val mark = raw[lastSeparator]
                val fraction = raw.substring(lastSeparator + 1)
                val integerPart = raw.substring(0, lastSeparator)
                val otherMark = if (mark == '.') ',' else '.'
                val single = !integerPart.contains('.') && !integerPart.contains(',')
                val markIsDecimal =
                    when {
                        definiteDecimal && mark == '.' -> {
                            true
                        }

                        definiteGrouping && mark == ',' -> {
                            false
                        }

                        // Both kinds: the last one is the decimal mark ("1,500.50", "1.500,50").
                        otherMark in integerPart -> {
                            true
                        }

                        // The same mark again: only valid as grouping ("1,00,000").
                        mark in integerPart -> {
                            false
                        }

                        // One mark before three digits in a three-decimal currency:
                        // the currency's own decimal mark is decimal, the other is a guess.
                        fraction.length == 3 && info.minorUnits == 3 -> {
                            if (mark == info.decimalSeparator) true else return Reading.Refused(CashAmountProblem.AMBIGUOUS)
                        }

                        // Elsewhere one mark before three digits is a group ("1.500").
                        fraction.length == 3 -> {
                            false
                        }

                        else -> {
                            true
                        }
                    }
                if (markIsDecimal) {
                    if (fraction.length > info.minorUnits) return Reading.Refused(CashAmountProblem.TOO_MANY_DECIMALS)
                    if (!validGrouping(integerPart)) return Reading.Refused(CashAmountProblem.NOT_A_NUMBER)
                    integerPart.filter(Char::isDigit) + "." + fraction
                } else {
                    if (!validGrouping(raw)) {
                        // "0.500" or "1234.500": not a valid group, so read as decimals there are too many of.
                        return Reading.Refused(if (single) CashAmountProblem.TOO_MANY_DECIMALS else CashAmountProblem.NOT_A_NUMBER)
                    }
                    raw.filter(Char::isDigit)
                }
            }
        val value = digits.toBigDecimalOrNull()?.toDouble() ?: return Reading.Refused(CashAmountProblem.NOT_A_NUMBER)
        if (!value.isFinite() || value > MAX_AMOUNT) return Reading.Refused(CashAmountProblem.TOO_LARGE)
        return Reading.Amount(value)
    }

    /** An integer part with no separator, or one grouped by a single mark in well-formed groups. */
    private fun validGrouping(integerPart: String): Boolean {
        val marks = integerPart.filter { it == '.' || it == ',' }.toSet()
        if (marks.isEmpty()) return true
        if (marks.size > 1) return false
        return WESTERN_GROUPS.matches(integerPart) || INDIAN_GROUPS.matches(integerPart)
    }

    /** Maps any Unicode decimal digit to ASCII and leaves everything else. */
    private fun asciiDigits(text: String): String =
        buildString {
            for (ch in text) {
                if (ch.isDigit()) append(Character.forDigit(Character.digit(ch, 10), 10)) else append(ch)
            }
        }

    /**
     * How the edit sheet shows a stored amount: no grouping, the currency's
     * own number of decimals and the user's decimal key (`.` unless the key
     * is `,`). [parse] reads it back as the same amount for every currency.
     */
    fun format(
        amount: Double,
        currency: String,
        decimalSeparator: Char,
    ): String {
        val info = CurrencyCatalog.of(currency)
        val plain = BigDecimal.valueOf(amount).setScale(info.minorUnits, RoundingMode.HALF_UP).toPlainString()
        // Three decimals after one mark are read by the currency's own mark
        // (see [parse]), so a three-decimal currency is written with it.
        val mark = if (info.minorUnits == 3) info.decimalSeparator else decimalSeparator
        return if (mark == ',') plain.replace('.', ',') else plain
    }
}
