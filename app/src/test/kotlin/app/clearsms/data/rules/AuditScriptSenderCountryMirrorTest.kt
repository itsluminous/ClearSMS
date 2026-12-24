package app.clearsms.data.rules

import app.clearsms.data.repository.PhoneNumberKey
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * `scripts/audit_rule_coverage.py` replays the bundled rules "exactly like
 * the app", region gate included. Its copy of [SenderCountry]'s tables must
 * not drift: a contributor's audit would otherwise report a rule as firing
 * (or not) differently from the shipped app.
 */
class AuditScriptSenderCountryMirrorTest {
    private fun script(): String =
        listOf(File("../scripts/audit_rule_coverage.py"), File("scripts/audit_rule_coverage.py"))
            .first { it.exists() }
            .readText()

    @Test
    fun `calling-code table matches the app`() {
        val text = script()
        val block = text.substringAfter("CALLING_CODE_COUNTRIES = {").substringBefore("\n}")
        val mirrored =
            Regex(""""(\d+)": \{"([A-Z]{2})"\}""")
                .findAll(block)
                .associate { it.groupValues[1] to it.groupValues[2] }
        assertThat(mirrored).isEqualTo(SenderCountry.COUNTRY_BY_CODE)
    }

    @Test
    fun `header shape matches the app`() {
        assertThat(script()).contains("""DLT_HEADER = re.compile(r"${SenderCountry.DLT_HEADER.pattern}", re.ASCII)""")
    }

    @Test
    fun `two-digit calling codes match the app`() {
        val mirrored =
            script()
                .substringAfter("TWO_DIGIT_CODES = set(")
                .substringBefore(".split()")
                .let { Regex("""\d{2}""").findAll(it).map { m -> m.value }.toSet() }
        val app = (20..99).map { it.toString() }.filter { PhoneNumberKey.countryCodeOf(it + "12345678") == it }.toSet()
        assertThat(mirrored).isEqualTo(app)
    }

    @Test
    fun `scam rules are exempt from the gate in the script too`() {
        val text = script()
        assertThat(text).contains("if regions and not scam:")
        assertThat(text).contains("""scam = (action.get("category") or "").lower() == "spam" or""")
        assertThat(text).contains("""(action.get("sub_category") or "").lower() == "scam"""")
    }
}
