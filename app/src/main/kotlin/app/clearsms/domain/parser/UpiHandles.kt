package app.clearsms.domain.parser

/**
 * Recognises a UPI payee handle ("<name>@<psp>") written as a whole
 * merchant capture. Bank alerts name the payee only by its handle, and the
 * handle's digits ARE the name: a phone-number VPA ("9123456789@ybl"), a
 * merchant QR ("gpay-11223344556@okbizaxis"), a gateway handle
 * ("shop123456.rzp-AbCdEf123GhIjK@rxairtel"). The generic merchant cleanup
 * in [TransactionParser.normalizeMerchantCandidate] treats such digits as
 * reference noise, so it consults [isPayeeHandle] first.
 */
object UpiHandles {
    /**
     * "<name>@<psp>": a name of letters, digits, dots, hyphens or
     * underscores, then a PSP handle that starts with a letter. An optional
     * dotted suffix covers "@upi.example" forms, but a narration word glued
     * on after a period ("@ybl.Ref", "@ybl.AvlBal") is never a PSP label.
     */
    private val HANDLE_REGEX =
        Regex(
            "[A-Za-z0-9][A-Za-z0-9._-]{0,59}@[A-Za-z][A-Za-z0-9-]{0,29}" +
                "(?:\\.(?!(?i:ref|avl|avbl|avlbl|avlbal|bal|txn|utr|upi|not|info|on)\\b)[A-Za-z0-9-]{1,30}){0,3}",
        )

    /**
     * A handle name that carries a reference rather than a payee: a 12+
     * digit run followed by a separator ("519876543210-..."), or a long hex
     * token such as a UPI mandate number.
     */
    private val REFERENCE_IN_NAME_REGEX = Regex("\\d{12,}[-/_.]|^[0-9A-Fa-f]{20,}$")

    /** Digit runs the generic merchant cleanup reads as a reference. */
    private val LONG_DIGIT_RUN_REGEX = Regex("\\d{5,}")

    /**
     * Whether [candidate] is exactly the UPI handle of a payee: a whole
     * handle whose name part is not a reference, and not an account-number
     * handle ("<account>@<ifsc>.ifsc.npci"), which would surface a full
     * unmasked account number.
     */
    fun isPayeeHandle(candidate: String): Boolean {
        if (!HANDLE_REGEX.matches(candidate)) return false
        if (candidate.contains(".ifsc.", ignoreCase = true)) return false
        return !REFERENCE_IN_NAME_REGEX.containsMatchIn(candidate.substringBefore('@'))
    }

    /**
     * A payee handle that the generic merchant cleanup would reject: it
     * starts with a digit or holds a run of 5+ digits. Rows titled by such a
     * handle carried NO merchant before handles were kept.
     */
    fun isDigitBearingPayeeHandle(candidate: String): Boolean =
        isPayeeHandle(candidate) &&
            (!candidate.first().isLetter() || LONG_DIGIT_RUN_REGEX.containsMatchIn(candidate))
}
