package app.clearsms.domain.parser

/**
 * Recognises a UPI payee handle ("<name>@<psp>") written as a whole
 * merchant capture. Bank alerts name the payee only by its handle, and the
 * handle's digits ARE the name: a phone-number VPA ("9123456789@ybl"), a
 * merchant QR ("gpay-11223344556@okbizaxis"), a gateway handle
 * ("shop123456.rzp-AbCdEf123GhIjK@rxairtel"). The generic merchant cleanup
 * ([MerchantDescriptor.clean]) treats such digits as reference noise, so
 * [TransactionParser.normalizeMerchantCandidate] consults [isPayeeHandle]
 * first and falls back to that cleanup.
 */
object UpiHandles {
    /**
     * "<name>@<psp>": a name of letters, digits, dots, hyphens or
     * underscores, then a PSP handle that starts with a letter. An optional
     * dotted suffix covers "@upi.example" forms. A dotted label never carries
     * a digit and is never a narration word glued on after a period
     * ("@ybl.Ref", "@ybl.Ref512345678905", "@ybl.RRN"), so such text is not
     * part of the handle.
     */
    private val HANDLE_REGEX =
        Regex(
            "[A-Za-z0-9][A-Za-z0-9._-]{0,59}@[A-Za-z][A-Za-z0-9-]{0,29}" +
                "(?:\\.(?!(?i:$NARRATION_WORDS)(?![A-Za-z]))(?![A-Za-z-]*\\d)[A-Za-z0-9-]{1,30}){0,3}",
        )

    /**
     * A handle name that carries a reference or a payment rail rather than
     * a payee: a 12+ digit run followed by a separator ("519876543210-..."),
     * a long hex token such as a UPI mandate number, or a leading rail code
     * followed by digits ("UPI-9123...", "IMPS_9123..."). "ACH" and "ECS"
     * are left out: they also start real names ("ach.verma@okaxis").
     */
    private val NON_PAYEE_NAME_REGEX =
        Regex("\\d{12,}[-_.]|^[0-9A-Fa-f]{20,}$|^(?i:upi|imps|neft|rtgs|nach|tpt|p2a|p2m)[-_.](?=\\d)")

    /** A masked reference glued in front of a handle ("XXXXXXXXXX6894-"). */
    private val MASKED_LEADING_REFERENCE_REGEX = Regex("^[Xx*]+\\d+\\s*-\\s*")

    /**
     * [candidate] without a masked leading reference. Mask characters are
     * required, so a hyphenated phone handle ("98765-43210@ybl") is kept.
     */
    fun stripMaskedReference(candidate: String): String = MASKED_LEADING_REFERENCE_REGEX.replace(candidate, "")

    /**
     * Whether [candidate] is exactly the UPI handle of a payee: a whole
     * handle whose name part is not a reference or rail code, and not an
     * account-number handle ("<account>@<ifsc>.ifsc.npci"), which would
     * surface a full unmasked account number.
     */
    fun isPayeeHandle(candidate: String): Boolean {
        if (!HANDLE_REGEX.matches(candidate)) return false
        if (candidate.contains(".ifsc.", ignoreCase = true)) return false
        return !NON_PAYEE_NAME_REGEX.containsMatchIn(candidate.substringBefore('@'))
    }

    /**
     * A payee handle that the generic cleanup ([MerchantDescriptor.clean])
     * rejects. Rows titled by such a handle carried NO merchant before the
     * handle rule existed, so dedup treats the title as blank.
     */
    fun isDigitBearingPayeeHandle(candidate: String): Boolean = isPayeeHandle(candidate) && MerchantDescriptor.clean(candidate) == null
}

/**
 * Narration words BOB and other banks glue onto a handle with a period. The
 * BOB UPI rules carry the same list (a unit test keeps them identical).
 */
internal const val NARRATION_WORDS =
    "ref|refno|avl|avbl|avlbl|avlbal|avail|available|bal|balance|txn|utr|rrn|upi|imps|neft|rs|inr|not|info|on|dt|date"
