package app.clearsms.domain.parser

/**
 * The generic cleanup of a raw merchant or narration capture, without the
 * UPI handle rule: a leading masked reference and a trailing month-year are
 * stripped, and what is left must start with a letter and hold no run of 5+
 * digits (a reference, not a description). [TransactionParser.normalizeMerchantCandidate]
 * applies the handle rule first and falls back to this.
 */
object MerchantDescriptor {
    /** Leading masked reference in an Info narration ("XXXXXXXXXX6894- "). */
    private val LEADING_REFERENCE_REGEX = Regex("^[Xx*]*\\d+\\s*-\\s*")

    /** Trailing "-Jul 2026" style period suffix on an Info descriptor. */
    private val TRAILING_MONTH_YEAR_REGEX =
        Regex("(?i)[-\\s]+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]{0,6}\\.?\\s*\\d{2,4}\\s*$")

    /** Digit runs long enough to be a reference, not a description. */
    private val LONG_DIGIT_RUN_REGEX = Regex("\\d{5,}")

    /** The cleaned descriptor of [raw], or null when nothing presentable remains. */
    fun clean(raw: String): String? {
        var descriptor = LEADING_REFERENCE_REGEX.replace(raw.trim(), "").trim()
        descriptor =
            TRAILING_MONTH_YEAR_REGEX
                .replace(descriptor, "")
                .trim()
                .trimEnd('-', ',', ':', ';')
                .trim()
        if (descriptor.length < 2 || !descriptor.first().isLetter()) return null
        // A leftover long digit run means the field was a reference, not a
        // description - never surface that as a title.
        if (LONG_DIGIT_RUN_REGEX.containsMatchIn(descriptor)) return null
        return descriptor
    }
}
