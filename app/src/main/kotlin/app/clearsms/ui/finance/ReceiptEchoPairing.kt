package app.clearsms.ui.finance

import app.clearsms.data.db.TransactionEntity
import app.clearsms.data.repository.TransactionDeduplication
import kotlin.math.abs

/**
 * Finds merchant or wallet receipts that re-announce a card payment the
 * card's own alert already records, so the month total counts that money
 * once. One payment often arrives as two SMS: the card issuer's alert
 * ("Purchase at <gateway> for LKR 2,500.00 ... on your credit card #1234")
 * and the receipt from the merchant or wallet that was paid ("Your payment
 * of Rs.2500.00 to <biller> from visa credit card has been made
 * successfully"). Both become transaction rows.
 *
 * This is a READ-TIME decision. Both rows stay stored, visible in the list
 * and untouched by the re-sort: nothing is merged or deleted, so a wrong
 * pairing can never lose a transaction or a note, and re-deriving either
 * message simply recomputes the pairing. Only the month total changes.
 *
 * A receipt R echoes a card alert A only when ALL of these hold:
 * - R carries no account and no issuer (blank last-4 and bank) and its SMS
 *   named a funding card ([TransactionEntity.cardPayment], which a row with
 *   no last-4 can only earn through a funding clause). A receipt that names
 *   no funding card (a wallet paying from its own balance, a split bill's
 *   cash half, a bank alert with no last-4) is never paired.
 * - A is a counted card row: it names a last-4, and either its own SMS was a
 *   card transaction ([TransactionEntity.cardPayment]) or it sits on a known
 *   credit card ([isCardAlert]) - the first covers card issuers the app does
 *   not know, whose alerts have no account row. A must not already be
 *   excluded from the totals: an excluded alert (a merchant-less card line,
 *   a TRANSFER) is not counted, so the receipt must stay counted.
 * - Same amount, currency and direction, within [WINDOW_MS] of each other.
 * - Their references do not contradict: two valid references that differ
 *   are two payments.
 * - The match is UNIQUE both ways: R has exactly one such alert and A has
 *   exactly one such receipt. Two same-amount receipts near one alert, or one
 *   receipt between two same-amount card spends, are ambiguous and left as
 *   they are - a possible double count is shown, money is never hidden.
 *   Uniqueness is judged over EVERY card row of the month, excluded ones
 *   included: a receipt whose own alert is excluded (and so must stay
 *   counted) can never fall through to an unrelated same-amount alert.
 *
 * Merchant names are deliberately not compared: the card alert usually
 * names the wallet or payment gateway while the receipt names the biller,
 * so they differ for the very pairs this exists to find.
 */
object ReceiptEchoPairing {
    /**
     * Pairing window. Evidence from one contributor's inbox (59 receipt and
     * card-alert pairs for the same payment): gaps of 0 to 13 minutes.
     */
    const val WINDOW_MS = 15 * 60 * 1000L

    /**
     * Ids of the receipt rows in [rows] that echo a card alert also in [rows].
     * [rows] is the whole month plus [WINDOW_MS] either side of it, before any
     * exclusion: every row competes in the uniqueness check, but a pair is
     * only made between a receipt and an alert that [isCounted] both accept,
     * so only a counted alert can absorb a counted receipt. A receipt just
     * after midnight on the first can pair with its alert just before it:
     * that payment is then counted once, in the alert's month.
     */
    fun echoedReceiptIds(
        rows: List<TransactionEntity>,
        isCounted: (TransactionEntity) -> Boolean,
        isCardAlert: (TransactionEntity) -> Boolean,
    ): Set<Long> {
        val receipts = rows.filter(::isCardFundedReceipt)
        if (receipts.isEmpty()) return emptySet()
        val alerts = rows.filter { it.accountNumber.isNotBlank() && (it.cardPayment || isCardAlert(it)) }
        if (alerts.isEmpty()) return emptySet()
        val alertsByReceipt = receipts.associateWith { r -> alerts.filter { a -> isEcho(r, a) } }
        val receiptCountByAlert =
            alertsByReceipt.values
                .flatten()
                .groupingBy { it.id }
                .eachCount()
        return alertsByReceipt
            .filter { (receipt, candidates) ->
                val alert = candidates.singleOrNull() ?: return@filter false
                receiptCountByAlert[alert.id] == 1 && isCounted(receipt) && isCounted(alert)
            }.keys
            .map { it.id }
            .toSet()
    }

    /** A receipt row: no last-4, no issuer, and its SMS named a funding card. */
    fun isCardFundedReceipt(tx: TransactionEntity): Boolean = tx.cardPayment && tx.accountNumber.isBlank() && tx.bankName.isBlank()

    private fun isEcho(
        receipt: TransactionEntity,
        alert: TransactionEntity,
    ): Boolean {
        if (receipt.amount != alert.amount || receipt.currency != alert.currency || receipt.type != alert.type) {
            return false
        }
        if (abs(receipt.timestamp - alert.timestamp) > WINDOW_MS) return false
        val refReceipt = TransactionDeduplication.normalizedReference(receipt.referenceNumber)
        val refAlert = TransactionDeduplication.normalizedReference(alert.referenceNumber)
        return refReceipt == null || refAlert == null || refReceipt == refAlert
    }
}
