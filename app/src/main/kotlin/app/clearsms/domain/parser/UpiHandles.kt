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
     * ("UPI-...", "IMPS_...").
     */
    private val NON_PAYEE_NAME_REGEX =
        Regex("\\d{12,}[-_.]|^[0-9A-Fa-f]{20,}$|^(?i:upi|imps|neft|rtgs|nach|ach|ecs|tpt|p2a|p2m)[-_.]")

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

/** Narration words BOB and other banks glue onto a handle with a period. */
private const val NARRATION_WORDS =
    "ref|refno|avl|avbl|avlbl|avlbal|avail|bal|txn|utr|rrn|upi|not|info|on|dt|date"
