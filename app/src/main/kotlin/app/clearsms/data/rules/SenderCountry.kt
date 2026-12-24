package app.clearsms.data.rules

import app.clearsms.data.repository.PhoneNumberKey

/**
 * The countries a message's SENDER shows it comes from, for the rule
 * engine's region gate ([RuleMatch.regions]).
 *
 * Only the sender's own shape counts, never the body and never the phone's
 * SIM, network or locale:
 * - an Indian DLT header - two route letters, a dash, the six-character
 *   header, an optional content-type suffix (`VM-HDFCBK-S`, `ad-amazon`) -
 *   is India;
 * - an international number (`+92 300 ...`, `0084...`) is the country its
 *   calling code belongs to, when that code belongs to exactly one country
 *   in the app's dialling table and to no territory outside it. Shared
 *   codes (`+1`, `+7`, `+44`, ...) and codes the table does not know show
 *   nothing.
 *
 * Everything else - a bare header such as `HDFCBK` or `TPBank`, a short
 * code, a national-format number - shows no country, and then every rule
 * runs, as it always has. Phone signals were rejected on purpose: a
 * dual-SIM phone with two countries, a traveller abroad or an emulator
 * would switch a country's rules on for the wrong messages, or off for
 * its own. Body signals were rejected too: a Vietnamese bank's card
 * charge in yuan is still a Vietnamese message.
 *
 * Every doubt resolves to "shows nothing", because that only keeps today's
 * behaviour (all rules run); a wrong country would switch a home user's
 * rules off. Pure and deterministic per sender, so a re-sort resumed after
 * process death decides exactly as the pass it continues.
 */
object SenderCountry {
    /** The route prefix [app.clearsms.data.repository.SenderNormalizer] strips, plus the header and suffix. */
    internal val DLT_HEADER = Regex("^[A-Z]{2}-[A-Z0-9]{6}(?:-[SPTG])?$")
    private val SEPARATORS = Regex("[ \\t()-]")

    /** Shortest digit string after `+`/`00` treated as a phone number (country code included). */
    private const val MIN_INTERNATIONAL_DIGITS = 8

    /**
     * Calling codes shared with countries or territories outside
     * [PhoneNumberKey.REGIONS] (NANP members, Russia/Kazakhstan, the UK
     * crown dependencies, Vatican City, Australia's external territories,
     * Svalbard, Aland, Pitcairn, Palestine, northern Cyprus), which
     * therefore cannot name one country.
     */
    private val SHARED_CODES = setOf("1", "7", "44", "39", "61", "47", "358", "64", "972", "90")

    /** Calling code -> the one country it names. Internal for the audit-script mirror test. */
    internal val COUNTRY_BY_CODE: Map<String, String> =
        PhoneNumberKey.REGIONS.entries
            .groupBy({ it.value.countryCode }, { it.key })
            .filter { (code, countries) -> code !in SHARED_CODES && countries.size == 1 }
            .mapValues { it.value.single() }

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
        if (international.length < MIN_INTERNATIONAL_DIGITS || !international.all { it in '0'..'9' }) return emptySet()
        val code = PhoneNumberKey.countryCodeOf(international) ?: return emptySet()
        return COUNTRY_BY_CODE[code]?.let(::setOf).orEmpty()
    }

    /**
     * Whether a rule scoped to [regions] may run for a sender showing
     * [senderCountries]: always when the rule is unscoped or the sender
     * shows nothing, otherwise only when they share a country. Scam rules
     * are never gated - see [isGated].
     */
    fun allows(
        regions: List<String>,
        senderCountries: Set<String>,
    ): Boolean = regions.isEmpty() || senderCountries.isEmpty() || regions.any { it.uppercase() in senderCountries }

    /**
     * Whether the region gate applies to [rule] at all. A rule that files
     * Spam or flags a scam is never gated, whatever its `regions` say: a
     * scammer chooses the sender, so a sender-shape gate on a scam rule
     * would hand them a switch that turns it off.
     */
    fun isGated(rule: RuleDefinition): Boolean =
        rule.match.regions.isNotEmpty() &&
            !rule.action.category.equals("spam", ignoreCase = true) &&
            !rule.action.subCategory.equals("scam", ignoreCase = true)

    private val INDIA = setOf("IN")
}
