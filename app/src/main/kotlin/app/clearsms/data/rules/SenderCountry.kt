package app.clearsms.data.rules

import app.clearsms.data.repository.PhoneNumberKey

/**
 * The countries a message's SENDER shows it comes from, for the rule
 * engine's region gate ([RuleMatch.regions]).
 *
 * Only the sender's own shape counts, never the body and never the phone's
 * SIM, network or locale:
 * - an Indian DLT header - two route letters, a dash, the header, an
 *   optional content-type suffix (`VM-HDFCBK-S`, `ad-amazon`) - is India;
 * - an international number (`+92 300 ...`, `0084...`) is the country its
 *   calling code belongs to. Codes shared by several countries (`1`, `7`)
 *   give all of them; a code the dialling table does not know gives none.
 *
 * Everything else - a bare header such as `HDFCBK` or `TPBank`, a short
 * code, a national-format number - shows no country, and then every rule
 * runs, as it always has. Phone signals were rejected on purpose: a
 * dual-SIM phone with two countries, a traveller abroad or an emulator
 * would switch a country's rules on for the wrong messages, or off for
 * its own. Body signals were rejected too: a Vietnamese bank's card
 * charge in yuan is still a Vietnamese message.
 *
 * Pure and deterministic per sender, so a re-sort resumed after process
 * death decides exactly as the pass it continues.
 */
object SenderCountry {
    /** The route prefix [app.clearsms.data.repository.SenderNormalizer] strips, plus the header and suffix. */
    private val DLT_HEADER = Regex("^[A-Z]{2}-[A-Z0-9]{3,11}(?:-[SPTG])?$")
    private val SEPARATORS = Regex("[\\s()-]")

    /** Shortest digit string after `+`/`00` treated as a phone number (country code included). */
    private const val MIN_INTERNATIONAL_DIGITS = 8

    private val REGIONS_BY_CODE: Map<String, Set<String>> =
        PhoneNumberKey.REGIONS.entries
            .groupBy({ it.value.countryCode }, { it.key })
            .mapValues { it.value.toSet() }

    /** ISO 3166-1 alpha-2 codes (upper case) the [sender] shows, or empty when it shows none. */
    fun of(sender: String): Set<String> {
        val trimmed = sender.trim()
        if (DLT_HEADER.matches(trimmed.uppercase())) return INDIA
        val compact = trimmed.replace(SEPARATORS, "")
        val international =
            when {
                compact.startsWith("+") -> compact.substring(1)
                compact.startsWith("00") -> compact.substring(2)
                else -> return emptySet()
            }
        if (international.length < MIN_INTERNATIONAL_DIGITS || !international.all(Char::isDigit)) return emptySet()
        val code = PhoneNumberKey.countryCodeOf(international) ?: return emptySet()
        return REGIONS_BY_CODE[code].orEmpty()
    }

    /**
     * Whether a rule scoped to [regions] may run for a sender showing
     * [senderCountries]: always when the rule is unscoped or the sender
     * shows nothing, otherwise only when they share a country.
     */
    fun allows(
        regions: List<String>,
        senderCountries: Set<String>,
    ): Boolean = regions.isEmpty() || senderCountries.isEmpty() || regions.any { it.uppercase() in senderCountries }

    private val INDIA = setOf("IN")
}
