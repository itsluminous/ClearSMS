package app.clearsms.data.rules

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
}
