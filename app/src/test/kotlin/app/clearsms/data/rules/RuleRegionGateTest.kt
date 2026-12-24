package app.clearsms.data.rules

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * The region gate: a rule with `regions` is skipped when the sender shows
 * another country; a rule without `regions` runs for everyone; a sender
 * that shows no country runs every rule. Synthetic rules only.
 */
class RuleRegionGateTest {
    private val engine = RuleEngine()

    private fun rule(
        id: String,
        regions: List<String> = emptyList(),
        priority: Int = 100,
    ) = RuleDefinition(
        id = id,
        priority = priority,
        match = RuleMatch(bodyPattern = "618", regions = regions),
        action = RuleAction(category = "promotional"),
    )

    private fun winner(
        sender: String,
        vararg rules: RuleDefinition,
    ) = engine.evaluate(rules.toList(), sender, "Rs.618.00 Dr. from A/c XX7788")?.matchedRuleId

    @Test
    fun `a rule without regions runs for every sender`() {
        for (sender in listOf("AX-UNKBNK-S", "+923001234567", "+8613800000000", "HDFCBK", "95588", "")) {
            assertThat(winner(sender, rule("global"))).isEqualTo("global")
        }
    }

    @Test
    fun `a scoped rule is skipped when the sender shows another country`() {
        val cn = rule("cn", regions = listOf("CN"))
        assertThat(winner("AX-UNKBNK-S", cn)).isNull()
        assertThat(winner("vm-hdfcbk", cn)).isNull()
        assertThat(winner("+919800000000", cn)).isNull()
        assertThat(winner("00923001234567", cn)).isNull()
        assertThat(winner("+84 912 345 678", cn)).isNull()
    }

    @Test
    fun `a scoped rule runs for its own country and for senders that show none`() {
        val cn = rule("cn", regions = listOf("CN"))
        assertThat(winner("+8613800000000", cn)).isEqualTo("cn")
        for (sender in listOf("95588", "HDFCBK", "TPBank", "13800000000", "Generali-VN", "")) {
            assertThat(winner(sender, cn)).isEqualTo("cn")
        }
    }

    @Test
    fun `a skipped scoped rule hands the message to the next rule`() {
        val cn = rule("cn", regions = listOf("CN"), priority = 320)
        val generic = rule("generic", priority = 36)
        assertThat(winner("AX-UNKBNK-S", cn, generic)).isEqualTo("generic")
        assertThat(winner("HDFCBK", cn, generic)).isEqualTo("cn")
    }

    @Test
    fun `any listed country is enough and codes are case-insensitive at evaluation`() {
        val multi = rule("multi", regions = listOf("pk", "IN"))
        assertThat(winner("AX-UNKBNK-S", multi)).isEqualTo("multi")
        assertThat(winner("+923001234567", multi)).isEqualTo("multi")
        assertThat(winner("+84912345678", multi)).isNull()
    }

    @Test
    fun `sender countries come from the header shape and the calling code only`() {
        assertThat(SenderCountry.of("VM-HDFCBK-S")).containsExactly("IN")
        assertThat(SenderCountry.of("jd-tatapw-s")).containsExactly("IN")
        assertThat(SenderCountry.of("+92 300 1234567")).containsExactly("PK")
        assertThat(SenderCountry.of("0084912345678")).containsExactly("VN")
        assertThat(SenderCountry.of("+8613800000000")).containsExactly("CN")
        // Shared calling codes and odd header lengths show nothing: a wrong country would
        // switch a home user's rules off, while "nothing" only keeps today's behaviour.
        assertThat(SenderCountry.of("+14155550100")).isEmpty()
        assertThat(SenderCountry.of("+447700900123")).isEmpty()
        assertThat(SenderCountry.of("+79161234567")).isEmpty()
        assertThat(SenderCountry.of("+64211234567")).isEmpty()
        assertThat(SenderCountry.of("+972501234567")).isEmpty()
        assertThat(SenderCountry.of("+905321234567")).isEmpty()
        assertThat(SenderCountry.of("AB-CDEFGHIJ")).isEmpty()
        assertThat(SenderCountry.of("jd-bses-s")).isEmpty()
        assertThat(SenderCountry.of("HDFCBK")).isEmpty()
        assertThat(SenderCountry.of("Generali-VN")).isEmpty()
        assertThat(SenderCountry.of("8079")).isEmpty()
        assertThat(SenderCountry.of("9198000000")).isEmpty()
        assertThat(SenderCountry.of("+12")).isEmpty()
        assertThat(SenderCountry.of("+999123456789")).isEmpty()
    }

    @Test
    fun `spam and scam rules are never gated`() {
        val scam =
            RuleDefinition(
                id = "cn-scam",
                priority = 500,
                match = RuleMatch(bodyPattern = "618", regions = listOf("CN")),
                action = RuleAction(category = "important", subCategory = "scam"),
            )
        val spam = scam.copy(id = "cn-spam", action = RuleAction(category = "spam"))
        assertThat(winner("AX-UNKBNK-S", scam)).isEqualTo("cn-scam")
        assertThat(winner("+919800000000", spam)).isEqualTo("cn-spam")
    }

    @Test
    fun `regions survive the Room row round trip`() {
        val json = Json { ignoreUnknownKeys = true }
        val scoped = rule("cn", regions = listOf("CN"))
        val back = scoped.toEntity(json, RuleSources.BUILTIN).toDefinition(json)
        assertThat(back?.match?.regions).containsExactly("CN")
    }

    @Test
    fun `a rules document without the field decodes as unscoped`() {
        val json = Json { ignoreUnknownKeys = true }
        val doc =
            json.decodeFromString(
                RuleDocument.serializer(),
                """{"version":"1.0","rules":[{"id":"x","match":{"body_pattern":"a"},"action":{"category":"spam"}}]}""",
            )
        assertThat(
            doc.rules
                .single()
                .match.regions,
        ).isEmpty()
    }
}
