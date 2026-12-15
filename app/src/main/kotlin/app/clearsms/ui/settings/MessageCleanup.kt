package app.clearsms.ui.settings

import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import java.util.concurrent.TimeUnit

/**
 * Message kinds offered by Settings → Messages → "Clean up messages".
 *
 * Each kind is a (category, sub-categories) slice of what the categorizer
 * already decided. The set is deliberately conservative: personal messages
 * and the Important sub-categories people keep for records (investments,
 * mutual funds, fixed deposits, government, travel, appointments) are never
 * offered, so a cleanup can't sweep them up by accident.
 */
enum class CleanupKind(
    val category: Category,
    /** Eligible sub-categories, or null for every sub-category of [category]. */
    private val subCategories: Set<SubCategory?>?,
) {
    /** Transactions, bank alerts, bills and recharges: the money trail. */
    MONEY(
        Category.IMPORTANT,
        setOf(SubCategory.TRANSACTION, SubCategory.BANK_ALERT, SubCategory.BILL, SubCategory.RECHARGE),
    ),
    DELIVERIES(Category.IMPORTANT, setOf(SubCategory.DELIVERY)),

    /**
     * Important messages with no specific type: sorted by the sender
     * directory alone, or by a rule tagged `general` (rewards, service
     * notices). Typically the rest of a bank or merchant's conversation.
     */
    OTHER_IMPORTANT(Category.IMPORTANT, setOf(null, SubCategory.GENERAL)),
    PROMOTIONAL(Category.PROMOTIONAL, null),
    SPAM(Category.SPAM, null),
    OTP(Category.OTP, null),
    UNKNOWN(Category.UNKNOWN, null),
    ;

    fun includes(
        category: Category,
        subCategory: SubCategory?,
    ): Boolean = category == this.category && (subCategories == null || subCategory in subCategories)
}

/** Age choices for the cleanup. Like [ClearOtpRange], nothing is persisted. */
enum class CleanupAge(
    private val days: Long?,
) {
    ANY_AGE(null),
    OLDER_THAN_3_MONTHS(90),
    OLDER_THAN_6_MONTHS(180),
    OLDER_THAN_1_YEAR(365),
    OLDER_THAN_2_YEARS(730),
    OLDER_THAN_3_YEARS(1095),
    OLDER_THAN_5_YEARS(1825),
    ;

    /**
     * Timestamp strictly before which messages are eligible. [ANY_AGE] is
     * [Long.MAX_VALUE] so the DAO's strict `timestamp < cutoff` matches all.
     * Fixed day counts (not calendar months/years) keep it deterministic.
     */
    fun cutoffMs(nowMs: Long): Long = days?.let { nowMs - TimeUnit.DAYS.toMillis(it) } ?: Long.MAX_VALUE
}

/**
 * What one "Clean up messages" run deletes: messages of any of [kinds],
 * older than [age], optionally only from senders containing [senderQuery],
 * and optionally only those mentioning a card or account ending in
 * [cardEnding] - the way to clear out a closed card without touching the
 * active ones that share the same bank conversation.
 */
data class MessageCleanupFilter(
    val kinds: Set<CleanupKind>,
    val age: CleanupAge,
    val senderQuery: String = "",
    val cardEnding: String = "",
) {
    private val sender = senderQuery.trim()
    private val ending = cardEnding.trim()

    /** True when the filter can run: at least one kind, and a well-formed ending if given. */
    val isValid: Boolean get() = kinds.isNotEmpty() && (ending.isEmpty() || isValidCardEnding(ending))

    /** The categories to pre-select in SQL; sub-categories are checked in [matches]. */
    val categories: Set<Category> get() = kinds.mapTo(mutableSetOf()) { it.category }

    private val endingRegex: Regex? = if (isValidCardEnding(ending)) cardEndingRegex(ending) else null

    fun matches(
        sender: String,
        normalizedSender: String,
        body: String,
        category: Category,
        subCategory: SubCategory?,
    ): Boolean {
        if (kinds.none { it.includes(category, subCategory) }) return false
        if (this.sender.isNotEmpty() &&
            !normalizedSender.contains(this.sender, ignoreCase = true) &&
            !sender.contains(this.sender, ignoreCase = true)
        ) {
            return false
        }
        return endingRegex == null || endingRegex.containsMatchIn(body)
    }

    companion object {
        fun isValidCardEnding(value: String): Boolean = value.length in 3..6 && value.all { it.isDigit() }

        /**
         * A card/account tail as banks write it, not any occurrence of the
         * digits: it must follow a mask ("XX1234", "**1234", "** 71234") or a
         * card/account word ("Card 1234", "ending with 1234", "A/c no.
         * XX1234"), and may not run into further digits. So an amount like
         * "Rs 1234" or a reference "981234567" is not a match. Up to two
         * digits may sit between the mask and the tail, for the five-digit
         * Amex form and "XX12 1234"-style masks.
         */
        internal fun cardEndingRegex(ending: String): Regex =
            Regex(
                "(?i)(?:[x*]\\s?\\d{0,2}|\\b(?:ending|card|a/?c|acct|account)\\b" +
                    "(?:\\s+(?:with|in|no\\.?))?[\\s:#.-]*[x*]*\\d{0,2})" + ending + "(?!\\d)",
            )
    }
}
